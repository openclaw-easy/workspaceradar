import { describe, expect, it } from "vitest";
import type { TransferStatus } from "../api/types";
import { actionDto } from "../test/agent";
import { actionOutcomeText, featureGrantUrl } from "./actions";
import {
  TRANSFER_CREDENTIAL_REJECTED,
  TRANSFER_DIDNT_CONFIRM,
  TRANSFER_NOT_LISTED_DETAIL,
  transferStatusLabel,
  transferStatusText,
  transferStatusTone,
} from "./transferCopy";

const ALL: TransferStatus[] = ["WAITING", "REQUESTED", "IN_PROGRESS", "COMPLETED", "FAILED", "NOT_SENT", "REFUSED", "NOT_LISTED", "UNCONFIRMED", "UNRECOGNISED", "UNRESOLVED"];

function t(status: TransferStatus) {
  return {
    proposalId: "p", seatId: "s", recipientSeatId: "r", recipientEmail: "colleague@x.test", includeCalendar: true, status,
    googleStatus: null, driveStatus: null, calendarStatus: null, approvedBy: null, approvedAt: null, requestedAt: null,
    checkedAt: null, finishedAt: null, actionId: null, holdReason: null, withdrawable: false,
  };
}

describe("transfer copy", () => {
  it("says every status, green only for Google's completed, and never says done otherwise", () => {
    for (const s of ALL) {
      expect(transferStatusLabel(s)).toBeTruthy();
      expect(transferStatusText(t(s))).toContain("colleague@x.test");
      expect(transferStatusTone(s) === "success").toBe(s === "COMPLETED");
      if (s !== "COMPLETED") expect(transferStatusText(t(s))).not.toMatch(/complete\b/);
    }
    expect(transferStatusText(t("COMPLETED"))).toBe("Files and future calendar events to colleague@x.test: Google says the transfer is complete.");
  });

  it("an accepted transfer action is not 'Done' in Activity: it says where the transfer stands", () => {
    expect(actionOutcomeText(actionDto({ kind: "TRANSFER_DATA", outcome: "DONE", reason: null })).label).toBe("Requested");
    expect(actionOutcomeText({ ...actionDto({ kind: "TRANSFER_DATA", outcome: "DONE" }), transfer: t("IN_PROGRESS") }).label).toBe("In progress");
    expect(actionOutcomeText({ ...actionDto({ kind: "TRANSFER_DATA", outcome: "DONE" }), transfer: t("COMPLETED") }).tone).toBe("success");
    expect(actionOutcomeText(actionDto({ kind: "TRANSFER_DATA", outcome: "SKIPPED_CHANGED", reason: "SOURCE_NOT_SUSPENDED" })).detail).toBe(
      "The account was no longer suspended when I looked.",
    );
    expect(actionOutcomeText(actionDto({ kind: "RELEASE_LICENCE", outcome: "DONE", reason: null })).label).toBe("Done");
  });

  it("an unconfirmed, not listed or rejected transfer promises no scan and no new proposal (I-3)", () => {
    const unknown = actionOutcomeText(actionDto({ kind: "TRANSFER_DATA", outcome: "UNKNOWN_OUTCOME", reason: "NO_ANSWER" }));
    expect(unknown.detail).toBe(TRANSFER_DIDNT_CONFIRM);
    const notListed = actionOutcomeText(actionDto({ kind: "TRANSFER_DATA", outcome: "FAILED", reason: "UNKNOWN_OUTCOME_UNSETTLED" }));
    expect(notListed.detail).toBe(TRANSFER_NOT_LISTED_DETAIL);
    const rejected = actionOutcomeText(actionDto({ kind: "TRANSFER_DATA", outcome: "FAILED", reason: "PRECHECK_CREDENTIAL_REJECTED" }));
    expect(rejected.detail).toBe(TRANSFER_CREDENTIAL_REJECTED);
    const refused = actionOutcomeText(actionDto({ kind: "TRANSFER_DATA", outcome: "FAILED", reason: "HTTP_400" }));
    expect(refused.detail).toBe("Google refused the request (400). Nothing was transferred. You can transfer again from the leaver checklist.");
    for (const o of [unknown, notListed, rejected, refused]) expect(o.detail).not.toMatch(/scan|propose/);
  });

  it("the checklist says Google refused, or did not list it, never that nothing was asked (I-2)", () => {
    expect(transferStatusText({ ...t("REFUSED"), reason: "HTTP_400" })).toBe(
      "Files and future calendar events to colleague@x.test: Google refused the request (400). Nothing was transferred. The details are under Activity.",
    );
    expect(transferStatusText(t("NOT_LISTED"))).toContain("its list of transfers does not show it");
    expect(transferStatusText({ ...t("NOT_SENT"), reason: "SOURCE_NOT_SUSPENDED" })).toContain("no longer suspended");
    expect(transferStatusText({ ...t("UNRECOGNISED"), googleStatus: "completed", calendarStatus: "failed" })).toContain('Calendar "failed"');
    expect(transferStatusText(t("UNRECOGNISED"))).toContain("no longer lists");
    expect(transferStatusText({ ...t("WAITING"), expiresAt: "2026-11-23T10:00:00Z" })).toContain("it lapses and nothing is sent");
    // Rulings 1100, 1101 (R-1, R-2).
    expect(transferStatusText(t("UNRESOLVED"))).toBe(
      "Files and future calendar events to colleague@x.test: Google did not say within 14 days whether the transfer finished. Check Data transfers in the Admin console; you can transfer again.",
    );
    expect(transferStatusText({ ...t("NOT_SENT"), reason: "LAPSED" })).toContain("The approval lapsed before it could run.");
  });

  it("the transfer grant names its feature", () => {
    expect(featureGrantUrl("DATA_TRANSFER", "/people#leaver-s1")).toBe("/oauth2/grant?feature=DATA_TRANSFER&return=%2Fpeople%23leaver-s1");
  });
});
