import { describe, expect, it, vi } from "vitest";
import { proposalDto } from "../test/agent";
import {
  actionOutcomeText,
  actionTitle,
  approveAllSummary,
  approveEffectText,
  approveResultLink,
  approveResultText,
  approveSeverity,
  grantNoticeOf,
  holdText,
  pollProposal,
  proposalResult,
  settled,
  STILL_RUNNING,
  undoPrompt,
} from "./actions";

describe("approve results", () => {
  it("says what happened in plain words, per kind", () => {
    expect(approveResultText({ state: "EXECUTED", holdReason: null, outcome: "DONE", reason: null }, "RELEASE_LICENCE")).toBe("Done. The licence is released; Google confirmed it.");
    expect(approveResultText({ state: "EXECUTED", holdReason: null, outcome: "DONE", reason: null }, "SUSPEND_USER")).toBe("Done. The account is suspended; Google confirmed it.");
    expect(approveResultText({ state: "FAILED", holdReason: null, outcome: "FAILED", reason: "HTTP_403" }, "RELEASE_LICENCE")).toBe("Google refused (403). Nothing changed. Check the app's permissions in your Admin console, then approve again.");
    expect(approveResultText({ state: "SKIPPED_CHANGED", holdReason: null, outcome: "SKIPPED_CHANGED", reason: "LICENCE_NOT_ASSIGNED" }, "RELEASE_LICENCE")).toBe("Skipped: the licence was no longer assigned when I looked. Nothing changed.");
    expect(approveResultText({ state: "APPROVED", holdReason: "UNKNOWN_OUTCOME", outcome: "UNKNOWN_OUTCOME", reason: "HTTP_503" }, "RELEASE_LICENCE")).toBe("Google didn't confirm. I'm not retrying; the next scan will tell whether it happened.");
    expect(approveResultText({ state: "APPROVED", holdReason: "SCOPE_REQUIRED", outcome: null, reason: null }, "SUSPEND_USER")).toBe(holdText("SCOPE_REQUIRED"));
    expect(approveResultText({ state: "APPROVED", holdReason: null, outcome: null, reason: null }, "RELEASE_LICENCE")).toBe("Approved. Still working on it; it will show under Activity when done.");
  });

  it("never reads a failure or an unexpected state as success", () => {
    expect(approveResultText({ state: "FAILED", holdReason: null, outcome: "FAILED", reason: "UNREACHABLE" }, "SUSPEND_USER")).toBe("Failed. Google could not be reached. Nothing changed.");
    for (const reason of ["CREDENTIAL_REJECTED", "PRECHECK_CREDENTIAL_REJECTED"]) {
      expect(approveResultText({ state: "FAILED", holdReason: null, outcome: "FAILED", reason }, "RELEASE_LICENCE")).toBe(
        "Failed. Google no longer accepts the app's connection. Reconnect Google Workspace, then approve again.",
      );
    }
    expect(approveResultText({ state: "FAILED", holdReason: null, outcome: null, reason: null }, "SUSPEND_USER")).toBe("Failed. Something went wrong. Nothing changed.");
    expect(approveResultText({ state: "SKIPPED_CHANGED", holdReason: null, outcome: "SKIPPED_CHANGED", reason: "ALREADY_SUSPENDED" }, "SUSPEND_USER")).toBe("Skipped: the account was already suspended when I looked. Nothing changed.");
    expect(approveResultText({ state: "SKIPPED_CHANGED", holdReason: null, outcome: "SKIPPED_CHANGED", reason: null }, "SUSPEND_USER")).toBe("Skipped: the seat changed first. Nothing changed.");
    expect(approveResultText({ state: "EXECUTED", holdReason: null, outcome: "DONE", reason: null }, "REASSIGN_LICENCE")).toBe("Done. The licence is assigned again; Google confirmed it.");
    expect(approveResultText({ state: "EXECUTED", holdReason: null, outcome: "DONE", reason: null }, "UNSUSPEND_USER")).toBe("Done. The account is unsuspended; Google confirmed it.");
    expect(approveResultText({ state: "EXECUTED", holdReason: null, outcome: "DONE", reason: null }, "REVIEW")).toBe("Done.");
    // Settled by a scan, not confirmed by Google: never "Google confirmed it".
    expect(approveResultText({ state: "EXECUTED", holdReason: null, outcome: "DONE", reason: "SETTLED_BY_SCAN" }, "RELEASE_LICENCE")).toBe(
      "Done. Google didn't answer at the time; the next scan showed the change landed.",
    );
    expect(approveResultText({ state: "EXECUTED", holdReason: null, outcome: "DONE", reason: "SETTLED_BY_SCAN_SEAT_GONE" }, "SUSPEND_USER")).toBe(
      "Done. The account is no longer in your domain, so the licence is no longer paid for; whether this change landed cannot be told.",
    );
    expect(approveResultText({ state: "EXECUTED", holdReason: null, outcome: "UNKNOWN_OUTCOME", reason: "NO_ANSWER" }, "RELEASE_LICENCE")).toBe(holdText("UNKNOWN_OUTCOME"));
    expect(approveResultText({ state: "DECLINED", holdReason: null, outcome: null, reason: null }, "RELEASE_LICENCE")).toBe("Declined.");
  });

  it("explains every hold", () => {
    expect(holdText("SCOPE_REQUIRED")).toBe("Waiting for Google's permission to suspend users.");
    expect(holdText("RATE_LIMITED")).toBe("Waiting: I make at most 50 changes a day in one domain. This one goes next.");
    expect(holdText("SCAN_STALE")).toBe("Waiting for a fresh scan: the last one is more than 8 days old. Run a scan and I'll carry on.");
    expect(holdText("UNKNOWN_OUTCOME")).toBe("Google didn't confirm. I'm not retrying; the next scan will tell whether it happened.");
  });

  it("labels an action's outcome with a tone and a detail", () => {
    expect(actionOutcomeText({ outcome: "DONE", reason: null })).toEqual({ label: "Done", tone: "success", detail: null });
    expect(actionOutcomeText({ outcome: "DONE", reason: "SETTLED_BY_SCAN" })).toEqual({
      label: "Done",
      tone: "success",
      detail: "Google didn't answer at the time; the next scan showed the change landed.",
    });
    expect(actionOutcomeText({ outcome: "DONE", reason: "SETTLED_BY_SCAN_SEAT_GONE" })).toEqual({
      label: "Done",
      tone: "success",
      detail: "The account is no longer in your domain, so the licence is no longer paid for; whether this change landed cannot be told.",
    });
    expect(actionOutcomeText({ outcome: "FAILED", reason: "UNREACHABLE" })).toEqual({ label: "Failed", tone: "error", detail: "Google could not be reached. Nothing changed." });
    expect(actionOutcomeText({ outcome: "SKIPPED_CHANGED", reason: "ALREADY_SUSPENDED" })).toEqual({ label: "Skipped", tone: "default", detail: "The account was already suspended." });
    expect(actionOutcomeText({ outcome: "UNKNOWN_OUTCOME", reason: "NO_ANSWER" })).toEqual({ label: "Unconfirmed", tone: "warning", detail: "Google didn't answer. The next scan will tell whether it happened." });
    expect(actionOutcomeText({ outcome: "RUNNING", reason: null })).toEqual({ label: "Working", tone: "default", detail: null });
  });

  it("links the one thing the admin can do: grant the permission, or reconnect after a rejected connection", () => {
    const held = { state: "APPROVED", holdReason: "SCOPE_REQUIRED", outcome: null, reason: null } as const;
    expect(approveResultLink(held, "/oauth2/grant?return=%2Fhome")).toEqual({ href: "/oauth2/grant?return=%2Fhome", label: "Allow in Google" });
    expect(approveResultLink(held, null)).toBeNull();
    for (const reason of ["CREDENTIAL_REJECTED", "PRECHECK_CREDENTIAL_REJECTED"]) {
      expect(approveResultLink({ state: "FAILED", holdReason: null, outcome: "FAILED", reason }, null)).toEqual({
        href: "/oauth2/authorize",
        label: "Reconnect Google Workspace",
      });
    }
    expect(approveResultLink({ state: "FAILED", holdReason: null, outcome: "FAILED", reason: "UNREACHABLE" }, null)).toBeNull();
    expect(approveResultLink({ state: "APPROVED", holdReason: "RATE_LIMITED", outcome: null, reason: null }, "/oauth2/grant")).toBeNull();
    expect(approveResultLink({ state: "EXECUTED", holdReason: null, outcome: "DONE", reason: null }, "/oauth2/grant")).toBeNull();
  });

  it("gives every reason code its own sentence", () => {
    const detail = (outcome: "FAILED" | "SKIPPED_CHANGED" | "UNKNOWN_OUTCOME", reason: string | null) => actionOutcomeText({ outcome, reason }).detail;
    expect(detail("FAILED", "HTTP_403")).toBe("Google refused: permission denied. Nothing changed.");
    expect(detail("FAILED", "HTTP_404")).toBe("Google answered not found. Nothing changed.");
    expect(detail("FAILED", "HTTP_429")).toBe("Google refused (429). Nothing changed.");
    expect(detail("FAILED", "HTTP_503")).toBe("Google refused (503). Nothing changed.");
    expect(detail("FAILED", "PRECHECK_HTTP_500")).toBe("I could not check the current state first, so I did nothing.");
    expect(detail("FAILED", "PRECHECK_NOT_SENT")).toBe("I could not check the current state first, so I did nothing.");
    expect(detail("FAILED", "CREDENTIAL_REJECTED")).toBe("Google no longer accepts the app's connection. Reconnect Google Workspace, then approve again.");
    expect(detail("FAILED", "PRECHECK_CREDENTIAL_REJECTED")).toBe("Google no longer accepts the app's connection. Reconnect Google Workspace, then approve again.");
    expect(detail("FAILED", "PRODUCT_UNKNOWN")).toBe("I could not tell which Google product the licence belongs to.");
    expect(detail("FAILED", null)).toBe("Something went wrong. Nothing changed.");
    expect(detail("SKIPPED_CHANGED", "LICENCE_NOT_ASSIGNED")).toBe("The licence was no longer assigned.");
    expect(detail("SKIPPED_CHANGED", "LICENCE_ALREADY_ASSIGNED")).toBe("The licence was already assigned.");
    expect(detail("SKIPPED_CHANGED", "NOT_SUSPENDED")).toBe("The account was not suspended.");
    expect(detail("SKIPPED_CHANGED", "USER_GONE")).toBe("The account no longer exists.");
    expect(detail("SKIPPED_CHANGED", "SEAT_GONE")).toBe("The account no longer exists.");
    expect(detail("SKIPPED_CHANGED", "FINDING_RESOLVED")).toBe("The situation had already changed by the time it ran.");
    expect(detail("SKIPPED_CHANGED", null)).toBe("The situation had already changed by the time it ran.");
    expect(detail("UNKNOWN_OUTCOME", "CLAIM_TIMED_OUT")).toBe("Google didn't answer. The next scan will tell whether it happened.");
    expect(detail("UNKNOWN_OUTCOME", "HTTP_503")).toBe("Google didn't answer. The next scan will tell whether it happened.");
    expect(detail("FAILED", "UNKNOWN_OUTCOME_UNSETTLED")).toBe(
      "Google didn't answer at the time, and the next scan showed it had not happened. Approve again if you still want it.",
    );
    expect(approveResultText({ state: "FAILED", holdReason: null, outcome: "FAILED", reason: "UNKNOWN_OUTCOME_UNSETTLED" }, "SUSPEND_USER")).toBe(
      "Failed. Google didn't answer at the time, and the next scan showed it had not happened. Approve again if you still want it.",
    );
  });

  it("titles an action and settles a proposal", () => {
    expect(actionTitle({ kind: "RELEASE_LICENCE", skuName: "Business Standard" })).toBe("Released the Business Standard licence");
    expect(actionTitle({ kind: "RELEASE_LICENCE", skuName: null })).toBe("Released the licence");
    expect(actionTitle({ kind: "SUSPEND_USER", skuName: null })).toBe("Suspended the account");
    expect(actionTitle({ kind: "REASSIGN_LICENCE", skuName: "Business Standard" })).toBe("Re-assigned the Business Standard licence (undo)");
    expect(actionTitle({ kind: "REASSIGN_LICENCE", skuName: null })).toBe("Re-assigned the licence (undo)");
    expect(actionTitle({ kind: "UNSUSPEND_USER", skuName: null })).toBe("Unsuspended the account (undo)");
    expect(actionTitle({ kind: "REVIEW", skuName: null })).toBe("Review");
    expect(settled(proposalDto({ state: "APPROVED" }))).toBe(false);
    expect(settled(proposalDto({ state: "APPROVED", holdReason: "RATE_LIMITED" }))).toBe(true);
    expect(settled(proposalDto({ state: "EXECUTED" }))).toBe(true);
  });

  it("spells out the effect before the admin confirms", () => {
    const release = proposalDto({ realisable: "AT_RENEWAL" });
    expect(approveEffectText(release, "ANNUAL_COMMITMENT", "2027-03-01")).toEqual([
      "The Business Standard licence is removed from alex@example.com. The account and its data stay.",
      "On your annual plan the seat stays paid until renewal on 1 March 2027; it is free for the next hire now, and 14.40 EUR a month comes off the bill at renewal.",
      "You can undo this for 14 days from Activity: the licence is re-assigned.",
    ]);
    expect(approveEffectText(proposalDto(), "FLEXIBLE", null)[1]).toBe("On the Flexible plan the charge stops from the next billing cycle: 14.40 EUR a month.");
    expect(approveEffectText(proposalDto({ kind: "SUSPEND_USER", skuId: null, skuName: null, monthlyMinor: null, currency: null, realisable: "NONE" }), "FLEXIBLE", null)).toEqual([
      "Sign-in to alex@example.com is blocked. Nothing is deleted and the licence stays until you release it.",
      "You can undo this any time from Activity.",
    ]);
  });

  it("states the effect honestly when the plan, the date or the figure is missing", () => {
    expect(approveEffectText(proposalDto(), "ANNUAL_COMMITMENT", null)[1]).toBe(
      "On your annual plan the seat stays paid until renewal; it is free for the next hire now, and 14.40 EUR a month comes off the bill at renewal.",
    );
    expect(approveEffectText(proposalDto({ monthlyMinor: null, currency: null, realisable: "NONE" }), "FLEXIBLE", null)[1]).toBe(
      "On the Flexible plan the charge stops from the next billing cycle.",
    );
    expect(approveEffectText(proposalDto({ provenance: "LIST_PRICE_ESTIMATE" }), "FLEXIBLE", null)[1]).toBe(
      "On the Flexible plan the charge stops from the next billing cycle: 14.40 EUR a month (estimate).",
    );
    expect(approveEffectText(proposalDto(), "UNKNOWN", null)[1]).toBe(
      "I don't know which plan you're on, so I can't say when the charge stops: from the next billing cycle on the Flexible plan, at renewal on an annual plan. The licence is free for the next hire now. List value: 14.40 EUR a month.",
    );
    expect(approveEffectText(proposalDto({ primaryEmail: null, skuName: null }), "FLEXIBLE", null)[0]).toBe(
      "The licence is removed from this account. The account and its data stay.",
    );
  });

  it("describes an undo and a review in the same terms", () => {
    expect(approveEffectText(proposalDto({ kind: "REASSIGN_LICENCE" }), "FLEXIBLE", null)).toEqual([
      "The Business Standard licence is assigned to alex@example.com again.",
    ]);
    expect(approveEffectText(proposalDto({ kind: "UNSUSPEND_USER", skuName: null }), "FLEXIBLE", null)).toEqual([
      "Sign-in to alex@example.com is allowed again.",
    ]);
    expect(approveEffectText(proposalDto({ kind: "REVIEW" }), "FLEXIBLE", null)).toEqual([]);
  });

  it("polls a proposal until it settles or time runs out", async () => {
    const fetchFn = vi.fn()
      .mockResolvedValueOnce(new Response(JSON.stringify(proposalDto({ state: "APPROVED" })), { status: 200 }))
      .mockResolvedValueOnce(new Response(JSON.stringify(proposalDto({ state: "EXECUTED" })), { status: 200 }));
    const result = await pollProposal("p1", { intervalMs: 1, timeoutMs: 1000, fetch: fetchFn });
    expect(result?.state).toBe("EXECUTED");
    expect(fetchFn).toHaveBeenCalledWith("/api/v1/agent/proposals/p1");
    const slow = vi.fn().mockImplementation(() => Promise.resolve(new Response(JSON.stringify(proposalDto({ state: "APPROVED" })), { status: 200 })));
    expect(await pollProposal("p1", { intervalMs: 1, timeoutMs: 5, fetch: slow })).toBeNull();
    expect(slow).toHaveBeenCalled();
  });

  it("ends the poll at once on an error, a missing proposal or a network failure", async () => {
    const gone = vi.fn().mockResolvedValue(new Response(null, { status: 404 }));
    expect(await pollProposal("p1", { intervalMs: 1, timeoutMs: 1000, fetch: gone })).toBeNull();
    expect(gone).toHaveBeenCalledTimes(1);
    const bad = vi.fn().mockResolvedValue(new Response("<html>", { status: 200 }));
    expect(await pollProposal("p1", { intervalMs: 1, timeoutMs: 1000, fetch: bad })).toBeNull();
    const offline = vi.fn().mockRejectedValue(new TypeError("offline"));
    expect(await pollProposal("p1", { intervalMs: 1, timeoutMs: 1000, fetch: offline })).toBeNull();
  });
});

describe("the words around undo, approve-all and the permission screen", () => {
  it("asks what an undo does, per kind", () => {
    expect(undoPrompt({ kind: "RELEASE_LICENCE", skuName: "Business Standard", primaryEmail: "alex@example.com" })).toEqual({
      question: "Re-assign the Business Standard licence to alex@example.com?",
      confirm: "Re-assign licence",
    });
    expect(undoPrompt({ kind: "RELEASE_LICENCE", skuName: null, primaryEmail: null })).toEqual({
      question: "Re-assign the licence to this account?",
      confirm: "Re-assign licence",
    });
    expect(undoPrompt({ kind: "SUSPEND_USER", skuName: null, primaryEmail: "alex@example.com" })).toEqual({
      question: "Unsuspend alex@example.com?",
      confirm: "Unsuspend account",
    });
    expect(undoPrompt({ kind: "REVIEW", skuName: null, primaryEmail: null }).confirm).toBe("Undo");
  });

  it("flags only a confirmed change as success", () => {
    expect(approveSeverity({ state: "EXECUTED", holdReason: null, outcome: "DONE", reason: null })).toBe("success");
    expect(approveSeverity({ state: "FAILED", holdReason: null, outcome: "FAILED", reason: null })).toBe("error");
    expect(approveSeverity({ state: "FAILED", holdReason: null, outcome: null, reason: null })).toBe("error");
    expect(approveSeverity({ state: "APPROVED", holdReason: "RATE_LIMITED", outcome: null, reason: null })).toBe("warning");
    expect(approveSeverity({ state: "EXECUTED", holdReason: null, outcome: "UNKNOWN_OUTCOME", reason: null })).toBe("warning");
    expect(approveSeverity(STILL_RUNNING)).toBe("info");
  });

  it("reads a proposal's end from its state, hold and newest action", () => {
    const latestAction = { id: "a1", outcome: "DONE" as const, reason: null, startedAt: "x", finishedAt: "y" };
    expect(proposalResult(proposalDto({ state: "EXECUTED", latestAction }))).toEqual({ state: "EXECUTED", holdReason: null, outcome: "DONE", reason: null });
    expect(proposalResult(proposalDto({ state: "APPROVED", holdReason: "SCAN_STALE" }))).toEqual({ state: "APPROVED", holdReason: "SCAN_STALE", outcome: null, reason: null });
  });

  it("sums up an approve-all in counts, leaving out the zero ones that are not the headline", () => {
    expect(approveAllSummary({ released: 3, skipped: 1, failed: 0, unconfirmed: 0, waiting: 0, running: 0 })).toBe("3 released, 1 skipped, 0 failed");
    expect(approveAllSummary({ released: 1, skipped: 0, failed: 1, unconfirmed: 2, waiting: 1, running: 1 })).toBe(
      "1 released, 0 skipped, 1 failed, 2 unconfirmed, 1 waiting, 1 still running",
    );
  });

  it("says what each permission outcome means, and nothing for anything else", () => {
    expect(grantNoticeOf("1", null)).toEqual({ severity: "success", text: "Permission granted. Waiting approvals are running now." });
    expect(grantNoticeOf(null, "wrong_account")?.text).toBe("That was a different Google account. Grant the permission from the account that connected this domain.");
    expect(grantNoticeOf(null, "cancelled")?.text).toBe("Google's permission screen was closed. Nothing changed.");
    expect(grantNoticeOf(null, "failed")?.text).toBe("The permission could not be stored. Try again in a minute.");
    expect(grantNoticeOf(null, "partial")?.text).toBe("Google stored the permission without the one to suspend users. Grant it again and leave every box ticked.");
    expect(grantNoticeOf(null, "something_new")).toEqual({ severity: "error", text: "The permission could not be stored. Try again in a minute." });
    expect(grantNoticeOf("0", null)).toBeNull();
    expect(grantNoticeOf(null, null)).toBeNull();
  });
});
