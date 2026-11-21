/** The spec's sentences, verbatim (scheduled actions spec §2, §5), and the ones the build chose around them. */
import { describe, expect, it } from "vitest";
import type { ScheduleDto } from "../api/types";
import {
  actionScheduleLine,
  runNowSuffix,
  scheduledCardLine,
  beforeRenewalLabel,
  costOfWaitingText,
  dateRangeHelp,
  releaseScheduledFor,
  renewalSuggestionText,
  scheduleButton,
  scheduledAllExplanation,
  scheduledAllText,
  scheduledChip,
  scheduledExplanation,
  scheduledForSuffix,
  scheduledHoldText,
  scheduledLine,
  scheduledText,
  scheduleReleasesButton,
  scheduleRefusalText,
  scheduleTheseFor,
  suspendedOnText,
} from "./scheduleCopy";

/** Due 06:00 Berlin on 15 December 2026 (05:00 UTC), runnable 72 hours, set on 21 November. */
const s: ScheduleDto = {
  scheduledFor: "2026-12-15",
  zone: "Europe/Berlin",
  dueAt: "2026-12-15T05:00:00Z",
  runBy: "2026-12-18T05:00:00Z",
  scheduledAt: "2026-11-21T10:00:00Z",
};

describe("schedule copy", () => {
  it("words the dialog's choice and the date it adds as the spec does", () => {
    expect(beforeRenewalLabel("2027-06-01")).toBe("The week before renewal (Tuesday 1 June 2027)");
    expect(scheduledExplanation("RELEASE_LICENCE", "2026-12-15", "06:00", "Europe/Berlin")).toBe(
      "I'll release this licence on Tuesday 15 December 2026 at 06:00 (Europe/Berlin). Until then nothing changes, and you can change the date or withdraw it. On the day it runs only if the account is still idle, the licence is still assigned, and your plan and renewal date are as they are now.",
    );
    expect(renewalSuggestionText("2027-06-08")).toBe("The seat is paid until 8 June 2027 either way. Lower your licence count for the renewal in the Admin console.");
    expect(scheduleButton("RELEASE_LICENCE")).toBe("Schedule release");
  });

  it("words a scheduled suspension without a licence", () => {
    const text = scheduledExplanation("SUSPEND_USER", "2026-12-15", "06:00", "Europe/Berlin");
    expect(text).toMatch(/^I'll suspend this account on Tuesday 15 December 2026 at 06:00 \(Europe\/Berlin\)\./);
    expect(text).not.toMatch(/licence/);
    expect(scheduleButton("SUSPEND_USER")).toBe("Schedule suspension");
  });

  it("says what waiting costs on Flexible and Unknown, and nothing without a figure or on an annual Workspace seat", () => {
    expect(costOfWaitingText("FLEXIBLE", false, "14.40 EUR")).toBe("Until then the licence stays assigned and is billed as now (about 14.40 EUR a month).");
    expect(costOfWaitingText("UNKNOWN", false, "14.40 EUR")).toBe("Until then the licence stays assigned and may be billed as now (about 14.40 EUR a month).");
    expect(costOfWaitingText("FLEXIBLE", false, null)).toBeNull();
    expect(costOfWaitingText("ANNUAL_COMMITMENT", false, "14.40 EUR")).toBeNull();
    // Ruling 197: an add-on's own terms are unknown, on any plan.
    expect(costOfWaitingText("ANNUAL_COMMITMENT", true, "10.00 EUR")).toBe("Until then the licence stays assigned and may be billed as now (about 10.00 EUR a month).");
    expect(costOfWaitingText("FLEXIBLE", false, "28.80 EUR", true)).toBe("Until then the licences stay assigned and are billed as now (about 28.80 EUR a month).");
  });

  it("words approve all with one date", () => {
    expect(scheduledAllExplanation(3, "2026-12-15", "06:00", "Europe/Berlin")).toMatch(/^I'll release these 3 licences on Tuesday 15 December 2026 at 06:00 \(Europe\/Berlin\)\./);
    expect(scheduledAllExplanation(1, "2026-12-15", "06:00", "Europe/Berlin")).toBe(scheduledExplanation("RELEASE_LICENCE", "2026-12-15", "06:00", "Europe/Berlin"));
    expect(scheduleReleasesButton(1)).toBe("Schedule 1 release");
    expect(scheduleReleasesButton(4)).toBe("Schedule 4 releases");
    expect(scheduledAllText(2, "2026-12-15")).toBe("Scheduled 2 releases for Tuesday 15 December 2026. Nothing changes until then.");
    expect(renewalSuggestionText("2027-06-08", true)).toMatch(/^The seats are paid until 8 June 2027/);
  });

  it("says the window and why it ends there", () => {
    expect(dateRangeHelp({ earliest: "2026-11-22", latest: "2027-05-31", latestReason: "RENEWAL" })).toBe("From 22 November 2026 to 31 May 2027 (the day before your renewal).");
    expect(dateRangeHelp({ earliest: "2026-11-22", latest: "2027-02-19", latestReason: "NINETY_DAYS" })).toMatch(/\(90 days from today\)\.$/);
    expect(dateRangeHelp({ earliest: "2026-11-22", latest: "2027-11-22", latestReason: "YEAR" })).toMatch(/\(a year from today\)\.$/);
  });

  it("words a scheduled card in the zone it was scheduled in", () => {
    expect(scheduledChip("2026-12-15")).toBe("Scheduled · 15 Dec 2026");
    expect(scheduledLine("RELEASE_LICENCE", s)).toBe("I'll release this on Tuesday 15 December 2026 at 06:00 (Europe/Berlin).");
    expect(scheduledLine("RELEASE_LICENCE", { ...s, zone: "America/New_York", dueAt: "2026-12-15T11:00:00Z" })).toBe(
      "I'll release this on Tuesday 15 December 2026 at 06:00 (America/New_York).",
    );
    expect(scheduledText("RELEASE_LICENCE", s)).toBe("Scheduled. I'll release this on Tuesday 15 December 2026 at 06:00 (Europe/Berlin). Nothing changes until then.");
    expect(suspendedOnText("2026-10-02")).toBe("Suspended on 2 October 2026 (Google's admin log).");
  });

  it("words the three holds as the spec does, with the row's own dates", () => {
    expect(scheduledHoldText("SCHEDULE_MISSED", s)).toBe(
      "This was due on 15 December 2026 and could not run by 18 December 2026, 06:00 (Europe/Berlin). Nothing changed. Pick a new date, run it now, or withdraw it.",
    );
    expect(scheduledHoldText("PLAN_CHANGED", s)).toBe("Your plan or renewal date changed after you scheduled this. Nothing will change until you confirm the date again.");
    expect(scheduledHoldText("NOT_PAID", s)).toBe(
      "Approved actions are part of the paid plan, and this domain's plan has ended. It runs on its date if the plan is renewed before 18 December 2026.",
    );
    expect(scheduledHoldText("RATE_LIMITED", s)).toBeNull();
  });

  it("words each refusal, and leaves every other code to the caller", () => {
    expect(scheduleRefusalText("RENEWAL_DATE_PASSED")).toBe("The renewal date has passed or is tomorrow; update it in Settings.");
    expect(scheduleRefusalText("DATE_OUT_OF_RANGE")).toMatch(/Nothing was scheduled/);
    expect(scheduleRefusalText("SCHEDULE_FULL")).toMatch(/at most 50 changes a day/);
    expect(scheduleRefusalText("NOT_SCHEDULABLE")).toMatch(/can't be scheduled/);
    expect(scheduleRefusalText("NOT_SCHEDULED")).toBe("This approval has no date to change.");
    expect(scheduleRefusalText("ALREADY_DECIDED")).toBeNull();
    expect(scheduleRefusalText(undefined)).toBeNull();
  });

  it("writes Activity's line from what the row carries, leaving out what it does not", () => {
    expect(actionScheduleLine({ scheduledFor: "2026-12-15", scheduledZone: "Europe/Berlin", dueAt: "2026-12-15T05:00:00Z", scheduledAt: "2026-11-21T10:00:00Z" })).toBe(
      "Scheduled for 15 Dec 2026, 06:00 (Europe/Berlin); date set 21 Nov 2026",
    );
    // Set at 23:30 UTC on 21 November, which is already 22 November in Berlin.
    expect(actionScheduleLine({ scheduledFor: "2026-12-15", scheduledZone: "Europe/Berlin", dueAt: "2026-12-15T05:00:00Z", scheduledAt: "2026-11-21T23:30:00Z" })).toMatch(/date set 22 Nov 2026$/);
    expect(actionScheduleLine({ scheduledFor: "2026-12-15" })).toBe("Scheduled for 15 Dec 2026");
    expect(actionScheduleLine({ scheduledFor: null })).toBeNull();
    expect(actionScheduleLine({})).toBeNull();
    // Ruling 657: a Run now keeps its moment on the evidence.
    expect(actionScheduleLine({ runNowAt: "2026-11-21T10:00:00Z" })).toBe("Run now on 21 Nov 2026");
    expect(runNowSuffix("2026-11-21T10:00:00Z")).toBe("run now on 21 Nov 2026");
  });

  it("words a scheduled card's line only while it can still keep it (ruling 654)", () => {
    const s = { scheduledFor: "2026-12-15", zone: "Europe/Berlin", dueAt: "2026-12-15T05:00:00Z", runBy: "2026-12-18T05:00:00Z", scheduledAt: "2026-11-21T10:00:00Z" };
    const before = Date.parse("2026-12-14T00:00:00Z");
    const after = Date.parse("2026-12-15T05:00:00Z");
    expect(scheduledCardLine("RELEASE_LICENCE", s, null, true, before)).toBe("I'll release this on Tuesday 15 December 2026 at 06:00 (Europe/Berlin).");
    expect(scheduledCardLine("RELEASE_LICENCE", s, "SCOPE_REQUIRED", true, before)).toMatch(/^I'll release this on/);
    for (const h of ["SCHEDULE_MISSED", "PLAN_CHANGED", "NOT_PAID"] as const) expect(scheduledCardLine("RELEASE_LICENCE", s, h, true, before)).toBeNull();
    expect(scheduledCardLine("RELEASE_LICENCE", s, null, false, before)).toBeNull();
    expect(scheduledCardLine("RELEASE_LICENCE", s, null, true, after)).toBe("This was due on Tuesday 15 December 2026 at 06:00 (Europe/Berlin).");
    expect(scheduledCardLine("RELEASE_LICENCE", s, "SCAN_STALE", true, after)).toMatch(/^This was due on/);
  });

  it("words Home's and the planner's lines", () => {
    expect(scheduledForSuffix("2026-12-15")).toBe("scheduled for 15 Dec 2026");
    expect(releaseScheduledFor("2026-12-15")).toBe("Release scheduled for 15 Dec 2026");
    expect(scheduleTheseFor("2027-05-25")).toBe("Schedule these releases for 25 May 2027");
  });
});
