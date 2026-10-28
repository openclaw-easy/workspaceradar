import { describe, expect, it } from "vitest";
import type { ChangeLineKind, FindingKind, ProposalDto, ProposalKind } from "../api/types";
import {
  changeHref,
  changeLabel,
  decisionErrorText,
  figureText,
  filterFor,
  findingHref,
  findingCountLabel,
  findingLabel,
  nextRunText,
  planRealisable,
  proposalTitle,
  watchHref,
  watchLabel,
} from "./agent";

const FINDING_KINDS: FindingKind[] = [
  "DORMANT_SEAT",
  "SUSPENDED_STILL_LICENSED",
  "NEVER_USED_LICENCE",
  "AT_RISK_BEFORE_RENEWAL",
  "UNUSED_AI_ADDON",
  "UNASSIGNED_SEAT",
  "SHARED_MAILBOX_ON_PAID_SEAT",
  "EDITION_OVERSIZED",
  "MAIL_FORWARDED_OUTSIDE",
  "NO_2SV",
  "ADMIN_ROLE",
  "THIRD_PARTY_APP",
  "NEW_USER",
  "USER_GONE",
];
const CHANGE_KINDS: ChangeLineKind[] = [
  "BECAME_DORMANT",
  "RETURNED_TO_ACTIVITY",
  "RELEASED",
  "NEW_USERS",
  "USERS_GONE",
  "NEW_ADMIN_ROLES",
  "NEW_OUTSIDE_FORWARDING",
];
const PROPOSAL_KINDS: ProposalKind[] = ["RELEASE_LICENCE", "SUSPEND_USER", "UNSUSPEND_USER", "REASSIGN_LICENCE", "REVIEW"];

function looksFinished(label: string) {
  expect(label.trim().length).toBeGreaterThan(0);
  expect(label).not.toContain("--");
  expect(label).not.toMatch(/undefined|null|NaN/);
}

describe("agent labels", () => {
  it("has a label for every finding kind, change kind and proposal kind", () => {
    for (const k of FINDING_KINDS) {
      looksFinished(findingLabel(k));
      looksFinished(findingCountLabel(k, 1));
      looksFinished(findingCountLabel(k, 5));
      looksFinished(watchLabel(k, 1));
      looksFinished(watchLabel(k, 2));
    }
    for (const k of CHANGE_KINDS) {
      looksFinished(changeLabel(k, 1));
      looksFinished(changeLabel(k, 3));
    }
    for (const k of PROPOSAL_KINDS) {
      looksFinished(proposalTitle(k, "Business Standard"));
      looksFinished(proposalTitle(k, null));
    }
  });

  it("keeps the hygiene labels factual", () => {
    expect(findingLabel("NO_2SV")).toBe("without 2-step verification");
    expect(findingLabel("ADMIN_ROLE")).toBe("admin roles");
    expect(findingLabel("THIRD_PARTY_APP")).toBe("third-party apps authorised");
    for (const k of ["NO_2SV", "ADMIN_ROLE", "THIRD_PARTY_APP", "MAIL_FORWARDED_OUTSIDE"] as const) {
      expect(findingLabel(k)).not.toMatch(/risk|danger|threat|alert|warning|breach|urgent/i);
    }
  });

  it("counts in the singular and the plural", () => {
    expect(changeLabel("BECAME_DORMANT", 1)).toBe("1 seat became inactive");
    expect(changeLabel("BECAME_DORMANT", 3)).toBe("3 seats became inactive");
    expect(changeLabel("RELEASED", 2)).toBe("2 licences released");
    expect(changeLabel("NEW_OUTSIDE_FORWARDING", 1)).toBe("1 account started forwarding mail outside the domain");
    expect(watchLabel("NO_2SV", 1)).toBe("1 account without 2-step verification");
    expect(watchLabel("ADMIN_ROLE", 2)).toBe("2 admin roles");
    expect(watchLabel("AT_RISK_BEFORE_RENEWAL", 4)).toBe("4 seats likely unused by renewal");
  });

  it("counts findings in the singular and the plural", () => {
    expect(findingCountLabel("DORMANT_SEAT", 1)).toBe("1 inactive seat");
    expect(findingCountLabel("DORMANT_SEAT", 4)).toBe("4 inactive seats");
    expect(findingCountLabel("NO_2SV", 1)).toBe("1 without 2-step verification");
  });

  it("reads a plan as when its savings can be had", () => {
    expect(planRealisable("FLEXIBLE")).toBe("NOW");
    expect(planRealisable("ANNUAL_COMMITMENT")).toBe("AT_RENEWAL");
    expect(planRealisable("UNKNOWN")).toBe("UNKNOWN_PLAN");
  });

  it("names the licence a release is for", () => {
    expect(proposalTitle("RELEASE_LICENCE", "Business Plus")).toBe("Release the Business Plus licence");
    expect(proposalTitle("RELEASE_LICENCE", null)).toBe("Release the licence");
    expect(proposalTitle("REVIEW", null)).toBe("Review in the Admin console");
  });
});

describe("agent links", () => {
  it("opens People on the matching filter where one exists", () => {
    expect(filterFor("BECAME_DORMANT")).toBe("DORMANT");
    expect(filterFor("RETURNED_TO_ACTIVITY")).toBe("ACTIVE");
    expect(filterFor("NEW_USERS")).toBeNull();
    expect(changeHref("BECAME_DORMANT")).toBe("/people?filter=DORMANT");
    expect(changeHref("NEW_ADMIN_ROLES")).toBe("/security");
    expect(changeHref("USERS_GONE")).toBeNull();
    for (const k of CHANGE_KINDS) changeHref(k);
  });

  it("links watch lines and finding chips to where they can be looked at", () => {
    expect(watchHref("AT_RISK_BEFORE_RENEWAL")).toBe("/people?filter=AT_RISK_BEFORE_RENEWAL");
    expect(watchHref("NEVER_USED_LICENCE")).toBe("/people?filter=NEVER_USED");
    expect(watchHref("NO_2SV")).toBe("/security");
    expect(findingHref("DORMANT_SEAT")).toBe("/people?filter=DORMANT");
    expect(findingHref("SUSPENDED_STILL_LICENSED")).toBe("/people?filter=DORMANT_SUSPENDED");
    expect(findingHref("UNUSED_AI_ADDON")).toBe("/people/ai");
    expect(findingHref("NEW_USER")).toBeNull();
    for (const k of FINDING_KINDS) findingHref(k);
  });
});

describe("decisionErrorText", () => {
  it("says each refusal in plain words", () => {
    expect(decisionErrorText("ALREADY_DECIDED")).toBe("Already decided.");
    expect(decisionErrorText("EXPIRED")).toBe("This proposal expired; it will come back if the situation persists.");
    expect(decisionErrorText("ACTIONS_UNAVAILABLE")).toBe("Approvals arrive in the next release");
    expect(decisionErrorText("REASON_TOO_LONG")).toBe("Keep the reason under 200 characters.");
    for (const r of ["NOT_A_REVIEW", "NOT_APPROVABLE", "SNOOZE_DAYS_OUT_OF_RANGE", "SOMETHING_NEW", null]) {
      looksFinished(decisionErrorText(r));
    }
  });
});

const proposal = (over: Partial<ProposalDto> = {}): Pick<ProposalDto, "monthlyMinor" | "currency" | "realisable" | "provenance"> => ({
  monthlyMinor: 1440,
  currency: "EUR",
  realisable: "NOW",
  provenance: "ADMIN_DECLARED",
  ...over,
});

describe("figureText", () => {
  it("states the currency, the month and when the saving can be had", () => {
    expect(figureText(proposal())).toBe("14.40 EUR a month");
    expect(figureText(proposal({ realisable: "AT_RENEWAL" }))).toBe("14.40 EUR a month at renewal");
    expect(figureText(proposal({ realisable: "UNKNOWN_PLAN" }))).toBe("14.40 EUR a month, if you're on the Flexible plan");
    expect(figureText(proposal({ provenance: "LIST_PRICE_ESTIMATE" }))).toBe("14.40 EUR a month (estimate)");
  });

  it("shows no figure where there is none, never a zero", () => {
    expect(figureText(proposal({ monthlyMinor: null }))).toBeNull();
    expect(figureText(proposal({ currency: null }))).toBeNull();
    expect(figureText(proposal({ realisable: "NONE" }))).toBeNull();
  });
});

describe("nextRunText", () => {
  it("says the first briefing goes soon, or when the next one goes", () => {
    expect(nextRunText({ firstSendSoon: true, nextRunAt: "2026-11-02T07:00:00Z" })).toBe("First briefing within 15 minutes");
    expect(nextRunText({ firstSendSoon: false, nextRunAt: "2026-11-02T07:00:00Z" })).toMatch(/^Next: \w+day \d\d:\d\d$/);
    expect(nextRunText({ firstSendSoon: false, nextRunAt: null })).toBeNull();
  });
});
