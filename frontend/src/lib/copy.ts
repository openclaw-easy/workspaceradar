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
import type { ScanStatus } from "../api/types";
import { formatLongDate } from "../format/date";

/**
 * The accessible description carried on every `LIST_PRICE_ESTIMATE` figure, as both `title` and
 * `aria-description` -- see `Reconciliation.tsx`'s doc comment for why both are needed.
 */
export const ESTIMATE_SOURCE =
  "Estimated from Google's published list price for this SKU — not a rate you told us you pay.";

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
 * The at-renewal qualifier, in `Reconciliation`'s own words ("Releasable at renewal (1 January
 * 2027)" / "(renewal date unknown)"), so the seats screen cannot invent a second wording for
 * the same contract-lock fact.
 */
export function atRenewalQualifier(renewalDate: string | null): string {
  return renewalDate
    ? `Releasable at renewal (${formatLongDate(renewalDate)})`
    : "Releasable at renewal (renewal date unknown)";
}

/**
 * The `PARTIAL`-scan note, in `Reconciliation`'s own words. `count` is
 * `degradedVerdictCount` -- the number of verdicts reached without the full report set.
 */
export function degradedEvidenceNote(count: number): string {
  return `Some usage reports were missing, so ${count} seat${count === 1 ? "" : "s"} ${
    count === 1 ? "is" : "are"
  } judged on incomplete evidence.`;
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
  const them = count === 1 ? "it" : "them";
  return (
    `${seats} in use but have not signed in recently — a tool that judged by last sign-in ` +
    `alone would have told you to reclaim ${them}.`
  );
}

/** AI seats: what the Gemini activity log covers. Shown wherever a no-activity count is. */
export const AI_COVERAGE_NOTE =
  "Google's Gemini activity log covers Gemini inside Gmail, Docs, Sheets, Slides, Meet and the other Workspace apps. It does not cover the standalone Gemini app, so someone with no activity here may still be using Gemini there.";
