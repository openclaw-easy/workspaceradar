import { describe, expect, it } from "vitest";
import type { TransferStatus } from "../api/types";
import { actionDto } from "../test/agent";
import { actionOutcomeText, featureGrantUrl } from "./actions";
import { transferStatusLabel, transferStatusText, transferStatusTone } from "./transferCopy";

const ALL: TransferStatus[] = ["WAITING", "REQUESTED", "IN_PROGRESS", "COMPLETED", "FAILED", "NOT_SENT", "UNCONFIRMED", "UNRECOGNISED"];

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

  it("the transfer grant names its feature", () => {
    expect(featureGrantUrl("DATA_TRANSFER", "/people#leaver-s1")).toBe("/oauth2/grant?feature=DATA_TRANSFER&return=%2Fpeople%23leaver-s1");
  });
});
