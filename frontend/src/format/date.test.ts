import { describe, expect, it } from "vitest";
import { formatLongDate, formatShortDate, formatShortDateTime, todayIsoDate } from "./date";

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
