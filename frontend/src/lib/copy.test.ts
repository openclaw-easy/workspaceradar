import { describe, expect, it } from "vitest";
import { atRenewalQualifier, lastLoginMisleadingNote } from "./copy";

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
