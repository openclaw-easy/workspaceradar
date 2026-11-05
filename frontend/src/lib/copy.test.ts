import { describe, expect, it } from "vitest";
import {
  ESTIMATE_SOURCE,
  atRenewalQualifier,
  degradedEvidenceNote,
  DORMANCY_COVERAGE_NOTE,
  lastLoginMisleadingNote,
  listPriceNote,
  MEETINGS_ONLY_NOTE,
  scanLimitNotice,
} from "./copy";

// Since 2026-10-10 a FLEXIBLE tenant is priced at Google's Flexible list price, everyone else at
// the annual-commitment one (pricing CSV). These strings must match the backend's SavingsLabels.listPriceNote word for word.
describe("listPriceNote", () => {
  it("tells an annual tenant the estimate matches their plan, with no overstatement warning", () => {
    expect(listPriceNote("ANNUAL_COMMITMENT")).toBe(
      "Estimates use Google's annual-commitment list price, which matches the plan you declared.",
    );
  });

  it("tells a flexible tenant the estimate uses the Flexible price and matches their plan, with no understatement warning", () => {
    expect(listPriceNote("FLEXIBLE")).toBe(
      "Estimates use Google's Flexible-plan list price, which matches the plan you declared.",
    );
    expect(listPriceNote("FLEXIBLE")).not.toMatch(/higher than shown|annual-commitment/);
  });

  it("tells an undeclared plan which list price was used, and what Flexible would mean", () => {
    expect(listPriceNote("UNKNOWN")).toBe(
      "Estimates use Google's annual-commitment list price. If you're on the Flexible plan, the real amounts are likely higher than shown.",
    );
  });

  it("never says a list price overstates, and the per-figure description names no plan, since it is either", () => {
    for (const plan of ["ANNUAL_COMMITMENT", "FLEXIBLE", "UNKNOWN"] as const) {
      expect(listPriceNote(plan)).not.toMatch(/overstate/i);
    }
    expect(ESTIMATE_SOURCE).toContain("published list price");
    expect(ESTIMATE_SOURCE).not.toMatch(/annual|flexible/i);
  });
});

describe("scanLimitNotice", () => {
  it("says the daily limit was reached and when to try again, in minutes under an hour", () => {
    expect(scanLimitNotice("daily", 420)).toBe(
      "You've reached today's limit for starting scans. Try again in about 7 minutes.",
    );
    expect(scanLimitNotice("daily", 30)).toBe(
      "You've reached today's limit for starting scans. Try again in about 1 minute.",
    );
  });

  it("rounds up to whole hours past an hour, so it never says 'try again' too early", () => {
    expect(scanLimitNotice("daily", 3601)).toBe(
      "You've reached today's limit for starting scans. Try again in about 2 hours.",
    );
  });

  it("says 'later today' when the server gave no time", () => {
    expect(scanLimitNotice("daily", null)).toBe(
      "You've reached today's limit for starting scans. Try again later today.",
    );
  });

  it("does not claim the daily limit for a refusal that may be the cooldown between forced scans", () => {
    expect(scanLimitNotice("any", 600)).toBe(
      "A new scan can't start yet: there's a limit on how often scans can be started. Try again in about 10 minutes.",
    );
  });
});

describe("MEETINGS_ONLY_NOTE", () => {
  it("is the same blind spot the evidence drawer states, in the same words", () => {
    // The dashboard row and the drawer say one fact; built from one clause, they cannot drift.
    expect(MEETINGS_ONLY_NOTE).toBe(
      "Meet and Calendar use alone isn't counted as activity, so someone who only joins meetings can look inactive.",
    );
    expect(DORMANCY_COVERAGE_NOTE).toContain("so someone who only joins meetings can look inactive");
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
    expect(atRenewalQualifier("2027-01-01", "2026-09-27")).toBe("Releasable at renewal (1 January 2027), if you renew for fewer licences");
    expect(atRenewalQualifier("2026-09-27", "2026-09-27")).toBe("Releasable at renewal (27 September 2026), if you renew for fewer licences");
  });

  it("says the date has passed, in RenewalPlan's words, and where to add the next one", () => {
    expect(atRenewalQualifier("2026-03-01", "2026-09-27")).toBe(
      "Releasable at renewal (the date you gave, 1 March 2026, has passed — add the next one in Settings), if you renew for fewer licences",
    );
  });

  it("says the date is unknown when none was declared", () => {
    expect(atRenewalQualifier(null, "2026-09-27")).toBe("Releasable at renewal (renewal date unknown), if you renew for fewer licences");
  });
});

describe("degradedEvidenceNote", () => {
  // The backend's ReportHtml.degradedNote says the same, word for word.
  it("counts the seats judged on incomplete evidence", () => {
    expect(degradedEvidenceNote(1)).toBe("Some usage reports were missing or incomplete, so 1 seat is judged on incomplete evidence.");
    expect(degradedEvidenceNote(3)).toBe("Some usage reports were missing or incomplete, so 3 seats are judged on incomplete evidence.");
  });

  it("never counts zero seats: a partial scan can leave every verdict standing", () => {
    expect(degradedEvidenceNote(0)).toBe("Some usage reports were missing or incomplete, but no seat's verdict depended on them.");
  });
});
