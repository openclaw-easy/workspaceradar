import { afterEach, describe, expect, it } from "vitest";
import {
  analyticsAllowedHere,
  connectSourceQuery,
  CONSENT_KEY,
  GA4_MEASUREMENT_ID,
  loadAnalytics,
  readConsent,
  stopAnalytics,
  writeConsent,
} from "./analytics";

type GtagWindow = Window & { dataLayer?: unknown[]; gtag?: (...args: unknown[]) => void };

afterEach(() => {
  document.getElementById("ga4-gtag")?.remove();
  delete (window as GtagWindow).gtag;
  delete (window as GtagWindow).dataLayer;
  window.localStorage.clear();
  document.cookie.split(";").forEach((c) => {
    const name = c.split("=")[0].trim();
    if (name) document.cookie = `${name}=; Max-Age=0; Path=/`;
  });
});

describe("consent storage", () => {
  it("remembers granted and denied, and reads anything else as no choice", () => {
    expect(readConsent()).toBeNull();
    writeConsent("granted");
    expect(readConsent()).toBe("granted");
    writeConsent("denied");
    expect(readConsent()).toBe("denied");
    window.localStorage.setItem(CONSENT_KEY, "maybe");
    expect(readConsent()).toBeNull();
  });

  it("a blocked storage is no choice, never an error", () => {
    const blocked = {
      getItem: () => {
        throw new Error("SecurityError");
      },
      setItem: () => {
        throw new Error("SecurityError");
      },
    } as unknown as Storage;
    expect(readConsent(blocked)).toBeNull();
    expect(() => writeConsent("granted", blocked)).not.toThrow();
  });
});

describe("where analytics may run", () => {
  it("only on the real site in a production build", () => {
    expect(analyticsAllowedHere("workspaceradar.com", true)).toBe(true);
    expect(analyticsAllowedHere("www.workspaceradar.com", true)).toBe(true);
    expect(analyticsAllowedHere("workspaceradar.com", false)).toBe(false);
    expect(analyticsAllowedHere("localhost", true)).toBe(false);
    expect(analyticsAllowedHere("workspace-radar.com", true)).toBe(false);
  });

  it("is off in tests by default", () => {
    expect(analyticsAllowedHere()).toBe(false);
  });
});

describe("loading GA", () => {
  it("adds gtag.js once, with Google signals and ad personalisation off and ad storage denied", () => {
    const win = window as GtagWindow;
    loadAnalytics();
    loadAnalytics();

    const scripts = document.querySelectorAll("script#ga4-gtag");
    expect(scripts).toHaveLength(1);
    expect((scripts[0] as HTMLScriptElement).src).toBe(`https://www.googletagmanager.com/gtag/js?id=${GA4_MEASUREMENT_ID}`);

    const calls = win.dataLayer!.map((args) => [...(args as IArguments)]);
    expect(calls).toContainEqual([
      "consent",
      "default",
      { analytics_storage: "granted", ad_storage: "denied", ad_user_data: "denied", ad_personalization: "denied" },
    ]);
    expect(calls).toContainEqual([
      "config",
      GA4_MEASUREMENT_ID,
      { allow_google_signals: false, allow_ad_personalization_signals: false, cookie_expires: 90 * 24 * 60 * 60 },
    ]);
  });

  it("nothing is loaded until it is called", () => {
    expect(document.querySelector("script[src*='googletagmanager']")).toBeNull();
    expect((window as GtagWindow).gtag).toBeUndefined();
  });
});

describe("withdrawing", () => {
  it("tells GA to stop and deletes its cookies, leaving others alone", () => {
    const win = window as GtagWindow;
    loadAnalytics();
    document.cookie = "_ga=GA1.1.123.456; Path=/";
    document.cookie = "_ga_XXXXXXXXXX=GS1.1.789; Path=/";
    document.cookie = "other=keep; Path=/";

    stopAnalytics();

    const calls = win.dataLayer!.map((args) => [...(args as IArguments)]);
    expect(calls).toContainEqual(["consent", "update", { analytics_storage: "denied" }]);
    expect(document.cookie).not.toContain("_ga");
    expect(document.cookie).toContain("other=keep");
  });

  it("works when GA was never loaded", () => {
    expect(() => stopAnalytics()).not.toThrow();
  });
});

describe("re-accepting on the same page", () => {
  it("grants consent again rather than staying denied", () => {
    const win = window as GtagWindow;
    loadAnalytics();
    stopAnalytics();
    loadAnalytics();

    const calls = win.dataLayer!.map((args) => [...(args as IArguments)]);
    expect(calls.at(-1)).toEqual(["consent", "update", { analytics_storage: "granted" }]);
    expect(document.querySelectorAll("script#ga4-gtag")).toHaveLength(1);
  });
});

describe("connectSourceQuery", () => {
  const own = "https://workspaceradar.com";

  it("sends the outside referrer's origin only, never its path", () => {
    expect(connectSourceQuery("https://www.google.com/search?q=secret", "", own)).toBe("ref=https%3A%2F%2Fwww.google.com");
  });

  it("is an empty ref for a direct visit or a move within this site", () => {
    expect(connectSourceQuery("", "", own)).toBe("ref=");
    expect(connectSourceQuery("https://workspaceradar.com/privacy", "", own)).toBe("ref=");
    expect(connectSourceQuery("not a url", "", own)).toBe("ref=");
  });

  it("keeps an app referrer's scheme and host, and adds this page's utm_source", () => {
    expect(connectSourceQuery("android-app://com.google.android.googlequicksearchbox/https/www.google.com", "?utm_source=chatgpt.com", own))
      .toBe("ref=android-app%3A%2F%2Fcom.google.android.googlequicksearchbox&utm_source=chatgpt.com");
  });
});
