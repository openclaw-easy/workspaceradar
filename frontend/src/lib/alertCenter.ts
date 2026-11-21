/**
 * Copy of "Google's alerts" on Security (alert center spec 2026-11-21 §3, §5.1, §6). One file, so a wording ruling changes one
 * place. The one rule: what Radar could not read is never "no alerts". Only a read in full says "no alerts". No sentence names a
 * person: the endpoint carries none (ruling 908). The permission's wording is Google's, and the offer says so (ruling 917).
 */
import type { AlertGroupDto, AlertOverlap } from "../api/types";
import { formatLongDate } from "../format/date";

const NAME = "Radar";

export const ALERTS_SECTION_ID = "google-alerts";

export const ALERTS_HEADING = "Google's alerts";
export const ALERTS_INTRO =
  `From Google's alert center, the 30 days before this scan: the alerts Google raised for your domain, by type. ${NAME} only ` +
  "reads them. It never deletes, closes or changes an alert.";

// ---- the offer (spec §6, ruling 917) ----

export const ALERTS_OFFER_TEXT =
  `${NAME} can list the alerts Google raised for your domain in the last 30 days, such as leaked passwords, suspicious sign-ins, ` +
  "device warnings and data exports. This needs one more permission from Google.";
export const ALERTS_OFFER_WORDING =
  `Google's screen will say ${NAME} can "See and delete your domain's alerts". Google has no permission that only reads alerts. ` +
  `${NAME} only reads them: it never deletes, restores or changes an alert, and a check in how ${NAME} is built stops any code that would.`;
export const ALERTS_OFFER_BUTTON = "Allow Radar to read Google's alerts";

// ---- whole-read states (spec §3) ----

export const ALERTS_WAITING = "The scan is still running. Google's alerts appear when it finishes.";
// Review N-2: the grant's own notice already says "Permission granted.", so this does not repeat it.
export const ALERTS_NEXT_SCAN = `${NAME} has the permission and reads Google's alerts on the next scan.`;

/** Ruling 924 (review I-2): Radar holds the permission, but Google refused it when asked. */
export function alertsNotAllowed(code: string | null): string {
  const answer = code && code.trim() ? ` (Google's answer: ${code.trim()})` : "";
  return (
    `Google did not accept ${NAME}'s permission to read the alerts on this scan${answer}, though it was given. Allow it again. ` +
    `If Google still refuses, it may not accept this permission from ${NAME}, and nothing is shown here. That does not mean there are no alerts.`
  );
}
export const ALERTS_ALLOW_AGAIN = "Allow it again";
export const ALERTS_UNREAD =
  "Google's alert center could not be read on this scan, so nothing is shown here. That does not mean there are no alerts.";
export const ALERTS_NOT_READABLE =
  "Google did not offer its alert list for your domain on this scan, so nothing is shown here. That does not mean there are no alerts.";
export const ALERTS_LOAD_FAILED = "Could not load Google's alerts right now. That does not mean there are no alerts.";

export function alertsRefused(reason: string | null): string {
  const answer = reason && reason.trim() ? ` (Google's answer: ${reason.trim()})` : "";
  return (
    `Google did not let ${NAME} read the alert center${answer}. The connected admin may not have the alert center privilege, ` +
    `or Google may not accept this permission from ${NAME}. ` +
    `${NAME} cannot say whether Google raised any alerts.`
  );
}

// ---- a read (spec §5.1) ----

export function windowText(start: string | null, end: string | null): string | null {
  if (!start || !end) return null;
  return `From ${formatLongDate(start)} to ${formatLongDate(end)}, the day of this scan.`;
}

export function noAlerts(start: string | null, end: string | null): string {
  const span = start && end ? `from ${formatLongDate(start)} to ${formatLongDate(end)}` : "in the 30 days before this scan";
  return `Google's alert center has no alerts for your domain ${span}.`;
}

export const ALERTS_PARTIAL =
  `Google's alert center had more alerts than ${NAME} reads in one scan, so each count is at least what is shown.`;
/** Review M-1: a read cut short for any reason but the page cap. */
export const ALERTS_PARTIAL_OTHER = "Part of Google's alert list could not be read on this scan, so each count is at least what is shown.";

export function partialText(reason: string | null): string {
  return reason === "PAGE_CAP" ? ALERTS_PARTIAL : ALERTS_PARTIAL_OTHER;
}
export const ALERTS_PARTIAL_NONE_SEEN = `Part of Google's alert list could not be read on this scan, and the part read had no alerts.`;

export function summaryText(total: number, high: number, open: number, partial: boolean): string {
  const lead = `${partial ? "At least " : ""}${total} ${total === 1 ? "alert" : "alerts"}`;
  const bits = [high > 0 ? `${high} of high severity` : null, open > 0 ? `${open} still open` : null].filter(Boolean);
  return `${lead}${bits.length ? `, ${bits.join(", ")}` : ""}.`;
}

export const EDITION_NOTE =
  "Some alert types, such as data loss prevention and your own rules, exist only on some editions, so they never appear on others.";
export const CONSOLE_LINK = "Open the alert center in the Admin console";

export const TABLE_ALERTS = "Google's alerts by type";
export const COL_TYPE = "Alert type";
export const COL_COUNT = "Alerts";
export const COL_SEVERITY = "Severity";
export const COL_STATUS = "Status";
export const COL_LATEST = "Latest";

export function severityText(severity: AlertGroupDto["severity"]): string {
  switch (severity) {
    case "HIGH":
      return "High";
    case "MEDIUM":
      return "Medium";
    case "LOW":
      return "Low";
    default:
      return "Not given";
  }
}

export function countText(count: number, partial: boolean): string {
  return `${partial ? "at least " : ""}${count}`;
}

export function statusText(g: Pick<AlertGroupDto, "open" | "closed" | "statusUnknown">): string {
  const bits = [g.open > 0 ? `${g.open} open` : null, g.closed > 0 ? `${g.closed} closed` : null, g.statusUnknown > 0 ? `${g.statusUnknown} not given` : null];
  return bits.filter(Boolean).join(", ") || "Not given";
}

export function latestText(day: string): string {
  return formatLongDate(day);
}

/** Ruling 910: where else the same fact is said, so nobody counts it twice. */
export function overlapText(overlap: AlertOverlap | null): string | null {
  switch (overlap) {
    case "ACCOUNT_WARNING":
      return "Also under Google's account warnings, with the account.";
    case "ADMIN_CHANGE":
      return "Also under admin changes, with who made it.";
    default:
      return null;
  }
}
