/**
 * Copy of the settings audit and the admin roles on Security, and of their permission line in Settings (settings audit spec
 * 2026-11-20 §1.7, §2, §4.1, §4.2; rulings 529-533, 550-555). One file, so a wording ruling changes one place.
 *
 * The server sends each state's sentence in the agent's name (`message`, `missingScopes[].sentence`, `unreadMessage`); the
 * ones here are what the screen says when an answer carries none, and everything the screen says on its own. The one rule:
 * nothing here calls something fine that Google did not say is fine. "Could not tell" is its own answer, never a tick.
 */
import type { SettingCheckId, SettingVerdict, SettingVerdictSource } from "../api/types";

const NAME = "Radar";

// ---- the section ----

export const SETTINGS_HEADING = "Admin console settings";
export const OFFER_HEADING = "Check your Admin console settings";
export const OFFER_TEXT =
  `${NAME} can check six settings that decide how exposed your domain is: 2-step verification, automatic forwarding, mail apps ` +
  `(IMAP and POP), third-party app access, Drive sharing and Marketplace apps. Google will ask you to let ${NAME} see your settings, ` +
  `organisational units and admin roles. ${NAME} only reads them and changes nothing.`;
export const OFFER_BUTTON = `Allow ${NAME} to read settings`;
/**
 * For an answer that carries no sentence: it promises no scan, since only the server knows whether the running one can read the
 * grant (ruling 541); the server's own sentence says when.
 */
export const WAITING_FALLBACK = `${NAME} has not read your settings yet.`;
export const REFUSED_FALLBACK =
  `Google refused to show ${NAME} your settings. Only a super administrator can read them: the connected account may no longer be one. ` +
  "Nothing is shown as fine.";
export const FAILED_FALLBACK = `${NAME} could not read your settings on this scan. That does not mean they are fine.`;
export const NO_OU_FALLBACK = `${NAME} needs to see your organisational units to tell which setting applies where.`;
export const GRANT_AGAIN = "Grant again";
export const ALLOW_AGAIN = "Allow";
export const UNREAD_CHECK = "Could not read this setting on this scan.";
export const LOADING = "Loading your Admin console settings…";
export const LOAD_FAILED = "Could not load your Admin console settings right now. That does not mean they are fine.";
export const SCAN_STOPPED = "This scan stopped before it finished, so no settings were read on it. That does not mean they are fine.";
export const OPEN_CONSOLE = "Open in Admin console";
export const NEW_TAB = "(opens in a new tab)";
export const SEE_REVIEW = "See the suggestion";
/** Ruling 387: a console link Radar cannot vouch for is the console's home, never a guess. */
export const CONSOLE_HOME = "https://admin.google.com/";
/** Spec §1.5: after a unit that is risky only through a group or licence rule. */
export const VIA_EXCEPTION = " (for some people there, through a group or licence rule)";
/** Rows shown before "Show all" (ruling 553). */
export const ROWS_SHOWN = 10;

export const fromScan = (date: string) => `From the scan of ${date}.`;
export const showAll = (n: number) => `Show all ${n} units`;
export const SHOW_FEWER = "Show fewer";

/**
 * The server's "{settings / org units / admin roles}" sentence, for an answer that carries none; a scope this screen does not
 * know is named as a permission, never as one of the three.
 */
export function missingScopeFallback(scope: unknown): string {
  const s = typeof scope === "string" ? scope : "";
  const what = s.includes("cloud-identity.policies")
    ? "settings"
    : s.includes("orgunit")
      ? "org units"
      : s.includes("rolemanagement")
        ? "admin roles"
        : null;
  return what === null ? `${NAME} was not given one of the permissions it asked for.` : `${NAME} was not allowed to see ${what}.`;
}

/** Ruling 531's words for the root unit, as the table writes it: the path stays, so it matches the Admin console. */
export const unitLabel = (path: string) => (path === "/" ? "/ (the top-level organisational unit)" : path);

export const VERDICT_LABEL: Record<SettingVerdict, string> = { RISKY: "Risky", OK: "Fine", UNKNOWN: "Could not tell" };

/**
 * Spec §4.1's sources in small type. Evidence is the sign-in log for forwarding, and Google's usage report for mail apps,
 * which is where IMAP and POP use is read (ruling 551). An unknown has no source: its reason says why. Each label starts the
 * row's detail line (`SettingsAuditSection`'s `Row`, its only use), so each is capitalised.
 */
export function sourceLabel(check: SettingCheckId, source: SettingVerdictSource): string | null {
  switch (source) {
    case "DEFAULT":
      return "Google's default";
    case "POLICY":
      return "Set in the Admin console";
    case "EVIDENCE":
      return check === "MAIL_APPS" ? "Seen in Google's usage report" : "Seen in Google's sign-in log";
    case "NONE":
      return null;
  }
}

/** Why a unit reads "Could not tell" (the reducer's reasons, ruling 375 and 521-524); an unlisted reason still says it is unknown. */
const UNKNOWN_REASONS: Record<string, string> = {
  NO_DEFAULT: "Nothing is set in the Admin console that Radar can see, and Google documents no default for this setting.",
  ORDER_UNKNOWN: "More than one rule sets this here, and Google did not say which one wins.",
  UNREADABLE_VALUE: "Google's answer for this setting could not be read.",
  UNRECOGNISED_VALUE: "Google answered with a value Radar does not know.",
  NOT_JUDGED: "Radar shows this setting but does not judge it yet.",
  EDUCATION_DEFAULT: "Your domain has an Education edition, whose default for this setting Radar cannot tell.",
};
export const unknownReason = (reason: string | null) =>
  (reason !== null && UNKNOWN_REASONS[reason]) || "Radar could not tell what applies here.";

const plural = (n: number, one: string, many: string) => `${n} ${n === 1 ? one : many}`;

export const activeUsers = (n: number) => plural(n, "active user", "active users");

/** Spec §4.1: units with no active seat are folded into one line; alone, the line has nothing to follow. */
export function emptyUnits(k: number, alone: boolean): string {
  return alone ? `${plural(k, "unit", "units")}, none holding an active user.` : `and ${plural(k, "empty unit", "empty units")}`;
}

/** A unit with group or licence rules (ruling 514): they cover some people there, never named. */
export function exceptionsNote(n: number): string {
  return n === 1
    ? "1 group or licence rule also applies to some people here."
    : `${n} group or licence rules also apply to some people here.`;
}

// ---- the facts beside a row (ruling 378's whitelist, in words; a value not listed is shown as Google wrote it) ----

const ENUM_WORDS: Record<string, string> = {
  // 2SV methods (shown, never judged: ruling 384)
  ALL: "any method",
  PASSKEY_ONLY: "passkeys only",
  PASSKEY_PLUS_SECURITY_CODE: "passkeys and security codes",
  PASSKEY_PLUS_IP_BOUND_SECURITY_CODE: "passkeys and IP-bound security codes",
  NO_TELEPHONY: "any method but phone",
  // forwarding
  ANY_ADDRESS: "to any address",
  INTERNAL_ADDRESSES: "to your own domain only",
  // third-party apps (shown, never judged: ruling 382)
  BLOCK_ALL: "block all",
  ALLOW_SIGN_IN_ONLY: "sign-in only",
  UNSPECIFIED: "unspecified",
  // Drive
  DISALLOWED: "no sharing outside your domain",
  ALLOWLISTED_DOMAINS: "sharing with allowlisted domains only",
  ALLOWED: "sharing outside your domain allowed",
  // Marketplace
  ALLOW_ALL: "any app",
  ALLOW_LISTED_APPS: "listed apps only",
  ALLOW_NONE: "no apps",
};
const word = (v: unknown) => (typeof v === "string" ? (ENUM_WORDS[v] ?? v) : String(v));

/** The facts a row states, in words; empty when there are none. Never a verdict: that is the label's job. */
export function factsText(check: SettingCheckId, facts: Record<string, string | number | boolean>, longDate: (iso: string) => string): string[] {
  const out: string[] = [];
  const f = facts;
  switch (check) {
    case "TWO_SV":
      if (f.enforced === true) out.push(typeof f.enforced_from === "string" ? `Enforced from ${longDate(f.enforced_from)}` : "Enforced");
      if (f.enforced === false) out.push(typeof f.enforced_from === "string" ? `Enforced only from ${longDate(f.enforced_from)}` : "Not enforced");
      if (f.allow_enrollment === false) out.push("people cannot turn it on");
      if (f.allowed_sign_in_factor_set !== undefined) out.push(`methods: ${word(f.allowed_sign_in_factor_set)}`);
      break;
    case "AUTO_FORWARDING":
      if (f.enable_auto_forwarding === false) out.push("Automatic forwarding is off");
      if (f.enable_auto_forwarding === true) {
        out.push(f.allowed_forwarding_destination !== undefined ? `Forwarding allowed ${word(f.allowed_forwarding_destination)}` : "Forwarding allowed");
      }
      if (typeof f.forwarding_seen === "number" && f.forwarding_seen > 0) {
        out.push(`${plural(f.forwarding_seen, "person forwards", "people forward")} mail outside your domain (Google's sign-in log)`);
      }
      break;
    case "MAIL_APPS":
      if (f.imap === "ON" || f.imap === "OFF") out.push(`IMAP ${f.imap === "ON" ? "on" : "off"}`);
      if (f.pop === "ON" || f.pop === "OFF") out.push(`POP ${f.pop === "ON" ? "on" : "off"}`);
      break;
    case "THIRD_PARTY_APPS":
      if (f.access_level !== undefined) out.push(`Google says: ${word(f.access_level)}`);
      break;
    case "DRIVE_SHARING":
      if (f.external_sharing_mode !== undefined) out.push(sentence(word(f.external_sharing_mode)));
      if (f.allow_publishing_files === true) out.push("files can be shared with anyone who has the link");
      if (f.allow_publishing_files === false) out.push("files cannot be shared with anyone who has the link");
      break;
    case "MARKETPLACE":
      if (f.access_level !== undefined) out.push(`People can install ${word(f.access_level)}`);
      if (typeof f.allowlisted_apps === "number" && f.allowlisted_apps > 0) out.push(plural(f.allowlisted_apps, "app on the list", "apps on the list"));
      break;
  }
  return out;
}

const sentence = (s: string) => s.charAt(0).toUpperCase() + s.slice(1);

// ---- the grant's return trip ----

export const SECURITY_GRANT_PARTIAL =
  `Google stored the permission without part of what ${NAME} asked for. The settings section says what ${NAME} may not see; ` +
  "allow it again and leave every box ticked.";
/** The same, on Settings, whose own sections are not the one meant (ruling 557). */
export const SECURITY_GRANT_PARTIAL_FROM_SETTINGS =
  `Google stored the permission without part of what ${NAME} asked for. Security's settings section says what ${NAME} may not see; ` +
  "allow it again and leave every box ticked.";

// ---- admin roles ----

export const ROLES_HEADING = "Admin roles";
export const ROLES_INTRO =
  "Every admin role assignment Google lists for your domain, including roles held through a group and by accounts Radar has no record of.";
export const ROLES_NONE = "Google listed no admin role assignments on this scan.";
export const ROLES_LOADING = "Loading the admin roles…";
export const ROLES_LOAD_FAILED = "Could not load the admin roles right now. That does not mean there are none.";
export const ROLES_REFUSED_FALLBACK = `Google refused to show ${NAME} your admin roles. Nothing is shown as complete.`;
export const ROLES_WAITING_FALLBACK = `${NAME} has not read your admin roles yet.`;
export const ROLES_NOT_ALLOWED_FALLBACK = `${NAME} was not allowed to see admin roles.`;
export const ROLES_FAILED_FALLBACK = `${NAME} could not read your admin roles on this scan. That does not mean there are none.`;

/**
 * Spec §2 verbatim, counted in distinct groups (`RolesDto.groupCount`; the Batch 2 review restored the spec's wording over
 * ruling 530's per-assignment count, ruling 540). The one place this sentence lives on the frontend.
 */
export function groupsHold(n: number): string {
  return n === 1
    ? `1 group holds an admin role: everyone in it is an admin, and ${NAME} cannot see who that is.`
    : `${n} groups hold an admin role: everyone in them is an admin, and ${NAME} cannot see who that is.`;
}

// ---- Settings → Approved actions → Permissions (spec §4.2) ----

export const PERMISSIONS_HEADING = "Permissions";
/** "could not check right now": the answer did not come, which is never "allowed". */
export type ReadPermission = "allowed" | "partly" | "not yet" | "could not check right now";
export const readPermission = (state: ReadPermission) => `Read settings, org units and admin roles: ${state}`;
export const ALLOW_IN_GOOGLE = "Allow in Google";
