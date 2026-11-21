/**
 * RecentActions: what the agent did lately, on Home, with the way back. An undo is its own
 * approval: it asks first, posts, waits for Google and says how it ended.
 */
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter } from "react-router";
import type { ProposalDto } from "../api/types";
import { actionDto, proposalDto } from "../test/agent";
import { jsonResponse } from "../test/billing";
import { renderAt } from "../test/router";
import { screen, waitFor, within } from "../test/render";
import RecentActions from "./RecentActions";

const release = actionDto();
const suspend = actionDto({
  id: "a2",
  proposalId: "p2",
  kind: "SUSPEND_USER",
  primaryEmail: "sam@example.com",
  skuId: null,
  skuName: null,
  monthlyMinor: null,
  currency: null,
  undoable: true,
});

function renderRecent(actions = [release, suspend], onUndone = vi.fn(), pollMs = 1) {
  return { onUndone, ...renderAt("/home", <RecentActions actions={actions} onUndone={onUndone} pollMs={pollMs} />) };
}

const undoCalls = () => vi.mocked(fetch).mock.calls.filter(([u]) => String(u).endsWith("/undo"));

describe("RecentActions", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));
  afterEach(() => vi.unstubAllGlobals());

  it("lists each action: what it did, to whom, how it ended and when", () => {
    renderRecent([release, actionDto({ id: "a3", kind: "REASSIGN_LICENCE", monthlyMinor: null, currency: null, outcome: "FAILED", reason: "HTTP_403", undoable: false })]);
    expect(screen.getByRole("heading", { name: "Done recently" })).toBeVisible();
    const items = screen.getAllByRole("listitem");
    expect(items).toHaveLength(2);
    expect(within(items[0]).getByText("Released the Business Standard licence")).toBeVisible();
    expect(within(items[0]).getByText("alex@example.com")).toBeVisible();
    expect(within(items[0]).getByText("Done")).toBeVisible();
    expect(within(items[0]).getByText("30 Oct, 09:00 UTC")).toBeVisible();
    // An undo carries no figure: nothing is shown for it, never a zero.
    // It failed, so it is named, never told in the past tense (Rule 8).
    expect(within(items[1]).getByText("Re-assignment of the Business Standard licence (undo)")).toBeVisible();
    expect(within(items[1]).queryByText(/Re-assigned/)).toBeNull();
    expect(within(items[1]).getByText("Failed")).toBeVisible();
    expect(within(items[1]).getByText("Google refused: permission denied. Nothing changed.")).toBeVisible();
    expect(within(items[1]).queryByRole("button", { name: /Undo/ })).toBeNull();
    expect(items[1]).not.toHaveTextContent(/0\.00/);
  });

  it("never shows a release settled only because the account is gone as done", () => {
    renderRecent([actionDto({ outcome: "DONE", reason: "SETTLED_BY_SCAN_SEAT_GONE", undoable: false })]);
    const item = screen.getByRole("listitem");
    expect(within(item).getByText("Release of the Business Standard licence")).toBeVisible();
    const chip = within(item).getByText("Account gone");
    expect(chip.closest(".MuiChip-root")).not.toHaveClass("MuiChip-colorSuccess");
    expect(within(item).queryByText("Done")).toBeNull();
    expect(within(item).getByText(/whether this change landed cannot be told/)).toBeVisible();
  });

  it("links to every action", () => {
    renderRecent();
    expect(screen.getByRole("link", { name: "All actions" })).toHaveAttribute("href", "/activity?tab=actions");
  });

  it("asks before undoing a release, saying what comes back and that it is its own approval", async () => {
    renderRecent();
    await userEvent.click(screen.getByRole("button", { name: "Undo: Released the Business Standard licence, alex@example.com" }));
    const dialog = await screen.findByRole("dialog", { name: "Re-assign the Business Standard licence to alex@example.com?" });
    expect(within(dialog).getByText("This is its own approval and is logged like any other change.")).toBeVisible();
    await userEvent.click(within(dialog).getByRole("button", { name: "Cancel" }));
    expect(screen.queryByRole("dialog")).toBeNull();
    expect(undoCalls()).toHaveLength(0);
  });

  it("undoes a release: posts it, waits for Google, reports and tells the caller", async () => {
    const queued = proposalDto({ id: "u1", kind: "REASSIGN_LICENCE", state: "APPROVED", undoOfActionId: "a1" });
    const done = proposalDto({
      id: "u1",
      kind: "REASSIGN_LICENCE",
      state: "EXECUTED",
      latestAction: { id: "a9", outcome: "DONE", reason: null, startedAt: "2026-10-31T09:00:00Z", finishedAt: "2026-10-31T09:00:01Z" },
    });
    vi.mocked(fetch).mockImplementation(async (input) => {
      const url = String(input);
      if (url === "/api/v1/agent/actions/a1/undo") return jsonResponse(200, { proposal: queued, grantUrl: null });
      if (url === "/api/v1/agent/proposals/u1") return jsonResponse(200, done);
      return new Response(null, { status: 404 });
    });
    const { onUndone } = renderRecent();
    await userEvent.click(screen.getByRole("button", { name: /^Undo: Released/ }));
    await userEvent.click(await screen.findByRole("button", { name: "Re-assign licence" }));
    expect(await screen.findByText("Done. The licence is assigned again; Google confirmed it.")).toBeVisible();
    expect(undoCalls()[0][1]?.method).toBe("POST");
    expect(onUndone).toHaveBeenCalledTimes(1);
  });

  it("undoes a suspension in the same way", async () => {
    vi.mocked(fetch).mockImplementation(async () =>
      jsonResponse(200, {
        proposal: proposalDto({ id: "u2", kind: "UNSUSPEND_USER", state: "EXECUTED", latestAction: { id: "a8", outcome: "DONE", reason: null, startedAt: "x", finishedAt: "y" } }),
        grantUrl: null,
      }),
    );
    renderRecent();
    await userEvent.click(screen.getByRole("button", { name: /^Undo: Suspended/ }));
    const dialog = await screen.findByRole("dialog", { name: "Unsuspend sam@example.com?" });
    await userEvent.click(within(dialog).getByRole("button", { name: "Unsuspend account" }));
    expect(await screen.findByText("Done. The account is unsuspended; Google confirmed it.")).toBeVisible();
  });

  it("offers Google's permission screen when an unsuspend waits for it, as the proposal card does", async () => {
    vi.mocked(fetch).mockImplementation(async () =>
      jsonResponse(200, {
        proposal: proposalDto({ id: "u3", kind: "UNSUSPEND_USER", state: "APPROVED", holdReason: "SCOPE_REQUIRED" }),
        grantUrl: "/oauth2/grant?return=%2Fhome%3Fproposal%3Du3",
      }),
    );
    renderRecent();
    await userEvent.click(screen.getByRole("button", { name: /^Undo: Suspended/ }));
    const dialog = await screen.findByRole("dialog", { name: "Unsuspend sam@example.com?" });
    await userEvent.click(within(dialog).getByRole("button", { name: "Unsuspend account" }));
    expect(await screen.findByText("Waiting for Google's permission to suspend users.")).toBeVisible();
    expect(screen.getByRole("link", { name: "Allow in Google" })).toHaveAttribute("href", "/oauth2/grant?return=%2Fhome%3Fproposal%3Du3");
  });

  it("shows no link beside an outcome there is nothing to do about", async () => {
    vi.mocked(fetch).mockImplementation(async () =>
      jsonResponse(200, {
        proposal: proposalDto({ id: "u2", kind: "UNSUSPEND_USER", state: "EXECUTED", latestAction: { id: "a8", outcome: "DONE", reason: null, startedAt: "x", finishedAt: "y" } }),
        grantUrl: null,
      }),
    );
    renderRecent();
    await userEvent.click(screen.getByRole("button", { name: /^Undo: Suspended/ }));
    await userEvent.click(within(await screen.findByRole("dialog")).getByRole("button", { name: "Unsuspend account" }));
    expect(await screen.findByText("Done. The account is unsuspended; Google confirmed it.")).toBeVisible();
    expect(screen.queryByRole("link", { name: "Allow in Google" })).toBeNull();
  });

  it.each([
    [409, { reason: "NOT_UNDOABLE" }, "This can't be undone any more: the window has passed or the seat changed since."],
    [409, { reason: "ALREADY_PROPOSED" }, "An undo for this already exists. Look for it under Activity."],
    [409, { reason: "ACTIONS_UNAVAILABLE" }, "Approved actions are switched off right now. Nothing was changed."],
    [429, {}, "That didn't save. Try again in a minute."],
  ])("says why a refused undo (%i) did nothing", async (status, body, text) => {
    vi.mocked(fetch).mockResolvedValue(jsonResponse(status, body));
    const { onUndone } = renderRecent();
    await userEvent.click(screen.getByRole("button", { name: /^Undo: Released/ }));
    await userEvent.click(await screen.findByRole("button", { name: "Re-assign licence" }));
    expect(await screen.findByText(text)).toBeVisible();
    expect(screen.queryByRole("dialog")).toBeNull();
    await waitFor(() => expect(screen.getByRole("button", { name: /^Undo: Released/ })).toBeEnabled());
    // A refusal can mean the list is stale, so Home is asked for again.
    expect(onUndone).toHaveBeenCalledTimes(1);
  });

  it("says the action could not be found when the server no longer has it", async () => {
    vi.mocked(fetch).mockResolvedValue(new Response(null, { status: 404 }));
    renderRecent();
    await userEvent.click(screen.getByRole("button", { name: /^Undo: Released/ }));
    await userEvent.click(await screen.findByRole("button", { name: "Re-assign licence" }));
    expect(await screen.findByText("That action could not be found.")).toBeVisible();
  });

  it("says it is still working when Google has not answered in time, and does not call it done", async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    try {
      vi.mocked(fetch).mockImplementation(async (input) => {
        const url = String(input);
        if (url.endsWith("/undo")) return jsonResponse(200, { proposal: proposalDto({ id: "u1", kind: "REASSIGN_LICENCE", state: "APPROVED" }), grantUrl: null });
        return jsonResponse(200, proposalDto({ id: "u1", kind: "REASSIGN_LICENCE", state: "APPROVED" }));
      });
      renderRecent([release], vi.fn(), 1000);
      const user = userEvent.setup({ advanceTimers: vi.advanceTimersByTime });
      await user.click(screen.getByRole("button", { name: /^Undo: Released/ }));
      await user.click(await screen.findByRole("button", { name: "Re-assign licence" }));
      expect(await screen.findByRole("button", { name: /^Undo: Released/ })).toBeDisabled();
      expect(screen.getByText("Undoing…")).toBeVisible();
      await vi.advanceTimersByTimeAsync(91_000);
      expect(await screen.findByText("Approved. Still working on it; it will show under Activity when done.")).toBeVisible();
    } finally {
      vi.useRealTimers();
    }
  });

  describe("an undo in flight when the list is read again", () => {
    const undoProposal = (over: Partial<ProposalDto> = {}) => proposalDto({ id: "u", kind: "REASSIGN_LICENCE", state: "APPROVED", ...over });
    const finished = undoProposal({ state: "EXECUTED", latestAction: { id: "z", outcome: "DONE", reason: null, startedAt: "x", finishedAt: "y" } });

    function answering(poll: Promise<Response>) {
      vi.mocked(fetch).mockImplementation(async (input) => {
        if (String(input).endsWith("/undo")) return jsonResponse(200, { proposal: undoProposal(), grantUrl: null });
        return poll;
      });
    }

    it("keeps waiting and says how it ended, though the server no longer calls it undoable", async () => {
      let answer: (r: Response) => void = () => {};
      answering(new Promise<Response>((resolve) => (answer = resolve)));
      const onUndone = vi.fn();
      const { rerender } = renderAt("/home", <RecentActions actions={[release]} onUndone={onUndone} pollMs={1} />);
      await userEvent.click(screen.getByRole("button", { name: /^Undo: Released/ }));
      await userEvent.click(await screen.findByRole("button", { name: "Re-assign licence" }));
      expect(await screen.findByRole("button", { name: /^Undo: Released/ })).toHaveTextContent("Undoing…");

      rerender(<MemoryRouter><RecentActions actions={[actionDto({ undoable: false })]} onUndone={onUndone} pollMs={1} /></MemoryRouter>);
      expect(screen.getByRole("button", { name: /^Undo: Released/ })).toHaveTextContent("Undoing…");

      answer(jsonResponse(200, finished));
      expect(await screen.findByText("Done. The licence is assigned again; Google confirmed it.")).toBeVisible();
      expect(onUndone).toHaveBeenCalledOnce();
    });

    it("keeps the row too, when the undo's own row pushed it off the list", async () => {
      let answer: (r: Response) => void = () => {};
      answering(new Promise<Response>((resolve) => (answer = resolve)));
      const onUndone = vi.fn();
      const { rerender } = renderAt("/home", <RecentActions actions={[release]} onUndone={onUndone} pollMs={1} />);
      await userEvent.click(screen.getByRole("button", { name: /^Undo: Released/ }));
      await userEvent.click(await screen.findByRole("button", { name: "Re-assign licence" }));
      await screen.findByText("Undoing…");

      rerender(<MemoryRouter><RecentActions actions={[suspend]} onUndone={onUndone} pollMs={1} /></MemoryRouter>);
      expect(screen.getByText("Undoing…")).toBeVisible();
      answer(jsonResponse(200, finished));
      expect(await screen.findByText("Done. The licence is assigned again; Google confirmed it.")).toBeVisible();
    });

    it("hides the button once it has ended and the server says it can't be undone", async () => {
      vi.mocked(fetch).mockImplementation(async (input) => jsonResponse(200, String(input).endsWith("/undo") ? { proposal: finished, grantUrl: null } : finished));
      const onUndone = vi.fn();
      const { rerender } = renderAt("/home", <RecentActions actions={[release]} onUndone={onUndone} pollMs={1} />);
      await userEvent.click(screen.getByRole("button", { name: /^Undo: Released/ }));
      await userEvent.click(await screen.findByRole("button", { name: "Re-assign licence" }));
      await screen.findByText("Done. The licence is assigned again; Google confirmed it.");
      rerender(<MemoryRouter><RecentActions actions={[actionDto({ undoable: false })]} onUndone={onUndone} pollMs={1} /></MemoryRouter>);
      expect(screen.queryByRole("button", { name: /^Undo/ })).toBeNull();
    });
  });

  describe("an undo that didn't go through", () => {
    const press = async () => {
      await userEvent.click(screen.getByRole("button", { name: /^Undo: Released/ }));
      await userEvent.click(await screen.findByRole("button", { name: "Re-assign licence" }));
    };

    it.each([
      ["a 502", () => Promise.resolve(new Response(null, { status: 502 }))],
      ["no answer", () => Promise.reject(new TypeError("offline"))],
    ])("after %s it doesn't know, and says so rather than 'try again'", async (_name, answer) => {
      vi.mocked(fetch).mockImplementation(answer);
      const { onUndone } = renderRecent([release]);
      await press();
      const text = await screen.findByText("I couldn't confirm whether the undo went through. Check under Activity before you try again.");
      expect(text.closest('[role="status"]')).toHaveClass("MuiAlert-colorWarning");
      expect(onUndone).toHaveBeenCalled();
    });

    it("a session that ended says so", async () => {
      vi.mocked(fetch).mockResolvedValue(new Response(null, { status: 401 }));
      renderRecent([release]);
      await press();
      expect(await screen.findByText("Your session has ended, so nothing was saved. Reload the page to sign in again.")).toBeVisible();
    });

    it("another admin connected: the sentence and a link to sign in", async () => {
      vi.mocked(fetch).mockImplementation(async () => jsonResponse(409, { reason: "SIGN_IN_AGAIN" }));
      renderRecent([release]);
      await press();
      expect(await screen.findByText("Another admin has connected this domain since you signed in. Signing in again makes you the connected admin in their place.")).toBeVisible();
      expect(screen.getByRole("link", { name: "Sign in again" })).toHaveAttribute("href", "/oauth2/authorize");
    });
  });

  it("keeps focus out of <body> while an undo runs, and moves it to what came of it", async () => {
    let answer: (r: Response) => void = () => {};
    const poll = new Promise<Response>((resolve) => (answer = resolve));
    vi.mocked(fetch).mockImplementation(async (input) =>
      String(input).endsWith("/undo") ? jsonResponse(200, { proposal: proposalDto({ id: "u", kind: "REASSIGN_LICENCE", state: "APPROVED" }), grantUrl: null }) : poll,
    );
    renderRecent([release]);
    await userEvent.click(screen.getByRole("button", { name: /^Undo: Released/ }));
    await userEvent.click(await screen.findByRole("button", { name: "Re-assign licence" }));
    await screen.findByText("Undoing…");
    await waitFor(() => expect(document.activeElement).not.toBe(document.body));
    answer(jsonResponse(200, proposalDto({ id: "u", kind: "REASSIGN_LICENCE", state: "EXECUTED", latestAction: { id: "z", outcome: "DONE", reason: null, startedAt: "x", finishedAt: "y" } })));
    const text = await screen.findByText("Done. The licence is assigned again; Google confirmed it.");
    await waitFor(() => expect(text.closest('[role="status"]')).toHaveFocus());
  });

  // Scheduled actions spec §5.3: a scheduled run or preflight skip says so after its title; an immediate one does not.
  it("says a scheduled action was scheduled, after its title", () => {
    renderRecent([actionDto({ scheduledFor: "2026-12-15", scheduledZone: "Europe/Berlin", dueAt: "2026-12-15T05:00:00Z", scheduledAt: "2026-11-21T10:00:00Z" }), actionDto({ id: "a9", outcome: "SKIPPED_CHANGED", reason: "FINDING_RESOLVED", scheduledFor: "2026-12-15", scheduledZone: "Europe/Berlin", dueAt: "2026-12-15T05:00:00Z", scheduledAt: "2026-11-21T10:00:00Z" }), suspend]);
    const items = screen.getAllByRole("listitem");
    expect(items[0]).toHaveTextContent("Released the Business Standard licence, scheduled for 15 Dec 2026");
    expect(items[1]).toHaveTextContent("Release of the Business Standard licence, scheduled for 15 Dec 2026");
    expect(items[2]).not.toHaveTextContent(/scheduled for/);
  });

  // Ruling 657: one the admin ran now instead of on its date says so.
  it("says an action was run now when its schedule was overridden", () => {
    renderRecent([actionDto({ runNowAt: "2026-11-21T10:00:00Z" }), suspend]);
    const items = screen.getAllByRole("listitem");
    expect(items[0]).toHaveTextContent("Released the Business Standard licence, run now on 21 Nov 2026");
    expect(items[1]).not.toHaveTextContent(/run now/);
  });
});
