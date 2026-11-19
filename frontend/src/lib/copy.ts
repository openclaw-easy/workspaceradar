/**
 * Shared product copy -- the strings more than one screen has to say identically.
 *
 * `ESTIMATE_SOURCE` lived in `Reconciliation.tsx` until the final whole-branch review: three
 * modules (`Reconciliation`, `SeatTable`, `Settings`) imported it from a screen component, which
 * made one screen the owner of a string the other two are obliged to repeat verbatim. A screen
 * is the wrong home for that; this file is.
 *
 * The same reasoning brings the qualifier copy here. `SeatTable` has to say the same two things
 * `Reconciliation` says -- "releasable at renewal, not this month" under an
 * `ANNUAL_COMMITMENT` plan (CLAUDE.md Risk 1), and "judged on incomplete evidence" under a
 * `PARTIAL` scan (Rule 3) -- and a second, hand-typed vocabulary for the same fact is exactly
 * the drift this file exists to prevent.
 *
 * Every string here is user-visible, so every dash here is a real em dash. A `--` is a source
 * comment convention, not typography, and must never reach the screen.
 */
import type { PlanType, ScanStatus } from "../api/types";
import { formatLongDate, todayIsoDate } from "../format/date";

/**
 * The accessible description carried on every `LIST_PRICE_ESTIMATE` figure, as both `title` and
 * `aria-description` -- see `Reconciliation.tsx`'s doc comment for why both are needed. It names
 * no plan: since 2026-10-10 a `FLEXIBLE` tenant is priced at Google's Flexible list price and
 * every other tenant at the annual-commitment one, and `listPriceNote` says which.
 */
export const ESTIMATE_SOURCE =
  "Estimated from Google's published list price for this SKU — not a rate you told us you pay.";

/**
 * Which plan a list-price estimate is priced at, and which way it errs for this tenant. A
 * `FLEXIBLE` tenant is priced at Google's Flexible list price and an `ANNUAL_COMMITMENT` one at
 * the annual price, so both match. An `UNKNOWN` tenant gets the annual price, the lower one, so
 * if it is on Flexible the estimate is low -- the safe direction; nothing is ever scaled up by a
 * guessed factor. Mirrors the backend's `SavingsLabels.listPriceNote` word for word, so the PDF
 * and the email say what the screen says.
 */
export function listPriceNote(planType: PlanType): string {
  switch (planType) {
    case "ANNUAL_COMMITMENT":
      return "Estimates use Google's annual-commitment list price, which matches the plan you declared.";
    case "FLEXIBLE":
      return "Estimates use Google's Flexible-plan list price, which matches the plan you declared.";
    case "UNKNOWN":
      return "Estimates use Google's annual-commitment list price. If you're on the Flexible plan, the real amounts are likely higher than shown.";
  }
}

/**
 * What a dormancy verdict can see (audit B2). Google's user usage report carries sign-ins,
 * Gmail, Drive and Chat, but no Calendar or Meet activity, so the limit is stated wherever a
 * verdict's evidence is shown rather than left for the admin to discover.
 */
const MEETINGS_ONLY_CONSEQUENCE = "so someone who only joins meetings can look inactive";

/** Kept word for word with `ReportHtml`'s coverage note in the PDF report. */
export const DORMANCY_COVERAGE_NOTE = `Activity is read from sign-ins, Gmail, mail apps such as Outlook (IMAP/POP), Drive and Chat. Google's usage report has no Calendar or Meet activity, ${MEETINGS_ONLY_CONSEQUENCE} — check before removing their licence.`;

/** Spec 2026-11-19 §1: said in a seat's drawer when its scan could not read mail-app use. */
export const MAIL_APP_UNREAD_NOTE = "Mail-app use (IMAP, POP, web) could not be read on this scan.";

/** Spec 2026-11-19 §1: a signal's name for the admin, beside its key. Only the mail-app keys have one. */
export const SIGNAL_LABELS: Readonly<Record<string, string>> = {
  "gmail:timestamp_last_imap": "Mail app (IMAP)",
  "gmail:timestamp_last_pop": "Mail app (POP)",
  "gmail:timestamp_last_webmail": "Gmail on the web",
};

/**
 * The same blind spot, short enough for the line under the dashboard's "Dormant seats" row:
 * the headline count is where an admin decides, and until this the limit was only stated inside
 * one seat's evidence drawer. Shares its consequence clause with `DORMANCY_COVERAGE_NOTE`.
 */
export const MEETINGS_ONLY_NOTE = `Meet and Calendar use alone isn't counted as activity, ${MEETINGS_ONLY_CONSEQUENCE}.`;

/**
 * A scan start refused by `ScanController`'s rate limit (a 429). Retrying at once can only be
 * refused again, so the notice says when to come back, from the server's `Retry-After`, rounded
 * up so it never sends the admin back early. `"daily"` is for a request only the daily cap can
 * refuse (one without `force`); `"any"` also covers the cooldown between forced scans, so it
 * claims no particular limit.
 */
export function scanLimitNotice(limit: "daily" | "any", retryAfterSeconds: number | null): string {
  const lead =
    limit === "daily"
      ? "You've reached today's limit for starting scans."
      : "A new scan can't start yet: there's a limit on how often scans can be started.";
  return `${lead} Try again ${retryWhen(retryAfterSeconds)}.`;
}

function retryWhen(seconds: number | null): string {
  if (seconds === null) return "later today";
  if (seconds <= 3600) {
    const minutes = Math.max(1, Math.ceil(seconds / 60));
    return `in about ${minutes} minute${minutes === 1 ? "" : "s"}`;
  }
  const hours = Math.ceil(seconds / 3600);
  return `in about ${hours} hours`;
}

/**
 * A `ScanStatus` as a human sentence fragment. The raw enum name is a wire value, never copy:
 * `SeatTable` rendered `PARTIAL`/`COMPLETE` straight into its caption until the final review.
 */
export const SCAN_STATUS_LABEL: Record<ScanStatus, string> = {
  QUEUED: "Scan queued",
  ROSTER_READY: "Checking which seats have been used",
  COMPLETE: "Complete scan",
  PARTIAL: "Partial scan",
  FAILED: "Scan did not finish",
};

/**
 * The at-renewal qualifier, shared by `Reconciliation` and `SeatTable` ("Releasable at renewal
 * (1 January 2027)" / "(renewal date unknown)"), so the two screens cannot invent a second
 * wording for the same contract-lock fact.
 *
 * A declared date that is already behind us is said to have passed, in `RenewalPlan`'s own
 * words for its `RENEWAL_PASSED` state, rather than labelling a figure as releasable at a
 * renewal that is over. "Passed" means strictly before today, as `RenewalPlanner` has it;
 * `today` is a parameter so the rule can be tested without a clock.
 */
export function atRenewalQualifier(renewalDate: string | null, today: string = todayIsoDate()): string {
  const condition = ", if you renew for fewer licences";
  if (!renewalDate) return `Releasable at renewal (renewal date unknown)${condition}`;
  if (renewalDate < today) {
    return `Releasable at renewal (the date you gave, ${formatLongDate(renewalDate)}, has passed — add the next one in Settings)${condition}`;
  }
  return `Releasable at renewal (${formatLongDate(renewalDate)})${condition}`;
}

/**
 * The `PARTIAL`-scan note, in `Reconciliation`'s own words. `count` is
 * `degradedVerdictCount` -- the number of verdicts reached without the full report set.
 */
export function degradedEvidenceNote(count: number): string {
  // A partial scan can leave every verdict untouched: e.g. each seat was seen active anyway.
  if (count === 0) return "Some usage reports were missing or incomplete, but no seat's verdict depended on them.";
  return `Some usage reports were missing or incomplete, so ${count} seat${count === 1 ? "" : "s"} ${
    count === 1 ? "is" : "are"
  } judged on incomplete evidence.`;
}

/**
 * Why archived users are missing from the seat list (audit B6). Releasing an Archived User
 * licence deletes the retained mailbox and Drive, so an archive is never offered as a saving.
 */
export function archivedSkippedNote(count: number): string {
  const users = count === 1 ? "1 archived user is" : `${count} archived users are`;
  return `${users} not judged: removing an archived user's licence deletes their retained mail and files, so it is never counted as a saving.`;
}

/**
 * The line that states what this product's method is for, in seats rather than euros.
 *
 * Deliberately phrased as what a *different* method would have done, not as a boast about
 * ours: "would have told you to reclaim" is checkable against the seat list, whereas "more
 * accurate" is not. It names the consequence -- a working account taken from someone using
 * it -- because that, not the euro difference, is what a wrong reclamation actually costs.
 *
 * Never rendered at zero -- "0 seats would have been wrong" invites the reading that the
 * distinction does not matter, when it means this domain simply has no such seats today.
 */
export function lastLoginMisleadingNote(count: number): string {
  const seats = count === 1 ? "1 seat is" : `${count} seats are`;
  const have = count === 1 ? "has" : "have";
  const them = count === 1 ? "it" : "them";
  return (
    `${seats} in use but ${have} not signed in recently — a tool that judged by last sign-in ` +
    `alone would have told you to reclaim ${them}.`
  );
}

/** AI seats: what the Gemini activity log covers. Shown wherever a no-activity count is. */
export const AI_COVERAGE_NOTE =
  "Google's Gemini activity log covers Gemini inside Gmail, Docs, Sheets, Slides, Meet and the other Workspace apps. It does not cover the standalone Gemini app, so someone with no activity here may still be using Gemini there.";

/** The product's name (decided 2026-10-05, after the domain workspaceradar.com). One constant, so
 *  the headers and the page title can't drift; `index.html` repeats it and `landing.test.tsx`
 *  checks that copy. */
export const PRODUCT_NAME = "WorkspaceRadar";

/** The name uses the word "Workspace", so every page says plainly whose product it is not
 *  (docs/SEO-KEYWORDS.md, the trademark note). Repeated word for word in `index.html`. */
export const NOT_AFFILIATED_NOTE =
  "WorkspaceRadar is not affiliated with or endorsed by Google. Google Workspace is a trademark of Google LLC.";
