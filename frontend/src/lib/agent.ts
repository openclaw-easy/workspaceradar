/**
 * The agent's words on Home (agent spec §5.2): what each proposal, finding, change and watch line
 * is called, where each one can be looked at, and how a refused decision is explained.
 *
 * The counts and figures always come from the DTO fields passed in, never from the lead's text
 * (Rule 9): the lead may have been written by the model. The phrases mirror the briefing
 * template's (`BriefingTemplate.kt`) so the email and the screen say the same thing. Hygiene kinds
 * are stated as facts ("without 2-step verification"), not as alarms: they are worth a look, not
 * an incident. Every string here reaches the screen, so every dash is a real one.
 */
import type {
  ChangeLineKind,
  FindingKind,
  LeaverSummaryDto,
  MessageDto,
  PlanType,
  PreferenceDto,
  PreferenceKind,
  ProposalDecision,
  ProposalDto,
  ProposalKind,
  ProposalState,
  Realisable,
  RoutineDto,
  RoutineKind,
} from "../api/types";
import { formatMoney } from "../format/money";
import { CHIP_MANY, CHIP_ONE, DRIVE_HREF } from "./driveSharing";
import { PAID_PLAN_NAME } from "./billing";
import { scheduleRefusalText } from "./scheduleCopy";
import { LOCALE } from "./locale";
import type { SeatsFilterValue } from "../screens/Seats";

/** The order finding chips appear in: money first, then hygiene, then the roster's movements. */
export const FINDING_ORDER: FindingKind[] = [
  "DORMANT_SEAT",
  "SUSPENDED_STILL_LICENSED",
  "NEVER_USED_LICENCE",
  "AT_RISK_BEFORE_RENEWAL",
  "UNUSED_AI_ADDON",
  "ADDON_ON_IDLE_SEAT",
  "UNASSIGNED_SEAT",
  "SHARED_MAILBOX_ON_PAID_SEAT",
  "EDITION_OVERSIZED",
  "MAIL_FORWARDED_OUTSIDE",
  "MAIL_DNS_GAP",
  "NO_2SV",
  "ADMIN_NO_PASSKEY",
  "ADMIN_ROLE",
  "SOLE_SUPER_ADMIN",
  "SUPER_ADMIN_NOT_SIGNING_IN",
  "SUPER_ADMIN_NO_RECOVERY",
  "THIRD_PARTY_APP",
  "SETTING_2SV_NOT_ENFORCED",
  "SETTING_FORWARDING_OUTSIDE",
  "SETTING_MAIL_APPS_UNUSED",
  "SETTING_DRIVE_PUBLIC_LINKS",
  "SETTING_MARKETPLACE_ANY_APP",
  "ADMIN_ROLE_VIA_GROUP",
  "DRIVE_FILES_PUBLIC",
  "DEVICE_ON_LEAVER",
  "DEVICE_COMPROMISED",
  "GROUP_OPEN_TO_INTERNET",
  "GROUP_OUTSIDE_MEMBERS",
  "GROUP_OWNED_BY_LEAVERS",
  "NEW_USER",
  "USER_GONE",
];

/**
 * The settings audit's kinds (backend `FindingKind.SETTINGS_KINDS`): the server sends none of them with the security reads
 * off (ruling 542), and Settings offers them to mute only with the reads on.
 */
export const SETTINGS_FINDING_KINDS: readonly FindingKind[] = [
  "SETTING_2SV_NOT_ENFORCED",
  "SETTING_FORWARDING_OUTSIDE",
  "SETTING_MAIL_APPS_UNUSED",
  "SETTING_DRIVE_PUBLIC_LINKS",
  "SETTING_MARKETPLACE_ANY_APP",
  "ADMIN_ROLE_VIA_GROUP",
];

/**
 * Drive sharing spec §7.2: the server sends `DRIVE_FILES_PUBLIC` only with `DRIVE_SHARING_ENABLED` on (backend
 * `FindingKind.DRIVE_KINDS`), and Settings offers it to mute only then.
 */
export const DRIVE_FINDING_KINDS: readonly FindingKind[] = ["DRIVE_FILES_PUBLIC"];

/**
 * Mobile devices spec §5: the server sends these only with `MOBILE_DEVICES_ENABLED` on for the tenant (backend
 * `FindingKind.DEVICE_KINDS`), and Settings offers them to mute only then.
 */
export const DEVICE_FINDING_KINDS: readonly FindingKind[] = ["DEVICE_ON_LEAVER", "DEVICE_COMPROMISED"];

/**
 * Groups audit spec §4, §5: the server sends these only with `GROUPS_AUDIT_ENABLED` on (backend `FindingKind.GROUPS_KINDS`), and
 * Settings offers them to mute only then.
 */
export const GROUPS_FINDING_KINDS: readonly FindingKind[] = ["GROUP_OPEN_TO_INTERNET", "GROUP_OUTSIDE_MEMBERS", "GROUP_OWNED_BY_LEAVERS"];

/** What the admin is told once the server took their answer. */
export const DECIDED_TEXT: Record<ProposalDecision, string> = {
  APPROVE: "Approved.",
  DECLINE: "Declined. I'll keep that in mind.",
  SNOOZE: "Snoozed for 7 days.",
  DONE: "Marked as done. The next scan will check it.",
};

/**
 * The tooltip on a disabled Approve: approved actions are off in this deployment. Actions have
 * shipped, so this is a switch that is off, never a feature still to come.
 */
export const ACTIONS_OFF = "Approved actions are switched off right now.";

/** The server's `ACTIONS_UNAVAILABLE`: the approval was refused, so nothing was changed. */
export const ACTIONS_OFF_REFUSED = `${ACTIONS_OFF} Nothing was changed.`;

const plural = (n: number, one: string, many: string) => `${n} ${n === 1 ? one : many}`;

/**
 * A review's title by what it is about, so a list of reviews does not read as one line repeated. Each says only what to look at,
 * never that something is wrong or what to change: the card's sentence, from the server, says what was found. A kind without a
 * line here, or a review from a server that sends no `reviewOf`, keeps the general title.
 */
const REVIEW_TITLE: Partial<Record<FindingKind, string>> = {
  NO_2SV: "Review 2-step verification",
  ADMIN_ROLE: "Review a new admin",
  MAIL_FORWARDED_OUTSIDE: "Review mail forwarded outside the domain",
  USER_GONE: "Review an account that left the directory",
  SOLE_SUPER_ADMIN: "Review who can administer the domain",
  SUPER_ADMIN_NOT_SIGNING_IN: "Review a super admin's last sign-in",
  ADDON_ON_IDLE_SEAT: "Review an add-on on an idle account",
  ADMIN_NO_PASSKEY: "Review an admin's sign-in protection",
  SUPER_ADMIN_NO_RECOVERY: "Review a super admin's recovery details",
  SUSPENDED_STILL_LICENSED: "Review archiving a suspended account",
  DEVICE_ON_LEAVER: "Review phones and tablets on suspended or archived accounts",
  DEVICE_COMPROMISED: "Review phones or tablets Google reports as compromised",
  DRIVE_FILES_PUBLIC: "Review Drive file sharing",
  GROUP_OPEN_TO_INTERNET: "Review which groups are open to the internet",
  GROUP_OUTSIDE_MEMBERS: "Review which groups have outside members",
  GROUP_OWNED_BY_LEAVERS: "Review which groups are owned only by suspended or archived accounts",
  SETTING_2SV_NOT_ENFORCED: "Review the 2-step verification setting",
  SETTING_FORWARDING_OUTSIDE: "Review the mail forwarding setting",
  SETTING_MAIL_APPS_UNUSED: "Review the mail apps setting",
  SETTING_DRIVE_PUBLIC_LINKS: "Review the Drive link sharing setting",
  SETTING_MARKETPLACE_ANY_APP: "Review the Marketplace apps setting",
  ADMIN_ROLE_VIA_GROUP: "Review admin roles held by groups",
  MAIL_DNS_GAP: "Review your mail DNS records",
};

/** A proposal card's title. A review is titled by the finding it is about, when the server says which. */
export function proposalTitle(kind: ProposalKind, skuName: string | null, reviewOf: FindingKind | null = null): string {
  switch (kind) {
    case "RELEASE_LICENCE":
      return skuName ? `Release the ${skuName} licence` : "Release the licence";
    case "SUSPEND_USER":
      return "Suspend the account";
    case "UNSUSPEND_USER":
      return "Unsuspend the account";
    case "REASSIGN_LICENCE":
      return skuName ? `Re-assign the ${skuName} licence` : "Re-assign the licence";
    case "REVIEW":
      return (reviewOf && REVIEW_TITLE[reviewOf]) || "Review in the Admin console";
    case "TRANSFER_DATA":
      return "Transfer the files";
  }
}

const FINDING_LABEL: Record<FindingKind, string> = {
  DORMANT_SEAT: "inactive seats",
  SUSPENDED_STILL_LICENSED: "suspended, still licensed",
  NEVER_USED_LICENCE: "licences never used",
  AT_RISK_BEFORE_RENEWAL: "likely unused by renewal",
  UNUSED_AI_ADDON: "unused AI add-ons",
  UNASSIGNED_SEAT: "licences on no one",
  SHARED_MAILBOX_ON_PAID_SEAT: "shared mailboxes on paid seats",
  EDITION_OVERSIZED: "edition larger than needed",
  MAIL_FORWARDED_OUTSIDE: "forwarding mail outside the domain",
  NO_2SV: "without 2-step verification",
  ADMIN_ROLE: "admin roles",
  THIRD_PARTY_APP: "third-party apps authorised",
  NEW_USER: "new users",
  USER_GONE: "users gone",
  SOLE_SUPER_ADMIN: "sole super admin",
  SUPER_ADMIN_NOT_SIGNING_IN: "super admins not signing in",
  ADDON_ON_IDLE_SEAT: "add-ons on idle accounts",
  ADMIN_NO_PASSKEY: "admin accounts without a passkey or security key",
  SUPER_ADMIN_NO_RECOVERY: "super admins without a recovery email or phone",
  // One finding per domain, however many gaps (spec §3.3): the chip counts domains, not gaps.
  MAIL_DNS_GAP: "domains with gaps in their mail DNS",
  SETTING_2SV_NOT_ENFORCED: "settings not enforcing 2-step verification",
  SETTING_FORWARDING_OUTSIDE: "settings allowing forwarding outside the domain",
  SETTING_MAIL_APPS_UNUSED: "settings with unused mail apps on",
  SETTING_DRIVE_PUBLIC_LINKS: "settings allowing public Drive links",
  SETTING_MARKETPLACE_ANY_APP: "settings allowing any Marketplace app",
  ADMIN_ROLE_VIA_GROUP: "findings of admin roles held by groups",
  DRIVE_FILES_PUBLIC: CHIP_MANY,
  DEVICE_ON_LEAVER: "suspended or archived accounts still on a phone or tablet",
  DEVICE_COMPROMISED: "people with a compromised phone or tablet",
  // One finding for the domain, however many groups (spec §4): the chip counts findings, never groups.
  GROUP_OPEN_TO_INTERNET: "findings of groups open to the internet",
  GROUP_OUTSIDE_MEMBERS: "findings of groups with outside members",
  GROUP_OWNED_BY_LEAVERS: "findings of groups owned only by suspended or archived accounts",
};

/** What a finding-count chip says after its count: "4 inactive seats". */
export function findingLabel(kind: FindingKind): string {
  return FINDING_LABEL[kind];
}

const FINDING_LABEL_ONE: Partial<Record<FindingKind, string>> = {
  DORMANT_SEAT: "inactive seat",
  NEVER_USED_LICENCE: "licence never used",
  UNUSED_AI_ADDON: "unused AI add-on",
  UNASSIGNED_SEAT: "licence on no one",
  SHARED_MAILBOX_ON_PAID_SEAT: "shared mailbox on a paid seat",
  ADMIN_ROLE: "admin role",
  THIRD_PARTY_APP: "third-party app authorised",
  NEW_USER: "new user",
  USER_GONE: "user gone",
  SUPER_ADMIN_NOT_SIGNING_IN: "super admin not signing in",
  ADDON_ON_IDLE_SEAT: "add-on on an idle account",
  ADMIN_NO_PASSKEY: "admin account without a passkey or security key",
  SUPER_ADMIN_NO_RECOVERY: "super admin without a recovery email or phone",
  MAIL_DNS_GAP: "domain with gaps in its mail DNS",
  SETTING_2SV_NOT_ENFORCED: "setting not enforcing 2-step verification",
  SETTING_FORWARDING_OUTSIDE: "setting allowing forwarding outside the domain",
  SETTING_MAIL_APPS_UNUSED: "setting with unused mail apps on",
  SETTING_DRIVE_PUBLIC_LINKS: "setting allowing public Drive links",
  SETTING_MARKETPLACE_ANY_APP: "setting allowing any Marketplace app",
  // One finding for the domain, however many groups (ruling 567): never "1 group".
  ADMIN_ROLE_VIA_GROUP: "finding of admin roles held by groups",
  DRIVE_FILES_PUBLIC: CHIP_ONE,
  DEVICE_ON_LEAVER: "suspended or archived account still on a phone or tablet",
  DEVICE_COMPROMISED: "person with a compromised phone or tablet",
  GROUP_OPEN_TO_INTERNET: "finding of groups open to the internet",
  GROUP_OUTSIDE_MEMBERS: "finding of groups with outside members",
  GROUP_OWNED_BY_LEAVERS: "finding of groups owned only by suspended or archived accounts",
};

/** A finding-count chip: "4 inactive seats", "1 inactive seat". */
export function findingCountLabel(kind: FindingKind, count: number): string {
  return `${count} ${(count === 1 ? FINDING_LABEL_ONE[kind] : undefined) ?? FINDING_LABEL[kind]}`;
}

/** When a plan lets the admin have a saving, in a proposal's terms. */
export function planRealisable(planType: PlanType): Realisable {
  return planType === "FLEXIBLE" ? "NOW" : planType === "ANNUAL_COMMITMENT" ? "AT_RENEWAL" : "UNKNOWN_PLAN";
}

/**
 * When a proposal's figure can be had, on the plan declared now. The row stored this when it was
 * made, and the plan may have changed since; only "nothing to release" (`NONE`) is the row's own.
 * An add-on release is never on the declared plan: its own is unknown (rulings 194, 197).
 */
export function realisableOn(p: Pick<ProposalDto, "realisable" | "addOn">, planType: PlanType): Realisable {
  if (p.realisable === "NONE") return "NONE";
  return p.addOn ? "UNKNOWN_PLAN" : planRealisable(planType);
}

/** Ruling 197: what an add-on release's figure depends on, alone or summed; never the Workspace plan's words. */
export const ADDON_WHEN_ONE = ", if the add-on is billed flexibly";
export const ADDON_WHEN_MANY = ", if the add-ons are billed flexibly";

/** One "What changed" line, in the briefing template's words. */
export function changeLabel(kind: ChangeLineKind, count: number): string {
  switch (kind) {
    case "BECAME_DORMANT":
      return `${plural(count, "seat", "seats")} became inactive`;
    case "RETURNED_TO_ACTIVITY":
      return `${plural(count, "seat", "seats")} returned to activity`;
    case "NOW_COUNTED_ACTIVE":
      return `${plural(count, "seat", "seats")} now counted as active: ${count === 1 ? "reads" : "read"} mail in a mail app`;
    case "RELEASED":
      return `${plural(count, "licence", "licences")} released`;
    case "NEW_USERS":
      return `${count} new ${count === 1 ? "user" : "users"}`;
    case "USERS_GONE":
      return `${plural(count, "user", "users")} gone`;
    case "NEW_ADMIN_ROLES":
      return `${count} new admin ${count === 1 ? "role" : "roles"}`;
    case "NEW_OUTSIDE_FORWARDING":
      return `${plural(count, "account", "accounts")} started forwarding mail outside the domain`;
  }
}

/** Ruling 178: an add-on finding with no figure says how to get one; the admin declares the price (Rule 3), nothing is seeded. */
export const ADDON_UNPRICED_TEXT = "set a price in Settings to see what it costs";

/** The note beside an add-on finding or its watch line when it has no figure; null for any other kind, or a priced one. */
export function unpricedAddOnNote(kind: FindingKind, monthlyMinor: number | null): string | null {
  return kind === "ADDON_ON_IDLE_SEAT" && monthlyMinor === null ? ADDON_UNPRICED_TEXT : null;
}

/** One "Worth watching" line. The server sends five kinds (the fifth, ADDON_ON_IDLE_SEAT, from ruling 189); any other reads as its chip label. */
export function watchLabel(kind: FindingKind, count: number, neverSignedIn: number | null = null): string {
  switch (kind) {
    case "AT_RISK_BEFORE_RENEWAL":
      return `${plural(count, "seat", "seats")} likely unused by renewal`;
    case "NEVER_USED_LICENCE":
      return (
        `${plural(count, "licence", "licences")} never used` +
        (neverSignedIn ? ` (${neverSignedIn === 1 ? "1 seat was" : `${neverSignedIn} seats were`} never signed in to)` : "")
      );
    case "NO_2SV":
      return `${plural(count, "account", "accounts")} without 2-step verification`;
    case "ADMIN_ROLE":
      return `${count} admin ${count === 1 ? "role" : "roles"}`;
    default:
      return findingCountLabel(kind, count);
  }
}

/**
 * The People filter a change line opens on, or null where People has none. A filter lists every
 * seat in that state, so it holds the seats that changed and may hold more; no filter lists only
 * this week's movers.
 */
export function filterFor(changeKind: ChangeLineKind): SeatsFilterValue | null {
  switch (changeKind) {
    case "BECAME_DORMANT":
      return "DORMANT";
    case "RETURNED_TO_ACTIVITY":
    case "NOW_COUNTED_ACTIVE":
      return "ACTIVE";
    default:
      return null;
  }
}

const people = (filter: SeatsFilterValue) => `/people?filter=${encodeURIComponent(filter)}`;

/** Where a change line can be looked at, or null. */
export function changeHref(kind: ChangeLineKind): string | null {
  const filter = filterFor(kind);
  if (filter) return people(filter);
  if (kind === "NEW_ADMIN_ROLES" || kind === "NEW_OUTSIDE_FORWARDING") return "/security";
  return null;
}

/** Where a finding kind can be looked at: a People filter, AI seats, Security, or nowhere yet. */
export function findingHref(kind: FindingKind): string | null {
  switch (kind) {
    case "DORMANT_SEAT":
      return people("DORMANT");
    case "SUSPENDED_STILL_LICENSED":
      return people("DORMANT_SUSPENDED");
    case "NEVER_USED_LICENCE":
      return people("NEVER_USED");
    case "AT_RISK_BEFORE_RENEWAL":
      return people("AT_RISK_BEFORE_RENEWAL");
    case "UNUSED_AI_ADDON":
      return "/people/ai";
    case "ADDON_ON_IDLE_SEAT":
      return "/people";
    case "MAIL_FORWARDED_OUTSIDE":
    case "NO_2SV":
    case "ADMIN_ROLE":
    case "SOLE_SUPER_ADMIN":
    case "SUPER_ADMIN_NOT_SIGNING_IN":
    case "THIRD_PARTY_APP":
    case "ADMIN_NO_PASSKEY":
    case "SUPER_ADMIN_NO_RECOVERY":
    case "MAIL_DNS_GAP":
      return "/security";
    case "SETTING_2SV_NOT_ENFORCED":
    case "SETTING_FORWARDING_OUTSIDE":
    case "SETTING_MAIL_APPS_UNUSED":
    case "SETTING_DRIVE_PUBLIC_LINKS":
    case "SETTING_MARKETPLACE_ANY_APP":
      return "/security#settings-audit";
    case "ADMIN_ROLE_VIA_GROUP":
      return "/security#admin-roles";
    case "DRIVE_FILES_PUBLIC":
      return DRIVE_HREF;
    case "DEVICE_ON_LEAVER":
    case "DEVICE_COMPROMISED":
      return "/security#phones";
    case "GROUP_OPEN_TO_INTERNET":
    case "GROUP_OUTSIDE_MEMBERS":
    case "GROUP_OWNED_BY_LEAVERS":
      return "/security#groups";
    default:
      return null;
  }
}

/** Where a watch line can be looked at: the same place as its finding kind. */
export function watchHref(kind: FindingKind): string | null {
  return findingHref(kind);
}

/** Another admin has connected the domain since this session began (`CurrentAdminGuard`): every write answers this. */
export const SIGN_IN_AGAIN_TEXT = "Another admin has connected this domain since you signed in. Signing in again makes you the connected admin in their place.";
export const SIGN_IN_AGAIN_LABEL = "Sign in again";
export const SIGN_IN_AGAIN_HREF = "/oauth2/authorize";

/** A write the guard refused: one sentence and one link, on every screen. */
export function isSignInAgain(result: { kind: string; reason?: string }): boolean {
  return result.kind === "error" && result.reason === "SIGN_IN_AGAIN";
}

/** A refused or rejected decision, in plain words. Unknown codes get the generic line. */
export function decisionErrorText(reason: string | null | undefined): string {
  switch (reason) {
    case "ALREADY_DECIDED":
      return "Already decided.";
    case "EXPIRED":
      return "This proposal expired; it will come back if the situation persists.";
    case "ACTIONS_UNAVAILABLE":
      return ACTIONS_OFF_REFUSED;
    case "NOT_APPROVABLE":
      return "A review is done in the Admin console, not approved here.";
    case "NOT_A_REVIEW":
      return "Only a review can be marked as done.";
    case "REASON_TOO_LONG":
      return "Keep the reason under 200 characters.";
    case "SNOOZE_DAYS_OUT_OF_RANGE":
      return "A snooze lasts between 1 and 90 days.";
    case "PAID_FEATURE":
      return `Part of ${PAID_PLAN_NAME}.`;
    case "NOT_UNDOABLE":
      return "This can't be undone any more: the window has passed or the seat changed since.";
    case "SIGN_IN_AGAIN":
      return SIGN_IN_AGAIN_TEXT;
    case "ALREADY_PROPOSED":
      return "An undo for this already exists. Look for it under Activity.";
    default:
      // Scheduled actions spec §8: a dated approval's or a date change's own refusals.
      return scheduleRefusalText(reason) ?? "That didn't save. Try again in a minute.";
  }
}

/**
 * A proposal's figure: "14.40 EUR a month", with when the plan lets the admin have it (CLAUDE.md
 * §6 risk 1) and whether it rests on a list price (Rule 3). Null when there is no figure: a null
 * is never shown as zero, and `NONE` means nothing to release.
 */
export function figureText(p: FigureInput): string | null {
  const parts = figureParts(p);
  return parts === null ? null : `${parts.amount} ${parts.qualifier}`;
}

/**
 * What a figure is read from. `addOn`: an add-on release, whose unknown plan reads in the add-on's terms; `addOnCount`: how many
 * add-on releases a sum adds up (1 when absent).
 */
export type FigureInput = Pick<ProposalDto, "monthlyMinor" | "currency" | "realisable" | "provenance"> &
  Partial<Pick<ProposalDto, "addOn">> & { addOnCount?: number };

/**
 * The same figure in two parts, for a card that sets the amount large ("14.40 EUR") and what it
 * depends on small beneath it ("a month, if you're on the Flexible plan (estimate)"). Joined with
 * one space they are exactly `figureText`.
 */
export function figureParts(p: FigureInput): { amount: string; qualifier: string } | null {
  if (p.monthlyMinor === null || p.currency === null || p.realisable === "NONE") return null;
  // An add-on's figure is conditional whatever `realisable` a caller passes: no plan's timing is its own (ruling 197).
  const when = p.addOn
    ? (p.addOnCount ?? 1) > 1
      ? ADDON_WHEN_MANY
      : ADDON_WHEN_ONE
    : p.realisable === "AT_RENEWAL"
      ? " at renewal if you renew for fewer licences"
      : p.realisable === "UNKNOWN_PLAN"
        ? ", if you're on the Flexible plan"
        : "";
  const estimate = p.provenance === "LIST_PRICE_ESTIMATE" ? " (estimate)" : "";
  return { amount: `${formatMoney({ minorUnits: p.monthlyMinor, currency: p.currency })} ${p.currency}`, qualifier: `a month${when}${estimate}` };
}

/**
 * An explanation's first sentence, and the rest. A sentence ends at ".", "!" or "?" followed by
 * whitespace, so the decimal point in "14.40 EUR" never ends one. One sentence: no rest.
 */
export function leadSentence(text: string): { lead: string; rest: string | null } {
  const m = /^([\s\S]+?[.!?])\s+([\s\S]+)$/.exec(text.trim());
  return m ? { lead: m[1], rest: m[2] } : { lead: text.trim(), rest: null };
}

const RUN_FORMAT: Intl.DateTimeFormatOptions = {
  weekday: "long",
  day: "numeric",
  month: "long",
  hour: "2-digit",
  minute: "2-digit",
  hourCycle: "h23",
  timeZoneName: "short",
};

/** A routine's time, in `timeZone` when it is one the browser knows, else in the browser's own. */
function formatRunAt(at: string, timeZone: string | undefined): string {
  try {
    return new Intl.DateTimeFormat(LOCALE, { ...RUN_FORMAT, timeZone }).format(new Date(at));
  } catch {
    return new Intl.DateTimeFormat(LOCALE, RUN_FORMAT).format(new Date(at));
  }
}

/**
 * When a switched-on routine emails next, in the tenant's zone (`HomeDto.timeZone`), with the
 * zone named: "Next: Monday 2 November at 07:00 CET". The admin may be elsewhere, so the zone is
 * part of the answer. A change email follows a scan and has no time: null.
 */
export function nextRunText(
  r: Pick<RoutineDto, "firstSendSoon" | "nextRunAt"> & { kind?: RoutineKind },
  timeZone?: string,
): string | null {
  if (r.firstSendSoon) return r.kind === undefined || r.kind === "WEEKLY_BRIEFING" ? "First briefing within 15 minutes" : "First email within 15 minutes";
  if (r.nextRunAt === null) return null;
  return `Next: ${formatRunAt(r.nextRunAt, timeZone)}`;
}

/**
 * The routines offered, in the order Settings lists them: the weekly one first. The server lists
 * only these (`AgentController.SUPPORTED_ROUTINES`, and the same-day alert while the daily
 * admin-log read is on); the monthly statement comes with content of its own.
 */
export const ROUTINE_ORDER = ["WEEKLY_BRIEFING", "CHANGES", "RENEWAL_COUNTDOWN", "ADMIN_ALERT"] as const satisfies readonly RoutineKind[];

export type OfferedRoutine = (typeof ROUTINE_ORDER)[number];

export function isOfferedRoutine(kind: RoutineKind): kind is OfferedRoutine {
  return (ROUTINE_ORDER as readonly RoutineKind[]).includes(kind);
}

/** Every kind has a name: Activity may list a message of any routine. */
const ROUTINE_LABEL: Record<RoutineKind, string> = {
  WEEKLY_BRIEFING: "Weekly briefing",
  CHANGES: "Change emails",
  RENEWAL_COUNTDOWN: "Renewal countdown",
  MONTHLY_SAVINGS_STATEMENT: "Monthly savings statement",
  ADMIN_ALERT: "Same-day security alerts",
};

/** What each offered routine sends, and when. */
const ROUTINE_WHAT: Record<OfferedRoutine, string> = {
  WEEKLY_BRIEFING: "Monday at 07:00: the number, what changed and what I propose.",
  CHANGES:
    "After a weekly rescan that finds something new or sees something resolved; skipped when the weekly briefing is due within a day.",
  RENEWAL_COUNTDOWN:
    "90, 30 and 16 days before your renewal, at 07:00: the date, what you could save and the step that lowers the bill, above the usual briefing.",
  ADMIN_ALERT:
    "After the daily check at 07:00, when Google's logs show a new admin, 2-step verification turned off for an admin, an email monitor, a mailbox export, an app given domain-wide access, an account Google disabled as hijacked or after a password leak, or a possible government-backed attack. At most one email a day.",
};

export function routineLabel(kind: RoutineKind): string {
  return ROUTINE_LABEL[kind];
}

/** What a routine sends, and when. */
export function routineWhat(kind: OfferedRoutine): string {
  return ROUTINE_WHAT[kind];
}

/** `RoutineDto.unavailableReason`, or a refusal to switch on, in words the admin can act on. */
export function routineUnavailableText(reason: string | null | undefined): string {
  switch (reason) {
    case "NOT_ANNUAL":
      return "Only for an annual plan: a Flexible plan has nothing to renew. Declare yours under Your Workspace plan.";
    case "NO_RENEWAL_DATE":
      return "Needs your renewal date: declare it under Your Workspace plan.";
    case "RENEWAL_DATE_PASSED":
      return "Your declared renewal date has passed: update it under Your Workspace plan.";
    case "WEEKLY_RESCANS_OFF":
      return "Needs weekly rescans: the daily check runs only while they are on. Turn them on on the History screen.";
    case "AUDIT_SCOPE_MISSING":
      return "Needs the audit log permission, which was not allowed when you connected. Reconnect and allow it.";
    case "PAID_FEATURE":
      return `Part of ${PAID_PLAN_NAME}.`;
    case "SIGN_IN_AGAIN":
      return "Sign in again to turn this on: we need to know where to send it.";
    default:
      return "Not available right now.";
  }
}

const RETRYING = "We retry for a few days before giving up.";

/** An email's delivery, in plain words: whether it went, and if not, why. */
export function messageStatus(m: Pick<MessageDto, "sentAt" | "lastError">): {
  label: string;
  tone: "success" | "warning" | "default";
  detail: string | null;
} {
  if (m.sentAt !== null) return { label: "Sent", tone: "success", detail: null };
  if (m.lastError === null) return { label: "Queued", tone: "default", detail: "Waiting to be sent." };
  if (m.lastError === "RENEWAL_DATE_PASSED") {
    return { label: "Not sent", tone: "default", detail: "The renewal date passed before it could go out, so it was dropped." };
  }
  if (m.lastError === "ALERT_TOO_OLD") {
    return { label: "Not sent", tone: "default", detail: "It could not go out within a day, so it was dropped. The next briefing still counts these changes." };
  }
  if (m.lastError === "ADMIN_ALERTS_OFF") {
    return { label: "Not sent", tone: "default", detail: "Same-day alerts were turned off in Radar before it went out." };
  }
  const detail =
    m.lastError === "RECIPIENT_CHANGED"
      ? "The routine was switched off, or its recipient changed, before it went out."
      : m.lastError.startsWith("MailSendFailed")
        ? `The mail service didn't accept it. ${RETRYING}`
        : `Something went wrong on our side. ${RETRYING}`;
  return { label: "Not sent", tone: "warning", detail };
}

const PROPOSAL_STATE: Record<ProposalState, string> = {
  PROPOSED: "Open",
  APPROVED: "Approved",
  EXECUTED: "Done",
  FAILED: "Failed",
  SKIPPED_CHANGED: "Skipped: the seat changed first",
  DECLINED: "Declined",
  EXPIRED: "Expired without an answer",
};

/** What became of a proposal. */
export function proposalStateText(state: ProposalState): string {
  return PROPOSAL_STATE[state];
}

/**
 * What became of a proposal, for a row that may have been approved first. An approval that
 * expired while waiting was answered, so "without an answer" would be false beside who approved it.
 */
export function proposalOutcomeText(p: Pick<ProposalDto, "state" | "decidedBy" | "decidedAt">): string {
  if (p.state === "EXPIRED" && (p.decidedBy !== null || p.decidedAt !== null)) return "Approved, but it expired before it could run";
  return proposalStateText(p.state);
}

/** Why `POST /proposals` (the People table's Propose menu) made nothing, in plain words. */
export function proposalCreateErrorText(reason: string | null | undefined): string {
  switch (reason) {
    case "NOT_ELIGIBLE":
      return "Nothing proposed: this seat was active in the last scan, holds an admin role, or isn't idle.";
    case "ALREADY_PROPOSED":
      return "Already proposed. It's on Home.";
    case "NO_SCAN":
      return "Run a scan first.";
    default:
      return "That didn't save. Try again in a minute.";
  }
}

const PREFERENCE_KIND: Record<PreferenceKind, string> = {
  IGNORE_SEAT: "Never propose for this seat",
  IGNORE_OU: "Never propose in this org unit",
  IGNORE_KIND: "Ignore this kind of finding",
};

/** A preference's rule, as the admin would say it. */
export function preferenceKindText(kind: PreferenceKind): string {
  return PREFERENCE_KIND[kind];
}

/** What a preference is about: the seat's address, the org unit, or the finding kind in words. */
export function preferenceValueText(p: Pick<PreferenceDto, "kind" | "value" | "label">): string {
  if (p.kind !== "IGNORE_KIND") return p.label;
  const words = (FINDING_LABEL as Partial<Record<string, string>>)[p.value];
  return words ? words.charAt(0).toUpperCase() + words.slice(1) : p.label;
}

/** Spec §3.1, ruling 221: "3 of 4 steps seen in Google's admin log", and what could not be checked. */
export function leaverSummaryText(s: LeaverSummaryDto): string {
  if (!s.logRead) return "Google's admin log could not be read on this scan";
  const base = `${s.seen} of ${s.total} steps seen in Google's admin log`;
  return s.unknown > 0 ? `${base}; ${s.unknown} could not be checked` : base;
}
