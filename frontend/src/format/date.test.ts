import { describe, expect, it } from "vitest";
import { formatLongDate, formatShortDate } from "./date";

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
