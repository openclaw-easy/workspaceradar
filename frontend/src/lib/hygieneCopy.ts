/**
 * Copy for the hygiene extras (spec 2026-11-20): Security's admin accounts, mail authentication, Google's warnings and app
 * list; Home's storage line; Activity's CSV link; the evidence drawer's DNS rows; a review card's guide link. One file, so
 * the words live in one place and the components only lay them out.
 *
 * The rule every function keeps: unknown has its own words. A status Radar could not look up, a sign-in log it could not
 * read, a band Google left out: each says so, and none of them ever reads as "none", "not set" or "fine". A recovery
 * email or phone is presence only: no value reaches this file, and none is ever shown. Every dash here is a real one.
 */
import type {
  AdminAccountDto,
  AdminAccountsViewDto,
  MailDnsDto,
  SignInProtection,
  StoragePressureDto,
} from "../api/types";
import { formatLongDate } from "../format/date";
import { formatStorage } from "./edition";
import { LOCALE } from "./locale";

const plural = (n: number, one: string, many: string) => (n === 1 ? one : many);
const count = new Intl.NumberFormat(LOCALE, { maximumFractionDigits: 0 });

// ---------------------------------------------------------------------------------------------------------------------
// Admin accounts (spec §1.4, §2.2)
// ---------------------------------------------------------------------------------------------------------------------

export const ADMIN_ACCOUNTS_HEADING = "Admin accounts";
export const ADMIN_ACCOUNTS_NONE = "No active account is known to hold an admin role.";
export const COLUMN_ACCOUNT = "Account";
export const COLUMN_ROLE = "Role";
export const COLUMN_PROTECTION = "Sign-in protection";
export const COLUMN_SECOND_STEPS = "Second steps used, last 30 days";
export const COLUMN_RECOVERY = "Recovery";
export const COULD_NOT_CHECK = "Could not check";
/** The recovery cell of an admin who is not a super admin: Radar does not read it (spec §2.2). */
export const NOT_READ_DASH = "—";
export const NOT_READ_LABEL = "Not read for this admin";

export function adminAccountsFooter(reportDate: string | null): string {
  const from = reportDate ? `From Google's account report of ${formatLongDate(reportDate)} and its sign-in log.` : "From Google's account report and its sign-in log.";
  return `${from} Radar cannot see whether a phone code comes by text or by call, and keys are counted as enrolled, not as used.`;
}

/** Ruling 466: the strength keys refused, so the protection column is mostly "Unknown"; said once, above the table. */
export const STRENGTH_UNREAD =
  "Google's report on this scan did not include passkeys and security keys, so sign-in protection is \"Unknown\" unless Google says 2-step verification is off.";

/**
 * The admin-account stage's own state, when it is not READY: every sign-in and recovery cell then says "Could not check".
 * READY with a reason (ruling 473): the stage ran, but one of its listings as a whole could not, and the reason is said.
 */
export function adminAccountsStateNote(view: AdminAccountsViewDto | null | undefined): string | null {
  switch (view?.state) {
    case "READY":
      return view.unavailableReason
        ? `Part of Google's sign-in log or recovery details could not be read for admin accounts on this scan (${view.unavailableReason}), so some cells say "Could not check".`
        : null;
    case "NOT_RECORDED":
      return "This scan ran before admin sign-ins and recovery details were checked. Your next scan will include them.";
    case "PENDING":
      return null;
    default:
      return "Google's sign-in log and recovery details could not be read for admin accounts on this scan, so those columns say \"Could not check\".";
  }
}

/** Ruling 466: accounts past the caps (25 admins, 20 super admins) were not asked, so their cells say "Could not check". */
export function overCapNotes(view: AdminAccountsViewDto | null | undefined): string[] {
  if (!view || view.state !== "READY") return [];
  const notes: string[] = [];
  if (view.adminsOverCap > 0) {
    notes.push(
      `${view.adminsOverCap} more admin ${plural(view.adminsOverCap, "account was", "accounts were")} not checked against the sign-in log on this scan: Radar checks at most 25.`,
    );
  }
  if (view.superAdminsOverCap > 0) {
    notes.push(
      `The recovery details of ${view.superAdminsOverCap} more super ${plural(view.superAdminsOverCap, "admin were", "admins were")} not checked on this scan: Radar checks at most 20.`,
    );
  }
  return notes;
}

export function roleText(superAdmin: boolean | null): string {
  return superAdmin === true ? "Super admin" : superAdmin === false ? "Delegated admin" : "Admin";
}

const PROTECTION: Record<SignInProtection, string> = {
  KEY: "Passkey or security key",
  TWO_SV_NO_KEY: "2-step verification, no key",
  NOT_PROTECTED: "Not protected by 2-step verification",
  UNKNOWN: "Unknown",
};

export function protectionText(p: SignInProtection): string {
  return PROTECTION[p] ?? "Unknown";
}

/** Google's `login_challenge_method` values in words (spec §1.4); one word may cover two values. */
const METHOD_WORDS: Record<string, string> = {
  passkey: "Passkey",
  security_key: "Security key",
  google_authenticator: "Authenticator app",
  google_prompt: "Google prompt on a phone",
  idv_preregistered_phone: "Code sent to a phone",
  idv_any_phone: "Code sent to a phone",
  backup_code: "Backup code",
};

/**
 * Ruling 466: only `password` is the first step. Any other value Radar has no words for is shown as Google's own word,
 * never dropped, so "None seen" is claimed only when every sign-in read used a password alone.
 */
const FIRST_STEP = new Set(["password"]);

/** The "second steps used" cell: the words, then whether more sign-ins may hide others. */
export function secondStepsText(a: Pick<AdminAccountDto, "signInState" | "signInMethods">): { text: string; note: string | null } {
  if (a.signInState !== "READ" && a.signInState !== "PARTIAL") return { text: COULD_NOT_CHECK, note: null };
  const words: string[] = [];
  for (const m of a.signInMethods) {
    if (FIRST_STEP.has(m)) continue;
    const w = METHOD_WORDS[m] ?? `Other (Google: ${m})`;
    if (!words.includes(w)) words.push(w);
  }
  if (a.signInState === "PARTIAL") {
    // A method seen still counts; nothing is claimed absent (spec §1.1).
    return {
      text: words.length > 0 ? words.join(", ") : COULD_NOT_CHECK,
      note: "Google logged more sign-ins than Radar reads, so others may have been used.",
    };
  }
  return { text: words.length > 0 ? words.join(", ") : "None seen", note: null };
}

/** The recovery cell. Presence only, never a value; read for super admins only (spec §2.2). */
export function recoveryText(a: Pick<AdminAccountDto, "superAdmin" | "recoveryState" | "recoveryEmailSet" | "recoveryPhoneSet">): string | null {
  if (a.superAdmin !== true) return null;
  if (a.recoveryState !== "READ" || a.recoveryEmailSet === null || a.recoveryPhoneSet === null) return COULD_NOT_CHECK;
  if (a.recoveryEmailSet && a.recoveryPhoneSet) return "Email and phone set";
  if (a.recoveryEmailSet) return "Email set, no phone";
  if (a.recoveryPhoneSet) return "Phone set, no email";
  return "Neither set";
}

// ---------------------------------------------------------------------------------------------------------------------
// Mail authentication (spec §3.3)
// ---------------------------------------------------------------------------------------------------------------------

export const MAIL_AUTH_HEADING = "Mail authentication";
export const MAIL_AUTH_GAP = "Gap";
export const MAIL_AUTH_UNKNOWN = "Unknown";
export const MAIL_AUTH_NOT_RECORDED = "This scan ran before mail DNS was checked. Your next scan will include it.";
/** `MailDnsDto.omitted`: the records did not fit the column; the statuses and gaps stand. */
export const MAIL_AUTH_OMITTED = "The records themselves were too long to keep on this scan, so only what Radar concluded from them is shown.";
export const MAIL_AUTH_PENDING = "The scan is still running. The mail DNS check appears when it finishes.";

export function mailAuthUnavailable(domain: string | null): string {
  return `Could not look up ${domain ?? "the primary domain"}'s mail DNS records on this scan. That does not mean they are missing.`;
}

export function mailAuthFooter(checkedAt: string | null): string {
  const on = checkedAt ? ` on ${formatLongDate(checkedAt.slice(0, 10))}` : "";
  return `Checked in public DNS${on}. Radar reads these records; it does not check that mail actually passes them.`;
}

const unknownLine = (record: string) => `Could not look up ${record} on this scan.`;
const host = (h: string) => h.replace(/\.$/, "");

export type MailLine = { key: "mx" | "spf" | "dmarc" | "dkim"; text: string; mark: "gap" | "unknown" | null; records: string[] };

/** The card's four lines, MX, SPF, DMARC, DKIM, each with whether it is a gap, unknown, or neither. */
export function mailLines(d: MailDnsDto): MailLine[] {
  // Inside a sentence the fallback is "the domain"; at a sentence's start, "The domain" (a real domain is lower case anyway).
  const domain = d.domain ?? "the domain";
  const Domain = d.domain ?? "The domain";
  const hosts = d.mxHosts.map(host).join(", ");
  const mx: MailLine = (() => {
    switch (d.mx) {
      case "GOOGLE":
        return { key: "mx", text: hosts ? `MX: Google (${hosts})` : "MX: Google", mark: null, records: [] };
      case "OTHER":
        return { key: "mx", text: `MX: another server first${hosts ? ` (${hosts})` : ""}. It may be a mail filter that passes mail on to Google.`, mark: null, records: [] };
      case "NULL_MX":
        return { key: "mx", text: "MX: a null MX record: the domain says it accepts no mail.", mark: null, records: [] };
      case "NONE":
        return { key: "mx", text: `MX: none. ${Domain} has no MX record, so mail for it is not routed to Google.`, mark: "gap", records: [] };
      default:
        return { key: "mx", text: unknownLine("MX"), mark: "unknown", records: [] };
    }
  })();
  const spf: MailLine = (() => {
    const records = d.spfRecords;
    switch (d.spf) {
      case "GOOGLE":
        return { key: "spf", text: "SPF: names Google", mark: null, records };
      case "NOT_DIRECT":
        return { key: "spf", text: "SPF: does not name Google directly. Radar does not follow includes, so it may still cover Google.", mark: null, records };
      case "MULTIPLE":
        return {
          key: "spf",
          text: `SPF: ${records.length > 1 ? `${records.length} records` : "more than one record"}. Receivers must treat that as an error, so none of them counts.`,
          mark: "gap",
          records,
        };
      case "PASS_ALL":
        // Ruling 465: "+all" and a bare "all" mean the same (RFC 7208); the words cover both.
        return { key: "spf", text: `SPF: ends in "+all" or a bare "all", which lets any server send as ${domain}.`, mark: "gap", records };
      case "NONE":
        return { key: "spf", text: `SPF: none. Receivers cannot tell which servers may send ${domain}'s mail.`, mark: "gap", records };
      default:
        return { key: "spf", text: unknownLine("SPF"), mark: "unknown", records: [] };
    }
  })();
  const dmarc: MailLine = (() => {
    const records = d.dmarcRecords;
    // Ruling 485: a record found at a parent applies its sp= (else its p=) to the domain, so it is the parent's policy, not "p=".
    const parent = d.dmarcFoundAt !== null && d.domain !== null && d.dmarcFoundAt !== d.domain;
    const from = parent ? `, from the policy ${d.dmarcFoundAt} sets for its subdomains` : d.dmarcFoundAt ? `, from ${d.dmarcFoundAt}` : "";
    const tag = parent ? "" : "p=";
    switch (d.dmarc) {
      case "ENFORCED":
        return { key: "dmarc", text: `DMARC: enforced (${tag}${d.dmarcPolicy ?? "quarantine or reject"})${from}`, mark: null, records };
      case "MONITOR":
        return { key: "dmarc", text: `DMARC: monitoring only (${tag}none)${from}`, mark: null, records };
      case "MULTIPLE":
        return { key: "dmarc", text: "DMARC: more than one record. Receivers ignore them all.", mark: "gap", records };
      case "INVALID":
        return { key: "dmarc", text: "DMARC: no valid policy (p=).", mark: "gap", records };
      case "NONE":
        return { key: "dmarc", text: "DMARC: no policy published.", mark: "gap", records };
      default:
        return { key: "dmarc", text: unknownLine("DMARC"), mark: "unknown", records: [] };
    }
  })();
  const dkim: MailLine = (() => {
    switch (d.dkim) {
      case "FOUND":
        return { key: "dkim", text: 'DKIM: a key under Google\'s default selector "google"', mark: null, records: [] };
      case "EMPTY_KEY":
        return { key: "dkim", text: 'DKIM: the key under Google\'s default selector "google" is empty, which means it was revoked.', mark: null, records: [] };
      case "NOT_AT_DEFAULT":
        return {
          key: "dkim",
          text: 'DKIM: no key under Google\'s default selector "google". If you chose another prefix when you set up DKIM, Radar cannot see it.',
          mark: null,
          records: [],
        };
      default:
        return { key: "dkim", text: unknownLine("DKIM"), mark: "unknown", records: [] };
    }
  })();
  return [mx, spf, dmarc, dkim];
}

// ---------------------------------------------------------------------------------------------------------------------
// Flagged by Google (spec §4.3)
// ---------------------------------------------------------------------------------------------------------------------

export const FLAGGED_HEADING = "Flagged by Google";
export const FLAGGED_INTRO =
  "Google's own warnings from its sign-in log. Google also emails super admins about most of these; this is the list in one place, not an incident response tool.";
export const FLAGGED_NOT_READ =
  "Google's sign-in log could not be read on this scan, so no warnings are shown. That does not mean there were none.";
export const FLAGGED_PARTLY =
  "Part of Google's sign-in log could not be read on this scan. Warnings of those kinds are not listed, which does not mean there were none.";
export const FLAGGED_NOTHING = "No warnings in Google's sign-in log in the last 30 days.";
export const FLAGGED_NOTHING_FULL = "No warnings in Google's sign-in log in the last 6 months.";
export const FLAGGED_LOAD_FAILED = "Could not load Google's warnings right now.";
export const FLAGGED_LOADING = "Loading Google's warnings…";
export const FLAGGED_SHOW_FULL = "Show 6 months";
/** WCAG 2.5.3: the accessible name starts with the visible words, and says which of Security's two lists it widens. */
export const FLAGGED_SHOW_FULL_LABEL = "Show 6 months of Google's warnings";
export const FLAGGED_FULL_MONTHS = 6;

/** "{date}: Google {…}." The sentence is the server's, naming the account as People does. */
export function flaggedRow(date: string, sentence: string): string {
  return `${formatLongDate(date)}: ${sentence}.`;
}

// ---------------------------------------------------------------------------------------------------------------------
// Apps with access (spec §7)
// ---------------------------------------------------------------------------------------------------------------------

export const APPS_HEADING = "Apps with access to your users' data";
export const APPS_NONE = "Google lists no third-party apps with access.";
export const APPS_NOT_READ = "Could not read Google's app list on this scan.";
export const APPS_NOT_RECORDED = "This scan ran before Google's app list was read. Your next scan will include it.";
export const APPS_PENDING = "The scan is still running. Google's app list appears when it finishes.";
export const APPS_UNNAMED = "An app Google gives no name for";
export const APPS_TRUNCATED = "Google lists more apps than these: the 500 with the most users are shown.";
export const APPS_COLUMN_APP = "App";
export const APPS_COLUMN_USERS = "Users";

/** An app's user count, grouped in the app's locale ("12,345"). */
export const formatUsers = (n: number): string => count.format(n);

export function appsFrom(reportDate: string | null): string {
  return reportDate ? `From Google's report of ${formatLongDate(reportDate)}. How many users gave each app access, never who.` : "From Google's report. How many users gave each app access, never who.";
}

// ---------------------------------------------------------------------------------------------------------------------
// Storage pressure (spec §6)
// ---------------------------------------------------------------------------------------------------------------------

const STORAGE_PRESSURE_PERCENT = 80;

/** The share of the pool in use, rounded down, so "80 %" is never shown below the line's own threshold (ruling 469). */
function poolPercent(s: StoragePressureDto): number | null {
  if (s.usedMb === null || s.poolMb === null || s.poolMb <= 0 || s.usedMb < 0) return null;
  return Math.floor((s.usedMb * 100) / s.poolMb);
}

function nearFull(s: StoragePressureDto): number | null {
  return s.bandsState === "READ" && s.usersQuotaGe80 !== null ? s.usersQuotaGe80 : null;
}

/**
 * Home's storage line, or null when it does not show: shown when Google's count says someone has used 80 % or more of
 * their quota, or the pool is at least 80 % used. Either sentence alone when only it is known; an unread count is never
 * "no one is near full", it is simply not said.
 */
export function storageLine(s: StoragePressureDto | null | undefined): string | null {
  if (!s) return null;
  const percent = poolPercent(s);
  const n = nearFull(s);
  const show = (n !== null && n > 0) || (percent !== null && percent >= STORAGE_PRESSURE_PERCENT);
  if (!show) return null;
  const parts: string[] = [];
  if (percent !== null) {
    parts.push(`the domain uses about ${formatStorage(s.usedMb!)} of its ${formatStorage(s.poolMb!)} pool (${percent} %).`);
  }
  if (n !== null) {
    const bands = [s.usersQuotaLt50, s.usersQuota50To80, s.usersQuotaGe80];
    const m = bands.every((b) => b !== null) ? bands.reduce<number>((a, b) => a + b!, 0) : null;
    const of = m !== null ? `${count.format(n)} of ${count.format(m)} ${plural(m, "user", "users")}` : `${count.format(n)} ${plural(n, "user", "users")}`;
    const date = s.bandsReportDate ? ` (Google's count of ${formatLongDate(s.bandsReportDate)})` : " (Google's count)";
    parts.push(`${of} ${n === 1 ? "has" : "have"} used 80 % or more of their storage quota${date}.`);
  }
  return `Storage: ${parts.join(" ")}`;
}

/** The edition card's caveat when it recommends a move and Google counts users near their quota; null otherwise. */
export function editionStorageCaveat(s: StoragePressureDto | null | undefined): string | null {
  const n = s ? nearFull(s) : null;
  if (n === null || n <= 0) return null;
  return `${count.format(n)} ${n === 1 ? "user is" : "users are"} already near their storage quota: check them before moving to a smaller pool.`;
}

// ---------------------------------------------------------------------------------------------------------------------
// Activity, evidence, review cards
// ---------------------------------------------------------------------------------------------------------------------

export const DOWNLOAD_CSV = "Download CSV";
/** Starts with the visible words, so a voice command that says what it sees still finds the link (WCAG 2.5.3). */
export const DOWNLOAD_CSV_LABEL = "Download CSV of the whole action log";
export const ACTIONS_CSV_URL = "/api/v1/agent/actions.csv";

/** Spec §3.3: a `dns` evidence row is a public DNS lookup, shown without an HTTP status. */
export const DNS_EVIDENCE_LABEL = "Public DNS";
export function evidenceApiLabel(api: string): string {
  return api === "dns" ? DNS_EVIDENCE_LABEL : api;
}

export const GOOGLE_GUIDE = "Read Google's guide";
export const OPEN_ADMIN_CONSOLE = "Open Admin console";

/** Spec §3.3: a link to Google's help pages reads as a guide, not as the Admin console. */
export function reviewLinkLabel(url: string): string {
  try {
    return new URL(url).hostname === "knowledge.workspace.google.com" ? GOOGLE_GUIDE : OPEN_ADMIN_CONSOLE;
  } catch {
    return OPEN_ADMIN_CONSOLE;
  }
}

/** Ruling 467: the passkey review links the console's user list, but the key is added by the account's owner. */
export const PASSKEY_REVIEW_NOTE =
  "The Admin console shows the account and its sign-in settings. The passkey itself is added by the account's owner, in their own Google Account, under Security.";
