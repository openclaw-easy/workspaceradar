/**
 * Copy of scheduled approved actions (docs/superpowers/specs/2026-11-21-scheduled-actions-design.md §2, §5): the When group,
 * the sentences a chosen date adds, a scheduled card, its holds, Home's Scheduled section, Activity's line and the renewal
 * planner's. One file, so a wording ruling changes one place. The spec's sentences are kept word for word but in the first person
 * ("I'll release…" for "Radar releases…"), the voice the card's other holds and answers already use (Batch C review item 5); the
 * rest are rulings, listed in the batch report.
 *
 * The one rule: nothing here says a change happened. A scheduled approval is a decision with a date; until Google answers on
 * the day, "nothing changes" is the only true thing to say about the domain (Rule 8).
 */
import type { HoldReason, LatestReason, PlanType, ProposalKind, ScheduleDto, ScheduleOptionsDto } from "../api/types";
import { formatDateTimeIn, formatLongDate, formatMediumDate, formatTimeIn, formatWeekdayDate, isoDateIn } from "../format/date";

// ---- the When group (spec §5.1) ----

export const WHEN_LEGEND = "When";
export const NOW = "Now";
export const ON_A_DATE = "On a date";
export const DATE_LABEL = "Date";
export const beforeRenewalLabel = (date: string) => `The week before renewal (${formatWeekdayDate(date)})`;
export const OPTIONS_LOADING = "Loading the dates you can choose…";
/** Ruling 643's sentence: the options endpoint's 409, offering only Now. */
export const RENEWAL_DATE_PASSED_TEXT = "The renewal date has passed or is tomorrow; update it in Settings.";
/** A failed options read leaves only Now (plan Task 6); it says so rather than hiding the choice. */
export const OPTIONS_UNAVAILABLE = "The dates you can choose didn't load, so this can only run now. Close this and try again to pick a date.";
/** The same failure where Now is not offered (Change date). */
export const OPTIONS_UNAVAILABLE_NO_NOW = "The dates you can choose didn't load. Close this and try again.";

const UNTIL: Record<LatestReason, string> = {
  RENEWAL: "the day before your renewal",
  NINETY_DAYS: "90 days from today",
  YEAR: "a year from today",
};

/** Under the date field: the window the server allows, both ends included, and why it ends there. */
export function dateRangeHelp(o: Pick<ScheduleOptionsDto, "earliest" | "latest" | "latestReason">): string {
  return `From ${formatLongDate(o.earliest)} to ${formatLongDate(o.latest)} (${UNTIL[o.latestReason] ?? "the latest date allowed"}).`;
}

/** A typed date outside the window: never sent (the button stays disabled). */
export function dateOutsideText(o: Pick<ScheduleOptionsDto, "earliest" | "latest">): string {
  return `Pick a date from ${formatLongDate(o.earliest)} to ${formatLongDate(o.latest)}.`;
}

// ---- what a chosen date adds to the dialog (spec §2, §5.1) ----

/** Spec §5.1, verbatim for a release; a suspension says what it does instead and leaves out the licence. */
export function scheduledExplanation(kind: ProposalKind, date: string, dueTime: string, zone: string): string {
  const day = formatWeekdayDate(date);
  if (kind === "SUSPEND_USER") {
    return (
      `I'll suspend this account on ${day} at ${dueTime} (${zone}). Until then nothing changes, and you can change the date or ` +
      "withdraw it. On the day it runs only if the account is still idle, and your plan and renewal date are as they are now."
    );
  }
  return (
    `I'll release this licence on ${day} at ${dueTime} (${zone}). Until then nothing changes, and you can change the date or ` +
    "withdraw it. On the day it runs only if the account is still idle, the licence is still assigned, and your plan and renewal " +
    "date are as they are now."
  );
}

/** The approve-all dialog's form of the same sentence: one date for the whole list (spec §6). */
export function scheduledAllExplanation(n: number, date: string, dueTime: string, zone: string): string {
  if (n === 1) return scheduledExplanation("RELEASE_LICENCE", date, dueTime, zone);
  return (
    `I'll release these ${n} licences on ${formatWeekdayDate(date)} at ${dueTime} (${zone}). Until then nothing changes, and you ` +
    "can change the date or withdraw any of them. On the day each runs only if the account is still idle, the licence is still " +
    "assigned, and your plan and renewal date are as they are now."
  );
}

/** Spec §5.1: the renewal suggestion's one more sentence. */
export function renewalSuggestionText(renewalDate: string, many = false): string {
  return `${many ? "The seats are" : "The seat is"} paid until ${formatLongDate(renewalDate)} either way. Lower your licence count for the renewal in the Admin console.`;
}

/**
 * Spec §2 (ruling 608): on Flexible or Unknown a date costs money, so it says so; no figure, no sentence. An add-on is billed on
 * terms the app cannot see (ruling 197), so on any plan it "may be billed". Annual Workspace seats are paid until renewal either
 * way: no sentence.
 */
export function costOfWaitingText(planType: PlanType, addOn: boolean, figure: string | null, many = false): string | null {
  if (figure === null) return null;
  if (planType === "ANNUAL_COMMITMENT" && !addOn) return null;
  const may = planType === "UNKNOWN" || addOn;
  const subject = many ? "the licences stay assigned and" : "the licence stays assigned and";
  const billed = many ? (may ? "may be billed as now" : "are billed as now") : may ? "may be billed as now" : "is billed as now";
  return `Until then ${subject} ${billed} (about ${figure} a month).`;
}

export const SCHEDULE_RELEASE = "Schedule release";
export const SCHEDULE_SUSPENSION = "Schedule suspension";
export const scheduleButton = (kind: ProposalKind) => (kind === "SUSPEND_USER" ? SCHEDULE_SUSPENSION : SCHEDULE_RELEASE);
export const scheduleReleasesButton = (n: number) => `Schedule ${n} ${n === 1 ? "release" : "releases"}`;

/** Spec §2 (ruling 607): context beside the date field and on the card; it suggests nothing. */
export const suspendedOnText = (date: string) => `Suspended on ${formatLongDate(date)} (Google's admin log).`;

// ---- a scheduled card (spec §5.2) ----

export const scheduledChip = (date: string) => `Scheduled · ${formatMediumDate(date)}`;

/** "I'll release this on Tuesday 15 December 2026 at 06:00 (Europe/Berlin)." The time is the stored `dueAt`, in the stored zone. */
export function scheduledLine(kind: ProposalKind, s: ScheduleDto): string {
  const verb = kind === "SUSPEND_USER" ? "suspend this account" : "release this";
  return `I'll ${verb} on ${formatWeekdayDate(s.scheduledFor)} at ${formatTimeIn(s.dueAt, s.zone)}.`;
}

/** The holds a scheduled row waits on the admin for (spec §5.2): the card's hold text says what to do instead. */
const WAITS_FOR_YOU: ReadonlySet<HoldReason> = new Set(["SCHEDULE_MISSED", "PLAN_CHANGED", "NOT_PAID"]);

/**
 * The line under a scheduled card's chip (ruling 654), or null. "I'll release this on …" is a promise, so it is said only while
 * the row can keep it: not while it waits for the admin (missed, plan changed, not paid: the hold says what to do), not while
 * actions are off (nothing runs), and not once its time has passed, when it says when it was due instead (a hold for a scan or
 * the rate says why it has not run).
 */
export function scheduledCardLine(kind: ProposalKind, s: ScheduleDto, hold: HoldReason | null, actionsEnabled: boolean, now: number = Date.now()): string | null {
  if (!actionsEnabled || (hold !== null && WAITS_FOR_YOU.has(hold))) return null;
  if (now >= Date.parse(s.dueAt)) return `This was due on ${formatWeekdayDate(s.scheduledFor)} at ${formatTimeIn(s.dueAt, s.zone)}.`;
  return scheduledLine(kind, s);
}

/** After the figure's qualifier on a scheduled card (spec §3.3): the figure is the approved one, not re-priced. */
export const AS_PRICED = "as priced when you scheduled it";

/** Spec §5.2's three holds, worded with the row's own dates; any other hold keeps its usual words. */
export function scheduledHoldText(h: HoldReason, s: ScheduleDto): string | null {
  switch (h) {
    case "SCHEDULE_MISSED":
      return `This was due on ${formatLongDate(s.scheduledFor)} and could not run by ${formatDateTimeIn(s.runBy, s.zone)}. Nothing changed. Pick a new date, run it now, or withdraw it.`;
    case "PLAN_CHANGED":
      return PLAN_CHANGED_TEXT;
    case "NOT_PAID":
      return `Approved actions are part of the paid plan, and this domain's plan has ended. It runs on its date if the plan is renewed before ${formatLongDate(isoDateIn(s.runBy, s.zone))}.`;
    default:
      return null;
  }
}

export const PLAN_CHANGED_TEXT = "Your plan or renewal date changed after you scheduled this. Nothing will change until you confirm the date again.";
/** The holds without a schedule to word them with (ruling 610: `NOT_PAID` holds an immediate approval too). */
export const SCHEDULE_MISSED_TEXT = "This missed its date. Nothing changed. Pick a new date, run it now, or withdraw it.";
export const NOT_PAID_TEXT = "Approved actions are part of the paid plan, and this domain's plan has ended. It runs if the plan is renewed before the approval expires.";

/** What an approval with a date stands at, said once the dialog closes: nothing has changed yet. */
export function scheduledText(kind: ProposalKind, s: ScheduleDto): string {
  return `Scheduled. ${scheduledLine(kind, s)} Nothing changes until then.`;
}

export const CHANGE_DATE = "Change date";
export const RUN_NOW = "Run now";
export const CHANGE_DATE_TITLE = "Change the date";
/** Change date's button on a `PLAN_CHANGED` row whose own date is chosen: confirming it (spec §4.1). */
export const CONFIRM_DATE = "Confirm date";
export const DATE_CHANGED = "Date changed.";
export const runNowTitle = (title: string) => `${title} now?`;
export function runNowConfirm(kind: ProposalKind): string {
  return kind === "SUSPEND_USER" ? "Suspend account now" : "Release licence now";
}
export const runNowWasScheduled = (date: string) => `It was scheduled for ${formatWeekdayDate(date)}; it runs now instead.`;
export const RESCHEDULE_NOT_DONE = "That didn't go through, so nothing changed. Try again.";
export const RESCHEDULE_UNCONFIRMED = "I couldn't confirm whether that went through. Check under Activity before you try again.";
export const dateChangedUnread = (date: string) => `Date changed to ${formatWeekdayDate(date)}. Reload the page to see it here.`;

// ---- refusals (spec §1.3, §4.1, §8) ----

/** A refusal of a dated approval or a date change, or null for a code that is not one of these. */
export function scheduleRefusalText(code: string | null | undefined): string | null {
  switch (code) {
    case "DATE_OUT_OF_RANGE":
      return "That date can't be chosen any more. Nothing was scheduled. Pick another date.";
    case "SCHEDULE_FULL":
      return `That date is full: I make at most 50 changes a day in one domain, and keep at most 200 waiting for a date. Nothing was scheduled. Pick another date.`;
    case "NOT_SCHEDULABLE":
      return "This can't be scheduled: an undo or a review runs now or not at all.";
    case "NOT_SCHEDULED":
      return "This approval has no date to change.";
    case "RENEWAL_DATE_PASSED":
      return RENEWAL_DATE_PASSED_TEXT;
    default:
      return null;
  }
}

/** Approve all's per-id reasons, as clauses. */
export const SCHEDULE_REFUSED: Record<string, string> = {
  SCHEDULE_FULL: "the date is full",
  NOT_SCHEDULABLE: "can't be scheduled",
};

/** Approve all with a date: nothing runs, so there is nothing to wait for and nothing to count yet. */
export function scheduledAllText(n: number, date: string): string {
  return `Scheduled ${n} ${n === 1 ? "release" : "releases"} for ${formatWeekdayDate(date)}. Nothing changes until then.`;
}

// ---- Home (spec §5.3) ----

export const SCHEDULED_HEADING = "Scheduled";
export const SCHEDULED_INTRO = "You approved these for a later date. Nothing changes until then; you can change the date, run one now, or withdraw it.";
/** Done recently, after the title of a scheduled run or preflight skip. */
export const scheduledForSuffix = (date: string) => `scheduled for ${formatMediumDate(date)}`;

/** The day of an instant in the browser's own zone: a Run now keeps no zone of its own. */
function localDay(isoInstant: string): string {
  return formatMediumDate(isoDateIn(isoInstant, Intl.DateTimeFormat().resolvedOptions().timeZone));
}

/** Done recently, after the title of an action whose schedule the admin overrode with Run now (ruling 657). */
export const runNowSuffix = (runNowAt: string) => `run now on ${localDay(runNowAt)}`;

// ---- Activity (spec §5.4) ----

/**
 * "Scheduled for 15 Dec 2026, 06:00 (Europe/Berlin); date set 21 Nov 2026". The time and the day the date was set are read in
 * the zone the date was set in; a part the row does not carry is left out, never guessed.
 */
export function actionScheduleLine(a: {
  scheduledFor?: string | null;
  scheduledZone?: string | null;
  dueAt?: string | null;
  scheduledAt?: string | null;
  runNowAt?: string | null;
}): string | null {
  // Ruling 657: a schedule the admin overrode ran as an immediate approval; its evidence keeps the moment of the Run now.
  if (!a.scheduledFor) return a.runNowAt ? `Run now on ${localDay(a.runNowAt)}` : null;
  const zone = a.scheduledZone ?? null;
  const time = a.dueAt && zone ? `, ${formatTimeIn(a.dueAt, zone)}` : "";
  const set = a.scheduledAt && zone ? `; date set ${formatMediumDate(isoDateIn(a.scheduledAt, zone))}` : "";
  return `Scheduled for ${formatMediumDate(a.scheduledFor)}${time}${set}`;
}

/** The Proposals tab's link to the card that changes the date (Home, by `?proposal=`). */
export const CHANGE_ON_HOME = "Change the date or run it now";

// ---- the renewal planner (spec §5.5) ----

export const releaseScheduledFor = (date: string) => `Release scheduled for ${formatMediumDate(date)}`;
export const scheduleTheseFor = (date: string) => `Schedule these releases for ${formatLongDate(date)}`;
/** Under the button: it only opens the dialog, which is where the approval is given (Rule 8). */
export const SCHEDULE_THESE_NOTE = "You see the list and confirm it before anything is scheduled.";
