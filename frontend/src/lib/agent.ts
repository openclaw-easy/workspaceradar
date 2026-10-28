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
import type { ChangeLineKind, FindingKind, PlanType, ProposalDto, ProposalKind, Realisable, RoutineDto } from "../api/types";
import { formatMoney } from "../format/money";
import { LOCALE } from "./locale";
import type { SeatsFilterValue } from "../screens/Seats";

/** The tooltip on a disabled Approve, and the words for the server's `ACTIONS_UNAVAILABLE`. */
export const APPROVALS_LATER = "Approvals arrive in the next release";

const plural = (n: number, one: string, many: string) => `${n} ${n === 1 ? one : many}`;

/** A proposal card's title. */
export function proposalTitle(kind: ProposalKind, skuName: string | null): string {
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
      return "Review in the Admin console";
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
};

/** A finding-count chip: "4 inactive seats", "1 inactive seat". */
export function findingCountLabel(kind: FindingKind, count: number): string {
  return `${count} ${(count === 1 ? FINDING_LABEL_ONE[kind] : undefined) ?? FINDING_LABEL[kind]}`;
}

/** When a plan lets the admin have a saving, in a proposal's terms. */
export function planRealisable(planType: PlanType): Realisable {
  return planType === "FLEXIBLE" ? "NOW" : planType === "ANNUAL_COMMITMENT" ? "AT_RENEWAL" : "UNKNOWN_PLAN";
}

/** One "What changed" line, in the briefing template's words. */
export function changeLabel(kind: ChangeLineKind, count: number): string {
  switch (kind) {
    case "BECAME_DORMANT":
      return `${plural(count, "seat", "seats")} became inactive`;
    case "RETURNED_TO_ACTIVITY":
      return `${plural(count, "seat", "seats")} returned to activity`;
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

/** One "Worth watching" line. The server sends four kinds; any other reads as its chip label. */
export function watchLabel(kind: FindingKind, count: number): string {
  switch (kind) {
    case "AT_RISK_BEFORE_RENEWAL":
      return `${plural(count, "seat", "seats")} likely unused by renewal`;
    case "NEVER_USED_LICENCE":
      return `${plural(count, "licence", "licences")} never used`;
    case "NO_2SV":
      return `${plural(count, "account", "accounts")} without 2-step verification`;
    case "ADMIN_ROLE":
      return `${count} admin ${count === 1 ? "role" : "roles"}`;
    default:
      return `${count} ${FINDING_LABEL[kind]}`;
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
    case "MAIL_FORWARDED_OUTSIDE":
    case "NO_2SV":
    case "ADMIN_ROLE":
    case "THIRD_PARTY_APP":
      return "/security";
    default:
      return null;
  }
}

/** Where a watch line can be looked at: the same place as its finding kind. */
export function watchHref(kind: FindingKind): string | null {
  return findingHref(kind);
}

/** A refused or rejected decision, in plain words. Unknown codes get the generic line. */
export function decisionErrorText(reason: string | null | undefined): string {
  switch (reason) {
    case "ALREADY_DECIDED":
      return "Already decided.";
    case "EXPIRED":
      return "This proposal expired; it will come back if the situation persists.";
    case "ACTIONS_UNAVAILABLE":
      return APPROVALS_LATER;
    case "NOT_APPROVABLE":
      return "A review is done in the Admin console, not approved here.";
    case "NOT_A_REVIEW":
      return "Only a review can be marked as done.";
    case "REASON_TOO_LONG":
      return "Keep the reason under 200 characters.";
    case "SNOOZE_DAYS_OUT_OF_RANGE":
      return "A snooze lasts between 1 and 90 days.";
    default:
      return "That didn't save. Try again in a minute.";
  }
}

/**
 * A proposal's figure: "14.40 EUR a month", with when the plan lets the admin have it (CLAUDE.md
 * §6 risk 1) and whether it rests on a list price (Rule 3). Null when there is no figure: a null
 * is never shown as zero, and `NONE` means nothing to release.
 */
export function figureText(p: Pick<ProposalDto, "monthlyMinor" | "currency" | "realisable" | "provenance">): string | null {
  if (p.monthlyMinor === null || p.currency === null || p.realisable === "NONE") return null;
  const when = p.realisable === "AT_RENEWAL" ? " at renewal" : p.realisable === "UNKNOWN_PLAN" ? ", if you're on the Flexible plan" : "";
  const estimate = p.provenance === "LIST_PRICE_ESTIMATE" ? " (estimate)" : "";
  return `${formatMoney({ minorUnits: p.monthlyMinor, currency: p.currency })} ${p.currency} a month${when}${estimate}`;
}

const nextRunFormatter = new Intl.DateTimeFormat(LOCALE, { weekday: "long", hour: "2-digit", minute: "2-digit", hour12: false });

/** When a switched-on briefing goes next, in the browser's own time: "Next: Monday 07:00". */
export function nextRunText(r: Pick<RoutineDto, "firstSendSoon" | "nextRunAt">): string | null {
  if (r.firstSendSoon) return "First briefing within 15 minutes";
  if (r.nextRunAt === null) return null;
  return `Next: ${nextRunFormatter.format(new Date(r.nextRunAt))}`;
}
