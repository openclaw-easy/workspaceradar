/**
 * Google Analytics in the browser, only with consent (§ 25 TDDDG): nothing from Google is loaded,
 * and no cookie is set, until the visitor clicks Accept in the consent banner. It runs only on
 * the signed-out start page (Connect), never inside the app, whose addresses and screens carry
 * a customer's data.
 *
 * Separate from the server-side funnel events (backend analytics/Ga4FunnelAnalytics.kt), which
 * need no consent because they carry nothing about the visitor. This adds what those cannot:
 * users, sessions, countries and devices, for the visitors who agree.
 */

/** The GA4 web stream "workspaceradar.com". Public by design: it is in every page that uses GA. */
export const GA4_MEASUREMENT_ID = "G-XXXXXXXXXX";

/** Where the visitor's choice is remembered. Strictly necessary to honour it, so it needs no consent itself. */
export const CONSENT_KEY = "wr-analytics-consent";

export type Consent = "granted" | "denied";

/** GA's cookies live 90 days rather than its default of two years. */
const COOKIE_LIFETIME_SECONDS = 90 * 24 * 60 * 60;

export function readConsent(storage: Storage | undefined = safeStorage()): Consent | null {
  try {
    const value = storage?.getItem(CONSENT_KEY);
    return value === "granted" || value === "denied" ? value : null;
  } catch {
    return null;
  }
}

export function writeConsent(consent: Consent, storage: Storage | undefined = safeStorage()): void {
  try {
    storage?.setItem(CONSENT_KEY, consent);
  } catch {
    // Storage blocked (private mode, a strict browser): the choice holds for this page only.
  }
}

function safeStorage(): Storage | undefined {
  try {
    return window.localStorage;
  } catch {
    return undefined;
  }
}

/** Only the real site loads GA: never a dev server, a preview, or a test. */
export function analyticsAllowedHere(hostname: string = window.location.hostname, production: boolean = import.meta.env.PROD): boolean {
  return production && (hostname === "workspaceradar.com" || hostname === "www.workspaceradar.com");
}

type GtagWindow = Window & { dataLayer?: unknown[]; gtag?: (...args: unknown[]) => void };

/**
 * Loads gtag.js and configures GA4 with Google signals and ad personalisation off. Call only
 * after consent. A second call loads nothing again; it only grants consent once more, for an
 * Accept that follows a Decline on the same page.
 */
export function loadAnalytics(win: GtagWindow = window, doc: Document = document, measurementId: string = GA4_MEASUREMENT_ID): void {
  if (doc.getElementById(SCRIPT_ID)) {
    // Already loaded on this page and perhaps declined since: Accept again turns it back on.
    win.gtag?.("consent", "update", { analytics_storage: "granted" });
    return;
  }
  win.dataLayer = win.dataLayer ?? [];
  // gtag must push the `arguments` object itself, not an array: that is what gtag.js reads.
  win.gtag = function gtag() {
    // eslint-disable-next-line prefer-rest-params
    win.dataLayer!.push(arguments);
  };
  win.gtag("consent", "default", {
    analytics_storage: "granted",
    ad_storage: "denied",
    ad_user_data: "denied",
    ad_personalization: "denied",
  });
  win.gtag("js", new Date());
  win.gtag("config", measurementId, {
    allow_google_signals: false,
    allow_ad_personalization_signals: false,
    cookie_expires: COOKIE_LIFETIME_SECONDS,
  });
  const script = doc.createElement("script");
  script.id = SCRIPT_ID;
  script.async = true;
  script.src = `https://www.googletagmanager.com/gtag/js?id=${encodeURIComponent(measurementId)}`;
  doc.head.appendChild(script);
}

/**
 * Withdrawal: tells an already-loaded GA to stop, and deletes its cookies (`_ga`, `_ga_<id>`) for
 * this host and the parent domain, which is where gtag.js sets them.
 */
export function stopAnalytics(win: GtagWindow = window, doc: Document = document): void {
  win.gtag?.("consent", "update", { analytics_storage: "denied" });
  const names = doc.cookie
    .split(";")
    .map((c) => c.split("=")[0].trim())
    .filter((name) => name === "_ga" || name.startsWith("_ga_"));
  const host = win.location.hostname;
  const domains = ["", host, `.${host.replace(/^www\./, "")}`];
  for (const name of names) {
    for (const domain of domains) {
      doc.cookie = `${name}=; Max-Age=0; Path=/${domain ? `; Domain=${domain}` : ""}`;
    }
  }
}

const SCRIPT_ID = "ga4-gtag";

/**
 * The query the Connect button adds when clicked, so the server-side funnel can attribute the
 * click (backend OAuthController.funnelSource): `ref` is the origin this page was reached from,
 * empty for a direct visit or a move within this site, and `utm_source` this page's campaign.
 * Only an origin, never a path, leaves the page, and the server keeps only a bucket of it.
 */
export function connectSourceQuery(
  referrer: string = document.referrer,
  search: string = window.location.search,
  ownOrigin: string = window.location.origin,
): string {
  let ref = "";
  try {
    if (referrer) {
      const url = new URL(referrer);
      // An app referrer (android-app://com.google.android.googlequicksearchbox/...) has no web
      // origin; its scheme and host still name the source.
      const origin = url.origin === "null" ? `${url.protocol}//${url.host}` : url.origin;
      if (origin !== ownOrigin) ref = origin;
    }
  } catch {
    // Not a URL: treat as no referrer.
  }
  const params = new URLSearchParams({ ref });
  const utm = new URLSearchParams(search).get("utm_source");
  if (utm) params.set("utm_source", utm);
  return params.toString();
}
