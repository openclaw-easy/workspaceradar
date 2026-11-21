import { describe, expect, it } from "vitest";
import { formatDateTimeIn, formatLongDate, formatMediumDate, formatRelativeDays, formatShortDate, formatShortDateTime, formatTimeIn, formatWeekdayDate, isoDateIn, todayIsoDate } from "./date";

describe("formatLongDate", () => {
  it("renders a full day, month name and year", () => {
    // The literal case the reconciliation's renewal-date guard asserts on (Task 22 brief).
    expect(formatLongDate("2027-03-31")).toBe("31 March 2027");
  });

  it("does not shift the calendar date across a timezone boundary", () => {
    expect(formatLongDate("2026-01-01")).toBe("1 January 2026");
  });
});

describe("formatShortDate", () => {
  it("renders a day and abbreviated month, no year", () => {
    expect(formatShortDate("2026-09-16")).not.toMatch(/2026/);
    expect(formatShortDate("2026-09-16")).toMatch(/^16 Sep/);
  });
});

describe("formatShortDateTime", () => {
  it("renders a day, month and 24-hour time from an ISO instant (SavingsDto.pricedAt)", () => {
    // The literal case the reconciliation caption's fix-round guard asserts on: "priced 16 Sep,
    // 08:00" must come from `savings.pricedAt`, not be omitted just because it was fetched and
    // previously unused.
    const formatted = formatShortDateTime("2026-09-16T08:00:00Z");
    expect(formatted).toMatch(/^16 Sep/);
    expect(formatted).toMatch(/08:00/);
    expect(formatted).not.toMatch(/2026/);
  });

  it("does not shift the time across a timezone boundary (pinned to UTC)", () => {
    expect(formatShortDateTime("2026-01-01T00:00:00Z")).toMatch(/00:00/);
  });

  it("says the time is UTC, so an admin in Berlin does not read 08:00 as their own clock (B23)", () => {
    expect(formatShortDateTime("2026-09-16T08:00:00Z")).toMatch(/08:00 UTC$/);
  });
});

describe("todayIsoDate", () => {
  it("is the admin's own calendar day, not UTC's (B23)", () => {
    // 00:30 local time on 30 September: in any zone east of UTC, UTC is still on the 29th.
    expect(todayIsoDate(new Date(2026, 8, 30, 0, 30))).toBe("2026-09-30");
    expect(todayIsoDate(new Date(2026, 0, 5, 23, 59))).toBe("2026-01-05");
  });
});

describe("formatRelativeDays", () => {
  const now = new Date("2026-10-05T12:00:00Z");
  it("reads recent days, weeks, months and years naturally", () => {
    expect(formatRelativeDays("2026-10-05T08:00:00Z", now)).toBe("today");
    expect(formatRelativeDays("2026-10-04T08:00:00Z", now)).toBe("yesterday");
    expect(formatRelativeDays("2026-09-30T08:00:00Z", now)).toBe("5 days ago");
    expect(formatRelativeDays("2026-09-14T08:00:00Z", now)).toBe("3 weeks ago");
    expect(formatRelativeDays("2026-06-01T08:00:00Z", now)).toBe("4 months ago");
    expect(formatRelativeDays("2024-06-01T08:00:00Z", now)).toBe("2 years ago");
  });
  it("treats a future instant as today", () => {
    expect(formatRelativeDays("2026-10-06T08:00:00Z", now)).toBe("today");
  });
});

describe("scheduled dates and times (scheduled actions spec §5)", () => {
  it("formats a scheduled date with its weekday, and in short with its year", () => {
    expect(formatWeekdayDate("2026-12-15")).toBe("Tuesday 15 December 2026");
    expect(formatMediumDate("2026-12-15")).toBe("15 Dec 2026");
  });

  it("reads a due time in the zone it was scheduled in, never the viewer's", () => {
    expect(formatTimeIn("2026-12-15T05:00:00Z", "Europe/Berlin")).toBe("06:00 (Europe/Berlin)");
    // Summer time: 06:00 in Berlin is 04:00 UTC.
    expect(formatTimeIn("2026-06-15T04:00:00Z", "Europe/Berlin")).toBe("06:00 (Europe/Berlin)");
    expect(formatTimeIn("2026-12-15T11:00:00Z", "America/New_York")).toBe("06:00 (America/New_York)");
  });

  it("shows a zone this browser does not know in UTC, and says so", () => {
    expect(formatTimeIn("2026-12-15T05:00:00Z", "Not/AZone")).toBe("05:00 (UTC)");
    expect(isoDateIn("2026-12-15T23:30:00Z", "Not/AZone")).toBe("2026-12-15");
  });

  it("takes the calendar date of an instant in a zone", () => {
    expect(isoDateIn("2026-11-21T23:30:00Z", "Europe/Berlin")).toBe("2026-11-22");
    expect(isoDateIn("2026-11-22T03:00:00Z", "America/Los_Angeles")).toBe("2026-11-21");
    expect(formatDateTimeIn("2026-12-18T05:00:00Z", "Europe/Berlin")).toBe("18 December 2026, 06:00 (Europe/Berlin)");
  });
});
