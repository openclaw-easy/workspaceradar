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
  featureGrantUrl,
  grantNoticeOf,
  SECURITY_READ_GRANT_URL,
  SECURITY_READ_GRANT_URL_FROM_SETTINGS,
  holdText,
  pollProposal,
  proposalResult,
  isScheduled,
  keepsCard,
  waitsForDate,
  settled,
  STILL_RUNNING,
  undoPrompt,
} from "./actions";
import type { HoldReason } from "../api/types";

describe("approve results", () => {
  it("says automatic licensing is what stopped a release, and what to do about it", () => {
    const text = "Google refused because automatic licensing looks to be on: while it is on, no app can remove one person's licence. Nothing changed. Turn it off in the Admin console under Billing, Licence settings; if that page says you have no access, add the free Cloud Identity edition first, which opens it. Then, if it still applies, I'll propose it again after the next scan.";
    expect(approveResultText({ state: "FAILED", holdReason: null, outcome: "FAILED", reason: "AUTO_LICENSING_ON" }, "RELEASE_LICENCE")).toBe(`Failed. ${text}`);
    expect(actionOutcomeText({ outcome: "FAILED", reason: "AUTO_LICENSING_ON" }).detail).toBe(text);
  });

  it("says what happened in plain words, per kind", () => {
    expect(approveResultText({ state: "EXECUTED", holdReason: null, outcome: "DONE", reason: null }, "RELEASE_LICENCE")).toBe("Done. The licence is released; Google confirmed it.");
    expect(approveResultText({ state: "EXECUTED", holdReason: null, outcome: "DONE", reason: null }, "SUSPEND_USER")).toBe("Done. The account is suspended; Google confirmed it.");
    expect(approveResultText({ state: "FAILED", holdReason: null, outcome: "FAILED", reason: "HTTP_403" }, "RELEASE_LICENCE")).toBe("Google refused (403). Nothing changed. Check the app's permissions in your Admin console; if it still applies, I'll propose it again after the next scan.");
    expect(approveResultText({ state: "SKIPPED_CHANGED", holdReason: null, outcome: "SKIPPED_CHANGED", reason: "LICENCE_NOT_ASSIGNED" }, "RELEASE_LICENCE")).toBe("Skipped: the licence was no longer assigned when I looked. Nothing changed.");
    expect(approveResultText({ state: "APPROVED", holdReason: "UNKNOWN_OUTCOME", outcome: "UNKNOWN_OUTCOME", reason: "HTTP_503" }, "RELEASE_LICENCE")).toBe("Google didn't confirm. I'm not retrying; the next scan will tell whether it happened.");
    expect(approveResultText({ state: "APPROVED", holdReason: "SCOPE_REQUIRED", outcome: null, reason: null }, "SUSPEND_USER")).toBe(holdText("SCOPE_REQUIRED"));
    expect(approveResultText({ state: "APPROVED", holdReason: null, outcome: null, reason: null }, "RELEASE_LICENCE")).toBe("Approved. Still working on it; it will show under Activity when done.");
  });

  it("never reads a failure or an unexpected state as success", () => {
    expect(approveResultText({ state: "FAILED", holdReason: null, outcome: "FAILED", reason: "UNREACHABLE" }, "SUSPEND_USER")).toBe("Failed. Google could not be reached. Nothing changed.");
    for (const reason of ["CREDENTIAL_REJECTED", "PRECHECK_CREDENTIAL_REJECTED"]) {
      expect(approveResultText({ state: "FAILED", holdReason: null, outcome: "FAILED", reason }, "RELEASE_LICENCE")).toBe(
        "Failed. Google no longer accepts the app's connection. Reconnect Google Workspace; if it still applies, I'll propose it again after the next scan.",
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
      "Done. Google didn't confirm it at the time; the next scan showed the change landed.",
    );
    // Seat gone: nothing says the change landed, so no "Done" and no green.
    const seatGone = { state: "EXECUTED", holdReason: null, outcome: "DONE", reason: "SETTLED_BY_SCAN_SEAT_GONE" } as const;
    expect(approveResultText(seatGone, "SUSPEND_USER")).toBe(
      "The account is no longer in your domain, so there is nothing left to change; whether this change landed cannot be told.",
    );
    expect(approveSeverity(seatGone)).toBe("info");
    expect(approveResultText({ state: "EXECUTED", holdReason: null, outcome: "UNKNOWN_OUTCOME", reason: "NO_ANSWER" }, "RELEASE_LICENCE")).toBe(holdText("UNKNOWN_OUTCOME"));
    expect(approveResultText({ state: "DECLINED", holdReason: null, outcome: null, reason: null }, "RELEASE_LICENCE")).toBe("Declined.");
  });

  it("explains every hold", () => {
    expect(holdText("SCOPE_REQUIRED")).toBe("Waiting for Google's permission to suspend users.");
    expect(holdText("RATE_LIMITED")).toBe("Waiting: I make at most 50 changes a day in one domain, so this one waits its turn.");
    expect(holdText("SCAN_STALE")).toBe("Waiting for a fresh scan: the last one is more than 8 days old. Run a scan and I'll carry on.");
    expect(holdText("UNKNOWN_OUTCOME")).toBe("Google didn't confirm. I'm not retrying; the next scan will tell whether it happened.");
  });

  it("labels an action's outcome with a tone and a detail", () => {
    expect(actionOutcomeText({ outcome: "DONE", reason: null })).toEqual({ label: "Done", tone: "success", detail: null });
    expect(actionOutcomeText({ outcome: "DONE", reason: "SETTLED_BY_SCAN" })).toEqual({
      label: "Done",
      tone: "success",
      detail: "Google didn't confirm it at the time; the next scan showed the change landed.",
    });
    expect(actionOutcomeText({ outcome: "DONE", reason: "SETTLED_BY_SCAN_SEAT_GONE" })).toEqual({
      label: "Account gone",
      tone: "default",
      detail: "The account is no longer in your domain, so there is nothing left to change; whether this change landed cannot be told.",
    });
    expect(actionOutcomeText({ outcome: "FAILED", reason: "UNREACHABLE" })).toEqual({ label: "Failed", tone: "error", detail: "Google could not be reached. Nothing changed." });
    expect(actionOutcomeText({ outcome: "SKIPPED_CHANGED", reason: "ALREADY_SUSPENDED" })).toEqual({ label: "Skipped", tone: "default", detail: "The account was already suspended when I looked." });
    expect(actionOutcomeText({ outcome: "UNKNOWN_OUTCOME", reason: "NO_ANSWER" })).toEqual({ label: "Unconfirmed", tone: "warning", detail: "Google didn't confirm it. The next scan will tell whether it happened." });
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
    expect(detail("FAILED", "PRECHECK_HTTP_500")).toBe("I could not check the current state first, so I did nothing.");
    expect(detail("FAILED", "PRECHECK_NOT_SENT")).toBe("I could not check the current state first, so I did nothing.");
    expect(detail("FAILED", "CREDENTIAL_REJECTED")).toBe("Google no longer accepts the app's connection. Reconnect Google Workspace; if it still applies, I'll propose it again after the next scan.");
    expect(detail("FAILED", "PRECHECK_CREDENTIAL_REJECTED")).toBe("Google no longer accepts the app's connection. Reconnect Google Workspace; if it still applies, I'll propose it again after the next scan.");
    expect(detail("FAILED", null)).toBe("Something went wrong. Nothing changed.");
    expect(detail("SKIPPED_CHANGED", "LICENCE_NOT_ASSIGNED")).toBe("The licence was no longer assigned when I looked.");
    expect(detail("SKIPPED_CHANGED", "LICENCE_ALREADY_ASSIGNED")).toBe("The licence was already assigned when I looked.");
    expect(detail("SKIPPED_CHANGED", "NOT_SUSPENDED")).toBe("The account was not suspended when I looked.");
    expect(detail("SKIPPED_CHANGED", "USER_GONE")).toBe("The account no longer exists.");
    expect(detail("SKIPPED_CHANGED", "SEAT_GONE")).toBe("The account no longer exists.");
    // The two in-lock skips that are not about the seat changing say what they are (ActionExecutor.claim).
    expect(detail("SKIPPED_CHANGED", "FINDING_RESOLVED")).toBe("The situation had already changed.");
    expect(detail("SKIPPED_CHANGED", "PRODUCT_UNKNOWN")).toBe("I could not tell which Google product the licence belongs to.");
    expect(approveResultText({ state: "SKIPPED_CHANGED", holdReason: null, outcome: "SKIPPED_CHANGED", reason: "PRODUCT_UNKNOWN" }, "RELEASE_LICENCE")).toBe(
      "Skipped: I could not tell which Google product the licence belongs to. Nothing changed.",
    );
    // The eligibility a newer scan or the fresh read took away, and an address that moved.
    expect(detail("SKIPPED_CHANGED", "SEAT_IS_ADMIN")).toBe("The account now holds an admin role.");
    expect(detail("SKIPPED_CHANGED", "USER_IS_ADMIN")).toBe("The account holds an admin role.");
    expect(detail("SKIPPED_CHANGED", "SEAT_IS_CONNECTED_ADMIN")).toBe("This is the account connected to the app.");
    expect(detail("SKIPPED_CHANGED", "SEAT_ACTIVE")).toBe("The account has been active since.");
    expect(detail("SKIPPED_CHANGED", "SEAT_NOT_JUDGED")).toBe("The latest scan could not judge this account.");
    expect(detail("SKIPPED_CHANGED", "USER_ADDRESS_CHANGED")).toBe("The account's address has changed, so it may not be the same person.");
    expect(detail("SKIPPED_CHANGED", null)).toBe("The situation had already changed by the time it ran.");
    expect(detail("SKIPPED_CHANGED", "constructor")).toBe("The situation had already changed by the time it ran.");
    // A 5xx or a run that died is an unknown outcome: Google may have answered, it did not confirm.
    expect(detail("UNKNOWN_OUTCOME", "CLAIM_TIMED_OUT")).toBe("Google didn't confirm it. The next scan will tell whether it happened.");
    expect(detail("UNKNOWN_OUTCOME", "HTTP_503")).toBe("Google didn't confirm it. The next scan will tell whether it happened.");
    expect(detail("FAILED", "UNKNOWN_OUTCOME_UNSETTLED")).toBe(
      "Google didn't confirm it at the time, and the next scan showed it had not happened. If it still applies, I'll propose it again after the next scan.",
    );
    expect(approveResultText({ state: "FAILED", holdReason: null, outcome: "FAILED", reason: "UNKNOWN_OUTCOME_UNSETTLED" }, "SUSPEND_USER")).toBe(
      "Failed. Google didn't confirm it at the time, and the next scan showed it had not happened. If it still applies, I'll propose it again after the next scan.",
    );
  });

  it("titles an action and settles a proposal", () => {
    const done = { outcome: "DONE", reason: null } as const;
    expect(actionTitle({ kind: "RELEASE_LICENCE", skuName: "Business Standard", ...done })).toBe("Released the Business Standard licence");
    expect(actionTitle({ kind: "RELEASE_LICENCE", skuName: null, ...done })).toBe("Released the licence");
    expect(actionTitle({ kind: "SUSPEND_USER", skuName: null, ...done })).toBe("Suspended the account");
    expect(actionTitle({ kind: "REASSIGN_LICENCE", skuName: "Business Standard", ...done })).toBe("Re-assigned the Business Standard licence (undo)");
    expect(actionTitle({ kind: "REASSIGN_LICENCE", skuName: null, ...done })).toBe("Re-assigned the licence (undo)");
    expect(actionTitle({ kind: "UNSUSPEND_USER", skuName: null, ...done })).toBe("Unsuspended the account (undo)");
    expect(actionTitle({ kind: "REVIEW", skuName: null, ...done })).toBe("Review");
    expect(actionTitle({ kind: "RELEASE_LICENCE", skuName: "Business Standard", outcome: "DONE", reason: "SETTLED_BY_SCAN" })).toBe("Released the Business Standard licence");
  });

  it("never titles an action that did not land in the past tense (Rule 8)", () => {
    for (const [outcome, reason] of [["FAILED", "HTTP_403"], ["SKIPPED_CHANGED", "LICENCE_NOT_ASSIGNED"], ["UNKNOWN_OUTCOME", "HTTP_503"], ["RUNNING", null], ["DONE", "SETTLED_BY_SCAN_SEAT_GONE"]] as const) {
      expect(actionTitle({ kind: "RELEASE_LICENCE", skuName: "Business Standard", outcome, reason })).toBe("Release of the Business Standard licence");
      expect(actionTitle({ kind: "RELEASE_LICENCE", skuName: null, outcome, reason })).toBe("Release of the licence");
      expect(actionTitle({ kind: "SUSPEND_USER", skuName: null, outcome, reason })).toBe("Suspension of the account");
      expect(actionTitle({ kind: "REASSIGN_LICENCE", skuName: null, outcome, reason })).toBe("Re-assignment of the licence (undo)");
      expect(actionTitle({ kind: "UNSUSPEND_USER", skuName: null, outcome, reason })).toBe("Unsuspension of the account (undo)");
    }
  });

  it("settles a proposal", () => {
    expect(settled(proposalDto({ state: "APPROVED" }))).toBe(false);
    expect(settled(proposalDto({ state: "APPROVED", holdReason: "RATE_LIMITED" }))).toBe(true);
    expect(settled(proposalDto({ state: "EXECUTED" }))).toBe(true);
  });

  it("spells out the effect before the admin confirms", () => {
    const release = proposalDto({ realisable: "AT_RENEWAL" });
    expect(approveEffectText(release, "ANNUAL_COMMITMENT", "2027-03-01")).toEqual([
      "The Business Standard licence is removed from alex@example.com. The account stays, but Google warns that removing a licence can lose the person's data.",
      'On your annual plan the seat stays paid until renewal on 1 March 2027; it is free for the next hire now. It lowers the bill by up to 14.40 EUR a month at renewal, and only if you choose "Auto-renew my contract with fewer licenses" under Billing.',
      "You can undo this for 14 days from Activity: the licence is re-assigned.",
    ]);
    expect(approveEffectText(proposalDto(), "FLEXIBLE", null)[1]).toBe("On the Flexible plan the charge stops from the next billing cycle: 14.40 EUR a month.");
    expect(approveEffectText(proposalDto({ kind: "SUSPEND_USER", skuId: null, skuName: null, monthlyMinor: null, currency: null, realisable: "NONE" }), "FLEXIBLE", null)).toEqual([
      "Sign-in to alex@example.com is blocked. Nothing is deleted and the licence stays until you release it.",
      "You can undo this from Activity while nothing else has changed the account.",
    ]);
  });

  it("states the effect honestly when the plan, the date or the figure is missing", () => {
    expect(approveEffectText(proposalDto(), "ANNUAL_COMMITMENT", null)[1]).toBe(
      'On your annual plan the seat stays paid until renewal; it is free for the next hire now. It lowers the bill by up to 14.40 EUR a month at renewal, and only if you choose "Auto-renew my contract with fewer licenses" under Billing.',
    );
    expect(approveEffectText(proposalDto({ monthlyMinor: null, currency: null, realisable: "NONE" }), "FLEXIBLE", null)[1]).toBe(
      "On the Flexible plan the charge stops from the next billing cycle.",
    );
    expect(approveEffectText(proposalDto({ provenance: "LIST_PRICE_ESTIMATE" }), "FLEXIBLE", null)[1]).toBe(
      "On the Flexible plan the charge stops from the next billing cycle: 14.40 EUR a month (estimate).",
    );
    expect(approveEffectText(proposalDto(), "UNKNOWN", null)[1]).toBe(
      "I don't know which plan you're on, so I can't say when the charge stops: from the next billing cycle on the Flexible plan, at renewal on an annual plan if you renew for fewer licences. The licence is free for the next hire now. List value: 14.40 EUR a month.",
    );
    expect(approveEffectText(proposalDto({ primaryEmail: null, skuName: null }), "FLEXIBLE", null)[0]).toBe(
      "The licence is removed from this account. The account stays, but Google warns that removing a licence can lose the person's data.",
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

  it("stops at once, asking nothing more, when its signal aborts", async () => {
    const running = () => Promise.resolve(new Response(JSON.stringify(proposalDto({ state: "APPROVED" })), { status: 200 }));
    const already = new AbortController();
    already.abort();
    const never = vi.fn().mockImplementation(running);
    expect(await pollProposal("p1", { intervalMs: 1, timeoutMs: 1000, fetch: never, signal: already.signal })).toBeNull();
    expect(never).not.toHaveBeenCalled();

    // Aborted while waiting between asks: the wait ends early and nothing more is fetched.
    const controller = new AbortController();
    const fetchFn = vi.fn().mockImplementation(running);
    const poll = pollProposal("p1", { intervalMs: 60_000, timeoutMs: 120_000, fetch: fetchFn, signal: controller.signal });
    controller.abort();
    expect(await poll).toBeNull();
    expect(fetchFn).not.toHaveBeenCalled();

    // Aborted after an ask: the signal is passed to fetch, and no further ask follows.
    const later = new AbortController();
    const once = vi.fn().mockImplementation((_url: string, init?: RequestInit) => {
      expect(init?.signal).toBe(later.signal);
      later.abort();
      return running();
    });
    expect(await pollProposal("p1", { intervalMs: 1, timeoutMs: 1000, fetch: once, signal: later.signal })).toBeNull();
    expect(once).toHaveBeenCalledTimes(1);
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
    expect(grantNoticeOf("1", null)).toEqual({ severity: "success", text: "Permission granted." });
    expect(grantNoticeOf(null, "wrong_account")?.text).toBe("That was a different Google account. Grant the permission from the account that connected this domain.");
    expect(grantNoticeOf(null, "cancelled")?.text).toBe("Google's permission screen was closed. Nothing changed.");
    // Final review N-1: Google's own error (such as invalid_scope) is not the admin closing the screen.
    expect(grantNoticeOf(null, "not_offered")?.text).toBe("Google did not offer this permission. Nothing changed.");
    expect(grantNoticeOf(null, "not_offered", "GROUPS_READ")?.text).toBe("Google did not offer this permission. Nothing changed.");
    // Ruling 1105: the transfer's approval is stored, so its notices never say "nothing changed".
    for (const code of ["cancelled", "not_offered", "partial"]) expect(grantNoticeOf(null, code, "DATA_TRANSFER")?.text).toMatch(/nothing was sent/);
    expect(grantNoticeOf(null, "failed", "DATA_TRANSFER")?.text).toBe("The permission could not be stored. Try again in a minute.");
    expect(grantNoticeOf(null, "failed")?.text).toBe("The permission could not be stored. Try again in a minute.");
    expect(grantNoticeOf(null, "partial")?.text).toBe("Google stored the permission without the one to suspend users. Grant it again and leave every box ticked.");
    expect(grantNoticeOf(null, "something_new")).toEqual({ severity: "error", text: "The permission could not be stored. Try again in a minute." });
    expect(grantNoticeOf("0", null)).toBeNull();
    expect(grantNoticeOf(null, null)).toBeNull();
  });

  it("builds each grant address here: the read feature named, the write one in the shape emails already carry", () => {
    expect(SECURITY_READ_GRANT_URL).toBe("/oauth2/grant?feature=SECURITY_READ&return=%2Fsecurity%23settings-audit");
    expect(SECURITY_READ_GRANT_URL_FROM_SETTINGS).toBe("/oauth2/grant?feature=SECURITY_READ&return=%2Fsettings%3Fgrant%3DSECURITY_READ");
    expect(featureGrantUrl("DIRECTORY_WRITE", "/settings")).toBe("/oauth2/grant?return=%2Fsettings");
  });

  it("says a partial read grant in the read permission's words, and every other outcome as before", () => {
    expect(grantNoticeOf(null, "partial", "SECURITY_READ")?.text).toBe(
      "Google stored the permission without part of what Radar asked for. The settings section says what Radar may not see; allow it again and leave every box ticked.",
    );
    expect(grantNoticeOf("1", null, "SECURITY_READ")).toEqual({ severity: "success", text: "Permission granted." });
    expect(grantNoticeOf(null, "cancelled", "SECURITY_READ")?.text).toBe("Google's permission screen was closed. Nothing changed.");
  });
});

describe("a scheduled approval (scheduled actions spec §3.1, §5.2)", () => {
  const schedule = { scheduledFor: "2026-12-15", zone: "Europe/Berlin", dueAt: "2026-12-15T05:00:00Z", runBy: "2026-12-18T05:00:00Z", scheduledAt: "2026-11-21T10:00:00Z" };
  const waiting = proposalDto({ state: "APPROVED", schedule });

  it("has nothing to wait for before its date: nothing runs until then", () => {
    expect(settled(waiting)).toBe(true);
    // The same row without a date is still running.
    expect(settled(proposalDto({ state: "APPROVED" }))).toBe(false);
  });

  it("carries its date in its result only while it is an approval", () => {
    expect(proposalResult(waiting).schedule).toEqual(schedule);
    expect(isScheduled(proposalResult(waiting))).toBe(true);
    // An older answer that still sends the schedule on a row that ran does not make it "scheduled".
    const ran = proposalResult(proposalDto({ state: "EXECUTED", schedule, latestAction: { id: "a1", outcome: "DONE", reason: null, startedAt: "x", finishedAt: "y" } }));
    expect(ran.schedule).toBeUndefined();
    expect(isScheduled(ran)).toBe(false);
    expect(isScheduled(undefined)).toBe(false);
  });

  it("is said as waiting for its date, never as still working on it", () => {
    expect(approveResultText(proposalResult(waiting), "RELEASE_LICENCE")).toBe(
      "Scheduled. I'll release this on Tuesday 15 December 2026 at 06:00 (Europe/Berlin). Nothing changes until then.",
    );
    expect(approveSeverity(proposalResult(waiting))).toBe("info");
  });

  it("words its holds with its own dates, and any other hold as usual", () => {
    const held = (h: HoldReason) => approveResultText(proposalResult(proposalDto({ state: "APPROVED", schedule, holdReason: h })), "RELEASE_LICENCE");
    expect(held("SCHEDULE_MISSED")).toMatch(/^This was due on 15 December 2026 and could not run by 18 December 2026, 06:00 \(Europe\/Berlin\)\./);
    expect(held("NOT_PAID")).toMatch(/renewed before 18 December 2026\.$/);
    expect(held("PLAN_CHANGED")).toBe("Your plan or renewal date changed after you scheduled this. Nothing will change until you confirm the date again.");
    expect(held("SCAN_STALE")).toBe(holdText("SCAN_STALE"));
  });

  it("words the new holds on an approval with no date (ruling 610: NOT_PAID holds immediate ones too)", () => {
    expect(holdText("NOT_PAID")).toBe("Approved actions are part of the paid plan, and this domain's plan has ended. It runs if the plan is renewed before the approval expires.");
    expect(holdText("PLAN_CHANGED")).toMatch(/^Your plan or renewal date changed/);
    expect(holdText("SCHEDULE_MISSED")).toMatch(/^This missed its date\./);
  });

  it("does not keep its card: it is listed under Scheduled instead", () => {
    expect(keepsCard("APPROVE", proposalResult(waiting))).toBe(false);
    expect(keepsCard("APPROVE", proposalResult(proposalDto({ state: "APPROVED", schedule, holdReason: "PLAN_CHANGED" })))).toBe(false);
    expect(keepsCard("APPROVE", STILL_RUNNING)).toBe(true);
  });

describe("waitsForDate (review item 1)", () => {
  const schedule = { scheduledFor: "2026-12-15", zone: "Europe/Berlin", dueAt: "2026-12-15T05:00:00Z", runBy: "2026-12-18T05:00:00Z", scheduledAt: "2026-11-21T10:00:00Z" };
  const act = (outcome: "RUNNING" | "UNKNOWN_OUTCOME" | "FAILED") => ({ id: "a1", outcome, reason: null, startedAt: "x", finishedAt: null });

  it("is true only while nothing has started on the day", () => {
    expect(waitsForDate(proposalDto({ state: "APPROVED", schedule }))).toBe(true);
    expect(waitsForDate(proposalDto({ state: "APPROVED", schedule, holdReason: "PLAN_CHANGED" }))).toBe(true);
    expect(waitsForDate(proposalDto({ state: "APPROVED" }))).toBe(false);
    expect(waitsForDate(proposalDto({ state: "APPROVED", schedule, holdReason: "UNKNOWN_OUTCOME" }))).toBe(false);
    expect(waitsForDate(proposalDto({ state: "APPROVED", schedule, latestAction: act("RUNNING") }))).toBe(false);
    expect(waitsForDate(proposalDto({ state: "APPROVED", schedule, latestAction: act("UNKNOWN_OUTCOME") }))).toBe(false);
  });

  it("a scheduled row whose call has started is still running, not waiting for its date", () => {
    const started = proposalDto({ state: "APPROVED", schedule, latestAction: act("RUNNING") });
    expect(settled(started)).toBe(false);
    expect(isScheduled(proposalResult(started))).toBe(false);
    expect(approveResultText(proposalResult(started), "RELEASE_LICENCE")).toBe("Approved. Still working on it; it will show under Activity when done.");
    expect(isScheduled(proposalResult(proposalDto({ state: "APPROVED", schedule, holdReason: "UNKNOWN_OUTCOME" })))).toBe(false);
  });
});
});
