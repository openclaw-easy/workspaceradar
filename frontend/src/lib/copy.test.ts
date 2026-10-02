import { describe, expect, it } from "vitest";
import { ESTIMATE_SOURCE, atRenewalQualifier, lastLoginMisleadingNote, listPriceNote } from "./copy";

// The seeded list prices are Google's annual-commitment rates (pricing CSV, confirmed 2026-10-02).
// These strings must match the backend's SavingsLabels.listPriceNote word for word.
describe("listPriceNote", () => {
  it("tells an annual tenant the estimate matches their plan, with no overstatement warning", () => {
    expect(listPriceNote("ANNUAL_COMMITMENT")).toBe(
      "Estimates use Google's annual-commitment list price, which matches the plan you declared.",
    );
  });

  it("tells a flexible tenant the estimate is low, because flexible costs more per seat", () => {
    expect(listPriceNote("FLEXIBLE")).toBe(
      "Estimates use Google's annual-commitment list price. The Flexible plan costs more per seat, so the real amounts are likely higher than shown.",
    );
  });

  it("tells an undeclared plan which list price was used, and what Flexible would mean", () => {
    expect(listPriceNote("UNKNOWN")).toBe(
      "Estimates use Google's annual-commitment list price. If you're on the Flexible plan, the real amounts are likely higher than shown.",
    );
  });

  it("never says a list price overstates, and the per-figure description names the annual plan", () => {
    for (const plan of ["ANNUAL_COMMITMENT", "FLEXIBLE", "UNKNOWN"] as const) {
      expect(listPriceNote(plan)).not.toMatch(/overstate/i);
    }
    expect(ESTIMATE_SOURCE).toContain("annual-commitment list price");
  });
});

describe("lastLoginMisleadingNote", () => {
  it("agrees in number for one seat -- 'has', not 'have'", () => {
    expect(lastLoginMisleadingNote(1)).toBe(
      "1 seat is in use but has not signed in recently — a tool that judged by last sign-in " +
        "alone would have told you to reclaim it.",
    );
  });

  it("agrees in number for several seats", () => {
    expect(lastLoginMisleadingNote(4)).toBe(
      "4 seats are in use but have not signed in recently — a tool that judged by last sign-in " +
        "alone would have told you to reclaim them.",
    );
  });
});

describe("atRenewalQualifier", () => {
  it("names the renewal date when it is today or later", () => {
    expect(atRenewalQualifier("2027-01-01", "2026-09-27")).toBe("Releasable at renewal (1 January 2027)");
    expect(atRenewalQualifier("2026-09-27", "2026-09-27")).toBe("Releasable at renewal (27 September 2026)");
  });

  it("says the date has passed, in RenewalPlan's words, and where to add the next one", () => {
    expect(atRenewalQualifier("2026-03-01", "2026-09-27")).toBe(
      "Releasable at renewal (the date you gave, 1 March 2026, has passed — add the next one in Settings)",
    );
  });

  it("says the date is unknown when none was declared", () => {
    expect(atRenewalQualifier(null, "2026-09-27")).toBe("Releasable at renewal (renewal date unknown)");
  });
});
