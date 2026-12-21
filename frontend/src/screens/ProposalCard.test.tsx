/**
 * ProposalCard: one thing the agent proposes, with every way the admin can answer it. Only an
 * approval, confirmed in a dialog that states its effect, reaches Google (Rule 8); the other
 * answers only tell the agent what the admin decided.
 */
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { billingDto, jsonResponse, WithBilling } from "../test/billing";
import { proposalDto } from "../test/agent";
import { fireEvent, render, screen, waitFor, within } from "../test/render";
import ProposalCard from "./ProposalCard";
import type { ActionSummaryDto, ApprovalDto, PlanType, ProposalDto } from "../api/types";

type CardProps = { actionsEnabled: boolean; locked: boolean; canSuspend: boolean; planType: PlanType; renewalDate: string | null };

function renderCard(over: Partial<ProposalDto> = {}, props: Partial<CardProps> = {}) {
  const onDecided = vi.fn();
  const onApproving = vi.fn();
  const openPlan = vi.fn();
  const utils = render(
    <WithBilling billing={props.locked ? billingDto() : null} openPlan={openPlan}>
      <ProposalCard
        proposal={proposalDto(over)}
        jobId="job-1"
        actionsEnabled={props.actionsEnabled ?? false}
        locked={props.locked ?? false}
        planType={props.planType ?? "FLEXIBLE"}
        renewalDate={props.renewalDate ?? null}
        canSuspend={props.canSuspend ?? false}
        pollMs={1}
        onDecided={onDecided}
        onApproving={onApproving}
      />
    </WithBilling>,
  );
  return { ...utils, onDecided, onApproving, openPlan };
}

/** A card's figure as it reads: the amount and what it depends on, joined. */
function figureOf(root: ParentNode = document): string | undefined {
  return root.querySelector("[data-figure]")?.textContent?.replace(/\s+/g, " ").trim();
}

function decisionCall() {
  const call = vi.mocked(fetch).mock.calls.find(([url]) => String(url).endsWith("/decision"));
  expect(call).toBeDefined();
  const [url, init] = call!;
  return { url: String(url), method: init?.method, body: JSON.parse(String(init?.body)) };
}

const action = (over: Partial<ActionSummaryDto> = {}): ActionSummaryDto => ({
  id: "a1",
  outcome: "DONE",
  reason: null,
  startedAt: "2026-10-30T09:00:01Z",
  finishedAt: "2026-10-30T09:00:02Z",
  ...over,
});

/** Answers the approval (`approval`, or a ready-made response) and then each poll with the next of `polls`. */
function answerApproval(approval: ApprovalDto | Response, polls: Array<ProposalDto | Response> = []) {
  const queue = [...polls];
  vi.mocked(fetch).mockImplementation((input) => {
    const url = String(input);
    if (url.endsWith("/decision")) return Promise.resolve(approval instanceof Response ? approval : jsonResponse(200, approval));
    const next = queue.length > 1 ? queue.shift()! : queue[0];
    return Promise.resolve(next instanceof Response ? next : jsonResponse(200, next));
  });
}

/** The Approve dialog reads the dates it may offer (scheduled actions spec §5.1); a mock that shares one answer across URLs routes it apart. */
const OPTIONS_URL = "/api/v1/agent/schedule-options";
function besideOptions(impl: (input: RequestInfo | URL, init?: RequestInit) => Promise<Response>) {
  return (input: RequestInfo | URL, init?: RequestInit) => (String(input) === OPTIONS_URL ? Promise.resolve(new Response(null, { status: 404 })) : impl(input, init));
}

async function approveAndConfirm(confirm = "Release licence") {
  await userEvent.click(screen.getByRole("button", { name: "Approve" }));
  await userEvent.click(within(await screen.findByRole("dialog")).getByRole("button", { name: confirm }));
}

describe("ProposalCard", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn().mockResolvedValue(new Response(null, { status: 204 }))));
  afterEach(() => vi.unstubAllGlobals());

  it("shows the seat, what is proposed, why, and the figure with its currency", () => {
    renderCard();
    const card = screen.getByRole("article", { name: "Release the Business Standard licence" });
    expect(within(card).getByText("alex@example.com")).toBeVisible();
    expect(within(card).getByText(/No activity for 94 days/)).toBeVisible();
    expect(figureOf(card)).toBe("14.40 EUR a month");
  });

  it("sets the amount large and what it depends on beneath it, reading together as the whole figure", () => {
    renderCard({ realisable: "UNKNOWN_PLAN", provenance: "LIST_PRICE_ESTIMATE" }, { planType: "UNKNOWN" });
    expect(screen.getByText("14.40 EUR")).toBeVisible();
    expect(screen.getByText("a month, if you're on the Flexible plan (estimate)")).toBeVisible();
    expect(figureOf()).toBe("14.40 EUR a month, if you're on the Flexible plan (estimate)");
  });

  it("says why in one sentence, and the rest on Details", async () => {
    renderCard();
    const why = screen.getByText("No activity for 94 days.");
    expect(why).toBeVisible();
    expect(screen.queryByText(/Releasing the licence stops the charge/)).toBeNull();
    const details = screen.getByRole("button", { name: "Details" });
    expect(details).toHaveAttribute("aria-expanded", "false");
    await userEvent.click(details);
    expect(screen.getByText("No activity for 94 days. Releasing the licence stops the charge.")).toBeVisible();
    expect(screen.getByRole("button", { name: "Less" })).toHaveAttribute("aria-expanded", "true");
  });

  it("offers no Details for a one-sentence reason", () => {
    renderCard({ explanation: "Releasing it saves 14.40 EUR a month." });
    expect(screen.getByText("Releasing it saves 14.40 EUR a month.")).toBeVisible();
    expect(screen.queryByRole("button", { name: "Details" })).toBeNull();
  });

  it("says when the saving can be had, and when it is an estimate", () => {
    const { unmount } = renderCard({ realisable: "AT_RENEWAL" }, { planType: "ANNUAL_COMMITMENT" });
    expect(figureOf()).toBe("14.40 EUR a month at renewal if you renew for fewer licences");
    unmount();
    renderCard({ realisable: "UNKNOWN_PLAN", provenance: "LIST_PRICE_ESTIMATE" }, { planType: "UNKNOWN" });
    expect(figureOf()).toBe("14.40 EUR a month, if you're on the Flexible plan (estimate)");
  });

  it("reads the figure from the plan declared now, not the one the row was made under", () => {
    const { unmount } = renderCard({ realisable: "NOW" }, { planType: "ANNUAL_COMMITMENT" });
    expect(figureOf()).toBe("14.40 EUR a month at renewal if you renew for fewer licences");
    unmount();
    renderCard({ realisable: "AT_RENEWAL" }, { planType: "FLEXIBLE" });
    expect(figureOf()).toBe("14.40 EUR a month");
    expect(screen.queryByText(/at renewal/)).toBeNull();
  });

  it("wraps its figure rather than cutting off the qualifier on a phone", () => {
    renderCard({ realisable: "UNKNOWN_PLAN", provenance: "LIST_PRICE_ESTIMATE" }, { planType: "UNKNOWN" });
    const qualifier = screen.getByText("a month, if you're on the Flexible plan (estimate)");
    expect(getComputedStyle(qualifier).whiteSpace).not.toBe("nowrap");
    expect(getComputedStyle(qualifier).display).toBe("block");
  });

  it("shows no figure when the proposal has none", () => {
    renderCard({ kind: "SUSPEND_USER", monthlyMinor: null, currency: null, provenance: null, realisable: "NONE" });
    expect(screen.queryByText(/a month/)).toBeNull();
  });

  // Ruling 197: an add-on is its own subscription, on a plan the app does not know; the Workspace plan's timing is never its own.
  describe("an add-on release", () => {
    const explanation =
      "No activity for 97 days. This seat holds an AppSheet Enterprise Standard licence. Releasing it saves 10.00 EUR a month: " +
      "from the next cycle if this add-on is billed flexibly, at its own renewal on an annual term, if you renew for fewer licences.";
    const addOn = (over: Partial<ProposalDto> = {}): Partial<ProposalDto> => ({
      addOn: true, skuId: "1010380002", skuName: "AppSheet Enterprise Standard", monthlyMinor: 1000, realisable: "UNKNOWN_PLAN", explanation, ...over,
    });
    const approved = (over: Partial<ProposalDto> = {}) => addOn({ state: "APPROVED", holdReason: "RATE_LIMITED", ...over });
    const plans: Array<[PlanType, string | null]> = [["FLEXIBLE", null], ["ANNUAL_COMMITMENT", "2027-02-17"], ["UNKNOWN", null]];

    it.each(plans)("on a %s tenant its figure is conditional, with no Workspace timing or renewal date", (planType, renewalDate) => {
      renderCard(addOn(), { planType, renewalDate });
      expect(figureOf()).toBe("10.00 EUR a month, if the add-on is billed flexibly");
      expect(screen.queryByText(/17 February 2027/)).toBeNull();
      expect(screen.queryByText(/if you're on the Flexible plan/)).toBeNull();
    });

    it.each(plans)("approved on a %s tenant, it keeps its explanation", (planType, renewalDate) => {
      renderCard(approved(), { planType, renewalDate });
      expect(screen.getByText(explanation)).toBeVisible();
      expect(figureOf()).toBe("10.00 EUR a month, if the add-on is billed flexibly");
    });

    it("a Workspace release beside it still reads the plan declared now, open and approved", () => {
      const flexible = "Releasing it saves 14.40 EUR a month from the next billing cycle.";
      let r = renderCard({ realisable: "NOW", explanation: flexible }, { planType: "FLEXIBLE" });
      expect(figureOf()).toBe("14.40 EUR a month");
      expect(screen.getByText(flexible)).toBeVisible();
      r.unmount();
      r = renderCard({ realisable: "AT_RENEWAL" }, { planType: "ANNUAL_COMMITMENT", renewalDate: "2027-02-17" });
      expect(figureOf()).toBe("14.40 EUR a month at renewal if you renew for fewer licences");
      r.unmount();
      r = renderCard({ state: "APPROVED", holdReason: "RATE_LIMITED", realisable: "NOW", explanation: flexible }, { planType: "FLEXIBLE" });
      expect(screen.getByText(flexible)).toBeVisible();
      r.unmount();
      renderCard({ state: "APPROVED", holdReason: "RATE_LIMITED", realisable: "NOW", explanation: flexible }, { planType: "ANNUAL_COMMITMENT" });
      expect(screen.queryByText(flexible)).toBeNull();
      expect(figureOf()).toBe("14.40 EUR a month at renewal if you renew for fewer licences");
    });
  });

  it("keeps Approve disabled, with the reason, while approved actions are switched off", async () => {
    renderCard({}, { actionsEnabled: false });
    const approve = screen.getByRole("button", { name: "Approve" });
    expect(approve).toBeDisabled();
    await userEvent.hover(approve.parentElement!);
    expect(await screen.findByRole("tooltip")).toHaveTextContent("Approved actions are switched off right now.");
  });

  it("offers Approve as part of the paid plan on a free domain", async () => {
    const { openPlan } = renderCard({}, { actionsEnabled: true, locked: true });
    await userEvent.click(screen.getByRole("button", { name: /^Approve, part of WorkspaceRadar Paid$/ }));
    expect(openPlan).toHaveBeenCalled();
    expect(fetch).not.toHaveBeenCalled();
  });

  it("asks for confirmation before approving, and sends nothing when the admin cancels", async () => {
    const { onDecided } = renderCard({}, { actionsEnabled: true });
    await userEvent.click(screen.getByRole("button", { name: "Approve" }));
    const dialog = await screen.findByRole("dialog", { name: "Release the Business Standard licence?" });
    await userEvent.click(within(dialog).getByRole("button", { name: "Cancel" }));
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    // Only the read of the dates the dialog may offer: nothing was sent.
    expect(vi.mocked(fetch).mock.calls.map(([u, init]) => [String(u), init?.method ?? "GET"])).toEqual([[OPTIONS_URL, "GET"]]);
    expect(onDecided).not.toHaveBeenCalled();
    expect(screen.getByRole("button", { name: "Approve" })).toBeEnabled();
  });

  it("approves after confirming, then shows Google's confirmation", async () => {
    answerApproval({ proposal: proposalDto({ state: "APPROVED" }), grantUrl: null }, [
      proposalDto({ state: "APPROVED" }),
      proposalDto({ state: "EXECUTED", latestAction: action() }),
    ]);
    const { onDecided } = renderCard({}, { actionsEnabled: true });
    await approveAndConfirm();
    expect(await screen.findByText("Done. The licence is released; Google confirmed it.")).toBeVisible();
    expect(onDecided).toHaveBeenCalledWith("p1", "APPROVE", { state: "EXECUTED", holdReason: null, outcome: "DONE", reason: null });
    expect(decisionCall().body).toEqual({ decision: "APPROVE" });
    expect(vi.mocked(fetch).mock.calls.some(([u]) => String(u) === "/api/v1/agent/proposals/p1")).toBe(true);
    expect(screen.queryByRole("button", { name: "Approve" })).toBeNull();
  });

  it("shows the progress while Google answers, with the buttons off", async () => {
    let release: (r: Response) => void = () => {};
    const pending = new Promise<Response>((resolve) => (release = resolve));
    vi.mocked(fetch).mockImplementation(
      besideOptions((input) =>
        String(input).endsWith("/decision")
          ? Promise.resolve(jsonResponse(200, { proposal: proposalDto({ state: "APPROVED" }), grantUrl: null }))
          : pending,
      ),
    );
    renderCard({}, { actionsEnabled: true });
    await approveAndConfirm();
    expect(await screen.findByRole("progressbar", { name: "Asking Google" })).toBeVisible();
    expect(screen.getByRole("button", { name: "Snooze 7 days" })).toBeDisabled();
    expect(screen.getByRole("button", { name: "Approve" })).toBeDisabled();
    release(jsonResponse(200, proposalDto({ state: "EXECUTED", latestAction: action() })));
    await screen.findByText(/Google confirmed it/);
    expect(screen.queryByRole("progressbar", { name: "Asking Google" })).toBeNull();
  });

  it("reports a refusal by Google as an error, not as success", async () => {
    answerApproval({ proposal: proposalDto({ state: "FAILED", latestAction: action({ outcome: "FAILED", reason: "HTTP_403" }) }), grantUrl: null });
    const { onDecided } = renderCard({}, { actionsEnabled: true });
    await approveAndConfirm();
    const alert = await screen.findByText("Google refused (403). Nothing changed. Check the app's permissions in your Admin console; if it still applies, I'll propose it again after the next scan.");
    expect(alert.closest('[role="alert"]')).toHaveClass("MuiAlert-colorError");
    expect(onDecided).toHaveBeenCalledWith("p1", "APPROVE", { state: "FAILED", holdReason: null, outcome: "FAILED", reason: "HTTP_403" });
  });

  it("sends the admin to reconnect when Google rejected the app's connection", async () => {
    answerApproval({ proposal: proposalDto({ state: "FAILED", latestAction: action({ outcome: "FAILED", reason: "PRECHECK_CREDENTIAL_REJECTED" }) }), grantUrl: null });
    renderCard({}, { actionsEnabled: true });
    await approveAndConfirm();
    const text = await screen.findByText("Failed. Google no longer accepts the app's connection. Reconnect Google Workspace; if it still applies, I'll propose it again after the next scan.");
    expect(text.closest('[role="alert"]')).toHaveClass("MuiAlert-colorError");
    expect(screen.getByRole("link", { name: "Reconnect Google Workspace" })).toHaveAttribute("href", "/oauth2/authorize");
  });

  it("says a change was skipped when the seat had already changed", async () => {
    answerApproval({
      proposal: proposalDto({ state: "SKIPPED_CHANGED", latestAction: action({ outcome: "SKIPPED_CHANGED", reason: "LICENCE_NOT_ASSIGNED" }) }),
      grantUrl: null,
    });
    renderCard({}, { actionsEnabled: true });
    await approveAndConfirm();
    const text = await screen.findByText("Skipped: the licence was no longer assigned when I looked. Nothing changed.");
    expect(text.closest('[role="alert"]')).toHaveClass("MuiAlert-colorInfo");
  });

  it("warns, and does not retry, when Google gave no confirmation", async () => {
    answerApproval({
      proposal: proposalDto({ state: "APPROVED", holdReason: "UNKNOWN_OUTCOME", latestAction: action({ outcome: "UNKNOWN_OUTCOME", reason: "NO_ANSWER" }) }),
      grantUrl: null,
    });
    renderCard({}, { actionsEnabled: true });
    await approveAndConfirm();
    const text = await screen.findByText("Google didn't confirm. I'm not retrying; the next scan will tell whether it happened.");
    expect(text.closest('[role="alert"]')).toHaveClass("MuiAlert-colorWarning");
    expect(screen.queryByRole("link", { name: "Allow in Google" })).toBeNull();
  });

  it("a suspension without the permission sends the admin to Google", async () => {
    const grantUrl = "/oauth2/grant?return=%2Fhome%3Fproposal%3Dp1";
    answerApproval({ proposal: proposalDto({ kind: "SUSPEND_USER", state: "APPROVED", holdReason: "SCOPE_REQUIRED" }), grantUrl });
    const { onDecided } = renderCard({ kind: "SUSPEND_USER", skuId: null, skuName: null, monthlyMinor: null, currency: null, realisable: "NONE" }, { actionsEnabled: true });
    await approveAndConfirm("Suspend account");
    expect(await screen.findByText("Waiting for Google's permission to suspend users.")).toBeVisible();
    expect(screen.getByRole("link", { name: "Allow in Google" })).toHaveAttribute("href", grantUrl);
    expect(onDecided).toHaveBeenCalledWith("p1", "APPROVE", { state: "APPROVED", holdReason: "SCOPE_REQUIRED", outcome: null, reason: null });
  });

  it("explains a hold that is not about permission, without a link", async () => {
    answerApproval({ proposal: proposalDto({ state: "APPROVED", holdReason: "RATE_LIMITED" }), grantUrl: null });
    renderCard({}, { actionsEnabled: true });
    await approveAndConfirm();
    expect(await screen.findByText("Waiting: I make at most 50 changes a day in one domain, so this one waits its turn.")).toBeVisible();
    expect(screen.queryByRole("link", { name: "Allow in Google" })).toBeNull();
  });

  it("says the approval is recorded when the outcome could not be read in time", async () => {
    answerApproval({ proposal: proposalDto({ state: "APPROVED" }), grantUrl: null }, [new Response(null, { status: 404 })]);
    const { onDecided } = renderCard({}, { actionsEnabled: true });
    await approveAndConfirm();
    expect(await screen.findByText("Approved. Still working on it; it will show under Activity when done.")).toBeVisible();
    expect(onDecided).toHaveBeenCalledWith("p1", "APPROVE", { state: "APPROVED", holdReason: null, outcome: null, reason: null });
  });

  it("a free domain is told it is a paid feature", async () => {
    answerApproval(jsonResponse(402, { reason: "PAID_FEATURE" }));
    const { onDecided } = renderCard({}, { actionsEnabled: true });
    await approveAndConfirm();
    expect(await screen.findByText("Part of WorkspaceRadar Paid.")).toBeVisible();
    expect(onDecided).not.toHaveBeenCalled();
    expect(screen.queryByRole("dialog")).toBeNull();
  });

  it("explains an approval that can't be undone any more, and one decided elsewhere", async () => {
    answerApproval(jsonResponse(409, { reason: "NOT_UNDOABLE" }));
    const { unmount } = renderCard({}, { actionsEnabled: true });
    await approveAndConfirm();
    expect(await screen.findByText("This can't be undone any more: the window has passed or the seat changed since.")).toBeVisible();
    unmount();
    answerApproval(jsonResponse(409, { reason: "ALREADY_DECIDED" }));
    renderCard({}, { actionsEnabled: true });
    await approveAndConfirm();
    expect(await screen.findByText("Already decided.")).toBeVisible();
    expect(screen.getByRole("button", { name: "Snooze 7 days" })).toBeDisabled();
  });

  it("says when an approval's proposal is gone", async () => {
    answerApproval(new Response(null, { status: 404 }));
    renderCard({}, { actionsEnabled: true });
    await approveAndConfirm();
    expect(await screen.findByText("This proposal is no longer open.")).toBeVisible();
  });

  describe("an approval whose answer is unclear", () => {
    const ran = proposalDto({ state: "EXECUTED", latestAction: action() });

    it.each([
      ["a 502", () => Promise.resolve(new Response(null, { status: 502 }))],
      ["no answer at all", () => Promise.reject(new TypeError("offline"))],
      ["a 200 with no body", () => Promise.resolve(new Response(null, { status: 204 }))],
    ])("after %s it reads the proposal: it landed, so it goes on to the outcome", async (_name, answer) => {
      vi.mocked(fetch).mockImplementation((input) => (String(input).endsWith("/decision") ? answer() : Promise.resolve(jsonResponse(200, ran))));
      const { onDecided, onApproving } = renderCard({}, { actionsEnabled: true });
      await approveAndConfirm();
      expect(await screen.findByText("Done. The licence is released; Google confirmed it.")).toBeVisible();
      expect(screen.queryByText(/nothing was approved/i)).toBeNull();
      expect(onDecided).toHaveBeenCalledWith("p1", "APPROVE", expect.objectContaining({ state: "EXECUTED", outcome: "DONE" }));
      expect(onApproving).not.toHaveBeenCalledWith("p1", false);
    });

    it("says it is checking while it does", async () => {
      let answerRead: (r: Response) => void = () => {};
      const read = new Promise<Response>((resolve) => (answerRead = resolve));
      vi.mocked(fetch).mockImplementation(besideOptions((input) => (String(input).endsWith("/decision") ? Promise.resolve(new Response(null, { status: 502 })) : read)));
      renderCard({}, { actionsEnabled: true });
      await approveAndConfirm();
      expect(await screen.findByText("I couldn't confirm that. Checking whether it went through.")).toBeVisible();
      expect(screen.getByRole("progressbar", { name: "Asking Google" })).toBeVisible();
      answerRead(jsonResponse(200, ran));
      expect(await screen.findByText("Done. The licence is released; Google confirmed it.")).toBeVisible();
    });

    it("it did not land: says so and the card is open again", async () => {
      vi.mocked(fetch).mockImplementation((input) =>
        Promise.resolve(String(input).endsWith("/decision") ? new Response(null, { status: 503 }) : jsonResponse(200, proposalDto())),
      );
      const { onApproving, onDecided } = renderCard({}, { actionsEnabled: true });
      await approveAndConfirm();
      expect(await screen.findByText("That didn't go through, so nothing was approved. Try again.")).toBeVisible();
      expect(screen.getByRole("button", { name: "Approve" })).toBeEnabled();
      expect(onApproving).toHaveBeenLastCalledWith("p1", false);
      expect(onDecided).not.toHaveBeenCalled();
    });

    it("the proposal can't be read either: says it doesn't know, never that nothing was approved", async () => {
      vi.mocked(fetch).mockImplementation(() => Promise.resolve(new Response(null, { status: 502 })));
      const { onApproving } = renderCard({}, { actionsEnabled: true });
      await approveAndConfirm();
      const text = await screen.findByText("I couldn't confirm whether that was approved. Check under Activity before you approve it again.");
      expect(text.closest('[role="alert"]')).toHaveClass("MuiAlert-colorWarning");
      expect(screen.queryByText(/nothing was approved/i)).toBeNull();
      // The caller keeps the card: it may be approved, so a list read again could drop it.
      expect(onApproving).not.toHaveBeenCalledWith("p1", false);
    });
  });

  it("a session that has ended says so, not 'try again in a minute'", async () => {
    answerApproval(new Response(null, { status: 401 }));
    const { unmount } = renderCard({}, { actionsEnabled: true });
    await approveAndConfirm();
    expect(await screen.findByText("Your session has ended, so nothing was approved. Reload the page to sign in again.")).toBeVisible();
    unmount();
    vi.mocked(fetch).mockResolvedValue(new Response(null, { status: 401 }));
    renderCard();
    await userEvent.click(screen.getByRole("button", { name: "Snooze 7 days" }));
    expect(await screen.findByText("Your session has ended, so nothing was saved. Reload the page to sign in again.")).toBeVisible();
  });

  it("another admin connected: the sentence and a link to sign in, on an approval or any other answer", async () => {
    answerApproval(jsonResponse(409, { reason: "SIGN_IN_AGAIN" }));
    const { unmount } = renderCard({}, { actionsEnabled: true });
    await approveAndConfirm();
    expect(await screen.findByText("Another admin has connected this domain since you signed in. Signing in again makes you the connected admin in their place.")).toBeVisible();
    expect(screen.getByRole("link", { name: "Sign in again" })).toHaveAttribute("href", "/oauth2/authorize");
    unmount();
    vi.mocked(fetch).mockImplementation(async () => jsonResponse(409, { reason: "SIGN_IN_AGAIN" }));
    renderCard();
    await userEvent.click(screen.getByRole("button", { name: "Snooze 7 days" }));
    expect(await screen.findByRole("link", { name: "Sign in again" })).toBeVisible();
  });

  it("a 402 on approving offers the upgrade and reads the plan again", async () => {
    answerApproval(jsonResponse(402, { reason: "PAID_FEATURE" }));
    const refresh = vi.fn(async () => null);
    const openPlan = vi.fn();
    render(
      <WithBilling billing={null} refresh={refresh} openPlan={openPlan}>
        <ProposalCard proposal={proposalDto()} actionsEnabled locked={false} planType="FLEXIBLE" renewalDate={null} canSuspend={false} pollMs={1} onDecided={vi.fn()} />
      </WithBilling>,
    );
    await approveAndConfirm();
    expect(await screen.findByText("Part of WorkspaceRadar Paid.")).toBeVisible();
    expect(refresh).toHaveBeenCalledOnce();
    await userEvent.click(screen.getByRole("button", { name: "Upgrade" }));
    expect(openPlan).toHaveBeenCalledOnce();
  });

  describe("focus", () => {
    it("moves to the card once the approval is confirmed: the dialog and its opener are gone", async () => {
      answerApproval({ proposal: proposalDto({ state: "APPROVED", holdReason: "RATE_LIMITED" }), grantUrl: null });
      renderCard({}, { actionsEnabled: true });
      await approveAndConfirm();
      await screen.findByText(/I make at most 50 changes a day/);
      await waitFor(() => expect(screen.getByRole("article")).toHaveFocus());
    });

    it("moves to the card when a decline is cancelled", async () => {
      renderCard();
      await userEvent.click(screen.getByRole("button", { name: "Not this one" }));
      await userEvent.click(screen.getByRole("button", { name: "Cancel" }));
      expect(screen.getByRole("article")).toHaveFocus();
    });

    it("the confirm dialog is described by what it says will happen", async () => {
      renderCard({}, { actionsEnabled: true });
      await userEvent.click(screen.getByRole("button", { name: "Approve" }));
      expect(await screen.findByRole("dialog")).toHaveAccessibleDescription(/The Business Standard licence is removed from alex@example.com/);
    });
  });

  describe("an approved proposal opened again", () => {
    const pending = (over: Partial<ProposalDto> = {}) => ({ state: "APPROVED" as const, holdReason: "RATE_LIMITED" as const, ...over });

    it("says where it stands, offers no answers, and asks nothing of the server", () => {
      renderCard(pending(), { actionsEnabled: true });
      expect(screen.getByText(/I make at most 50 changes a day/)).toBeVisible();
      expect(screen.queryByRole("button", { name: "Approve" })).toBeNull();
      expect(screen.queryByRole("button", { name: "Not this one" })).toBeNull();
      expect(screen.getByRole("button", { name: "Withdraw approval, alex@example.com" })).toBeVisible();
      expect(fetch).not.toHaveBeenCalled();
    });

    it("offers no Withdraw when the server says it can't be stopped", () => {
      renderCard(pending({ withdrawable: false }));
      expect(screen.queryByRole("button", { name: /Withdraw approval/ })).toBeNull();
    });

    it("withdraws, and hands up the withdrawal", async () => {
      vi.mocked(fetch).mockResolvedValue(new Response(null, { status: 204 }));
      const { onDecided } = renderCard(pending());
      await userEvent.click(screen.getByRole("button", { name: /Withdraw approval/ }));
      await waitFor(() => expect(onDecided).toHaveBeenCalledWith("p1", "DECLINE", { state: "DECLINED", holdReason: null, outcome: null, reason: null }));
      expect(decisionCall().body).toEqual({ decision: "DECLINE", reason: "Approval withdrawn" });
    });

    it("a refused withdrawal says it is too late and goes on to the outcome", async () => {
      vi.mocked(fetch).mockImplementation(async (input) =>
        String(input).endsWith("/decision")
          ? jsonResponse(409, { reason: "ALREADY_DECIDED" })
          : jsonResponse(200, proposalDto({ state: "APPROVED", holdReason: "UNKNOWN_OUTCOME", withdrawable: false })),
      );
      const { onDecided } = renderCard(pending());
      await userEvent.click(screen.getByRole("button", { name: /Withdraw approval/ }));
      expect(await screen.findByText("It's too late to withdraw this: the change has already started.")).toBeVisible();
      expect(await screen.findByText("Google didn't confirm. I'm not retrying; the next scan will tell whether it happened.")).toBeVisible();
      expect(screen.queryByRole("button", { name: /Withdraw approval/ })).toBeNull();
      expect(onDecided).toHaveBeenCalledWith("p1", "APPROVE", expect.objectContaining({ holdReason: "UNKNOWN_OUTCOME" }));
    });

    it("a withdrawal whose answer is unclear never says withdrawn unless a read shows it", async () => {
      vi.mocked(fetch).mockImplementation(async (input) =>
        String(input).endsWith("/decision") ? new Response(null, { status: 502 }) : jsonResponse(200, proposalDto(pending({ withdrawable: true }))),
      );
      const { onDecided, unmount } = renderCard(pending());
      await userEvent.click(screen.getByRole("button", { name: /Withdraw approval/ }));
      expect(await screen.findByText("I couldn't confirm the withdrawal, and it is still approved. Try again.")).toBeVisible();
      expect(onDecided).not.toHaveBeenCalled();
      expect(screen.getByRole("button", { name: /Withdraw approval/ })).toBeEnabled();
      unmount();

      vi.mocked(fetch).mockImplementation(async (input) =>
        String(input).endsWith("/decision") ? new Response(null, { status: 502 }) : jsonResponse(200, proposalDto({ state: "DECLINED" })),
      );
      const second = renderCard(pending());
      await userEvent.click(screen.getByRole("button", { name: /Withdraw approval/ }));
      await waitFor(() => expect(second.onDecided).toHaveBeenCalledWith("p1", "DECLINE", expect.objectContaining({ state: "DECLINED" })));
      second.unmount();

      vi.mocked(fetch).mockImplementation(async () => new Response(null, { status: 502 }));
      renderCard(pending());
      await userEvent.click(screen.getByRole("button", { name: /Withdraw approval/ }));
      expect(await screen.findByText("I couldn't confirm the withdrawal. Check under Activity whether it is still waiting.")).toBeVisible();
    });

    it.each([
      ["EXPIRED" as const, "It expired before it ran, so nothing will change."],
      ["PROPOSED" as const, "This is no longer approved: it is open again. Reload the page to answer it."],
    ])("a refused withdrawal of a row now %s doesn't say the change started", async (state, text) => {
      vi.mocked(fetch).mockImplementation(async (input) =>
        String(input).endsWith("/decision") ? jsonResponse(409, { reason: "ALREADY_DECIDED" }) : jsonResponse(200, proposalDto({ state, withdrawable: false })),
      );
      renderCard(pending());
      await userEvent.click(screen.getByRole("button", { name: /Withdraw approval/ }));
      expect(await screen.findByText(text)).toBeVisible();
      expect(screen.queryByText(/too late/)).toBeNull();
      // Nothing is left to withdraw, and what the card said about its hold is over.
      expect(screen.queryByRole("button", { name: /Withdraw approval/ })).toBeNull();
      expect(screen.queryByText(/I make at most 50 changes a day/)).toBeNull();
    });

    // CLAUDE.md §6 risk 1: the row keeps the sentence it was approved on; the chip above it reads the plan declared now.
    describe("when the plan has changed since it was approved", () => {
      const frozen = "Releasing it saves 14.40 EUR a month from the next billing cycle.";
      const held = (realisable: ProposalDto["realisable"]) => pending({ realisable, monthlyMinor: 1440, currency: "EUR", explanation: frozen });

      it("drops the frozen sentence that contradicts the chip", () => {
        renderCard(held("NOW"), { planType: "ANNUAL_COMMITMENT", renewalDate: "2027-03-01" });
        expect(screen.getByText(/a month at renewal/)).toBeVisible();
        expect(screen.queryByText(frozen)).toBeNull();
      });

      it("keeps it while the plan is the one it was written for", () => {
        renderCard(held("NOW"), { planType: "FLEXIBLE" });
        expect(screen.getByText(frozen)).toBeVisible();
      });

      it("keeps it where the figure was never about a plan", () => {
        renderCard(held("NONE"), { planType: "ANNUAL_COMMITMENT" });
        expect(screen.getByText(frozen)).toBeVisible();
      });

      it("an open proposal is rewritten by the server, so its words stand", () => {
        renderCard({ realisable: "NOW", explanation: frozen }, { planType: "ANNUAL_COMMITMENT" });
        expect(screen.getByText(frozen)).toBeVisible();
      });
    });

    it("a replaced admin's withdrawal links to signing in", async () => {
      vi.mocked(fetch).mockImplementation(async () => jsonResponse(409, { reason: "SIGN_IN_AGAIN" }));
      renderCard(pending());
      await userEvent.click(screen.getByRole("button", { name: /Withdraw approval/ }));
      expect(await screen.findByRole("link", { name: "Sign in again" })).toHaveAttribute("href", "/oauth2/authorize");
    });
  });

  it("promises only what is true in the decline dialog", async () => {
    renderCard();
    await userEvent.click(screen.getByRole("button", { name: "Not this one" }));
    expect(screen.getByText("I'll keep it with the decision.")).toBeInTheDocument();
    expect(screen.queryByText(/propose better/i)).not.toBeInTheDocument();
  });

  it("declines with the admin's reason", async () => {
    const { onDecided } = renderCard();
    await userEvent.click(screen.getByRole("button", { name: "Not this one" }));
    await userEvent.type(screen.getByRole("textbox", { name: /why not/i }), "On parental leave");
    await userEvent.click(screen.getByRole("button", { name: "Decline" }));
    await waitFor(() => expect(onDecided).toHaveBeenCalledWith("p1", "DECLINE"));
    const call = decisionCall();
    expect(call.url).toBe("/api/v1/agent/proposals/p1/decision");
    expect(call.method).toBe("POST");
    expect(call.body).toEqual({ decision: "DECLINE", reason: "On parental leave", never: false });
  });

  it("can decline for good", async () => {
    renderCard();
    await userEvent.click(screen.getByRole("button", { name: "Not this one" }));
    await userEvent.click(screen.getByRole("checkbox", { name: "Stop proposing anything for alex@example.com" }));
    await userEvent.click(screen.getByRole("button", { name: "Decline" }));
    await waitFor(() => expect(decisionCall().body).toEqual({ decision: "DECLINE", never: true }));
  });

  it("says a review's never means not raising it again", async () => {
    renderCard({ kind: "REVIEW", subjectType: "DOMAIN", seatId: null, primaryEmail: null, monthlyMinor: null, currency: null, realisable: "NONE" });
    await userEvent.click(screen.getByRole("button", { name: "Not this one" }));
    expect(screen.getByRole("checkbox", { name: "Don't raise this again" })).toBeInTheDocument();
  });

  it("names the seat in general terms when its address is unknown", async () => {
    renderCard({ primaryEmail: null });
    await userEvent.click(screen.getByRole("button", { name: "Not this one" }));
    expect(screen.getByRole("checkbox", { name: "Stop proposing anything for this seat" })).toBeInTheDocument();
  });

  it("tells the caller an approval is under way, and that it never started when the server refused it", async () => {
    answerApproval({ proposal: proposalDto({ state: "EXECUTED", latestAction: action() }), grantUrl: null });
    const sent = renderCard({}, { actionsEnabled: true });
    await approveAndConfirm();
    await screen.findByText(/Google confirmed it/);
    expect(sent.onApproving).toHaveBeenCalledTimes(1);
    expect(sent.onApproving).toHaveBeenCalledWith("p1", true);
    sent.unmount();

    vi.mocked(fetch).mockImplementation(besideOptions(() => Promise.resolve(jsonResponse(409, { reason: "ACTIONS_UNAVAILABLE" }))));
    const refused = renderCard({}, { actionsEnabled: true });
    await approveAndConfirm();
    expect(await screen.findByRole("alert")).toBeVisible();
    expect(refused.onApproving.mock.calls).toEqual([
      ["p1", true],
      ["p1", false],
    ]);
    refused.unmount();

    // No longer open: the caller keeps its copy, since Home may have stopped listing the row and the refusal must still be read.
    vi.mocked(fetch).mockImplementation(besideOptions(() => Promise.resolve(jsonResponse(409, { reason: "ALREADY_DECIDED" }))));
    const closed = renderCard({}, { actionsEnabled: true });
    await approveAndConfirm();
    expect(await screen.findByText("Already decided.")).toBeVisible();
    expect(closed.onApproving.mock.calls).toEqual([["p1", true]]);
  });

  it("stops asking Google's answer once the card is gone", async () => {
    vi.mocked(fetch).mockImplementation((input) =>
      Promise.resolve(
        String(input).endsWith("/decision")
          ? jsonResponse(200, { proposal: proposalDto({ state: "APPROVED" }), grantUrl: null })
          : jsonResponse(200, proposalDto({ state: "APPROVED" })),
      ),
    );
    const { unmount, onDecided } = renderCard({}, { actionsEnabled: true });
    await approveAndConfirm();
    const polls = () => vi.mocked(fetch).mock.calls.filter(([u]) => String(u) === "/api/v1/agent/proposals/p1").length;
    await waitFor(() => expect(polls()).toBeGreaterThan(0));
    unmount();
    const atUnmount = polls();
    await new Promise((r) => setTimeout(r, 30));
    expect(polls()).toBeLessThanOrEqual(atUnmount + 1);
    const settledCount = polls();
    await new Promise((r) => setTimeout(r, 30));
    expect(polls()).toBe(settledCount);
    expect(onDecided).not.toHaveBeenCalled();
  });

  it("shows the reason Approve is off to a keyboard user", async () => {
    // A one-sentence reason, so no Details link comes first in the tab order.
    renderCard({ explanation: "No activity for 94 days." }, { actionsEnabled: false });
    await userEvent.tab();
    expect(document.activeElement).toHaveAttribute("aria-label", "Approve");
    expect(await screen.findByRole("tooltip")).toHaveTextContent("Approved actions are switched off right now.");
  });

  it("cancels a decline without posting", async () => {
    renderCard();
    await userEvent.click(screen.getByRole("button", { name: "Not this one" }));
    await userEvent.click(screen.getByRole("button", { name: "Cancel" }));
    expect(screen.queryByRole("textbox")).toBeNull();
    expect(fetch).not.toHaveBeenCalled();
  });

  it("snoozes for 7 days", async () => {
    const { onDecided } = renderCard();
    await userEvent.click(screen.getByRole("button", { name: "Snooze 7 days" }));
    await waitFor(() => expect(onDecided).toHaveBeenCalledWith("p1", "SNOOZE"));
    expect(decisionCall().body).toEqual({ decision: "SNOOZE", snoozeDays: 7 });
  });

  it("opens the evidence for a seat", async () => {
    vi.mocked(fetch).mockImplementation(() => Promise.resolve(new Response(null, { status: 404 })));
    renderCard();
    await userEvent.click(screen.getByRole("button", { name: "Show evidence" }));
    expect(await screen.findByRole("dialog")).toBeVisible();
    await waitFor(() =>
      expect(vi.mocked(fetch).mock.calls.some(([u]) => String(u).startsWith("/api/v1/seats/seat-1/signals"))).toBe(true),
    );
  });

  it("offers the Admin console and I did this for a review", async () => {
    const { onDecided } = renderCard({
      kind: "REVIEW",
      subjectType: "DOMAIN",
      seatId: null,
      primaryEmail: null,
      skuId: null,
      skuName: null,
      monthlyMinor: null,
      currency: null,
      provenance: null,
      realisable: "NONE",
      explanation: "3 accounts without 2-step verification.",
      reviewUrl: "https://admin.google.com/ac/security/2sv",
    });
    const link = screen.getByRole("link", { name: /open admin console/i });
    expect(link).toHaveAttribute("href", "https://admin.google.com/ac/security/2sv");
    expect(link).toHaveAttribute("target", "_blank");
    expect(link).toHaveAttribute("rel", expect.stringContaining("noopener"));
    expect(screen.queryByRole("button", { name: "Approve" })).toBeNull();
    expect(screen.queryByRole("button", { name: "Show evidence" })).toBeNull();
    await userEvent.click(screen.getByRole("button", { name: "I did this" }));
    await waitFor(() => expect(onDecided).toHaveBeenCalledWith("p1", "DONE"));
    expect(decisionCall().body).toEqual({ decision: "DONE" });
  });

  it("labels a link to Google's help pages as a guide, not as the Admin console (spec 2026-11-20 §3.3)", () => {
    renderCard({
      kind: "REVIEW", subjectType: "DOMAIN", seatId: null, primaryEmail: null, skuId: null, skuName: null, monthlyMinor: null, currency: null,
      provenance: null, realisable: "NONE", reviewOf: "MAIL_DNS_GAP",
      explanation: "example.com publishes no DMARC policy. These are public DNS records, set where your domain's DNS is hosted, not in the Admin console.",
      reviewUrl: "https://knowledge.workspace.google.com/admin/security/set-up-dmarc",
    });
    expect(screen.getByRole("heading", { level: 3, name: "Review your mail DNS records" })).toBeVisible();
    const link = screen.getByRole("link", { name: "Read Google's guide" });
    expect(link).toHaveAttribute("href", "https://knowledge.workspace.google.com/admin/security/set-up-dmarc");
    expect(screen.queryByRole("link", { name: /open admin console/i })).toBeNull();
    expect(screen.queryByText(/its own Google Account|their own Google Account/)).toBeNull();
  });

  it("says the passkey is added in the owner's own Google Account, beside the console's user list (ruling 467)", () => {
    renderCard({
      kind: "REVIEW", skuId: null, skuName: null, monthlyMinor: null, currency: null, provenance: null, realisable: "NONE", reviewOf: "ADMIN_NO_PASSKEY",
      explanation: "This admin account has no passkey or security key, so its second sign-in step can be phished.",
      reviewUrl: "https://admin.google.com/ac/users",
    });
    expect(screen.getByRole("heading", { level: 3, name: "Review an admin's sign-in protection" })).toBeVisible();
    expect(screen.getByRole("link", { name: /open admin console/i })).toHaveAttribute("href", "https://admin.google.com/ac/users");
    expect(screen.getByText(/The passkey itself is added by the account's owner, in their own Google Account, under Security\./)).toBeVisible();
  });

  it("explains a refusal in plain words and stops offering answers to a closed proposal", async () => {
    vi.mocked(fetch).mockImplementation(besideOptions(() => Promise.resolve(jsonResponse(409, { reason: "EXPIRED" }))));
    const { onDecided } = renderCard();
    await userEvent.click(screen.getByRole("button", { name: "Snooze 7 days" }));
    expect(await screen.findByText("This proposal expired; it will come back if the situation persists.")).toBeVisible();
    expect(screen.getByRole("button", { name: "Snooze 7 days" })).toBeDisabled();
    expect(onDecided).not.toHaveBeenCalled();
  });

  it("says Already decided for a proposal decided elsewhere", async () => {
    vi.mocked(fetch).mockImplementation(besideOptions(() => Promise.resolve(jsonResponse(409, { reason: "ALREADY_DECIDED" }))));
    renderCard();
    await userEvent.click(screen.getByRole("button", { name: "Snooze 7 days" }));
    expect(await screen.findByText("Already decided.")).toBeVisible();
  });

  it("names a rejected reason and keeps the form open to fix it", async () => {
    vi.mocked(fetch).mockResolvedValue(jsonResponse(400, { error: "REASON_TOO_LONG" }));
    renderCard();
    await userEvent.click(screen.getByRole("button", { name: "Not this one" }));
    await userEvent.type(screen.getByRole("textbox", { name: /why not/i }), "x");
    await userEvent.click(screen.getByRole("button", { name: "Decline" }));
    expect(await screen.findByText("Keep the reason under 200 characters.")).toBeVisible();
    expect(screen.getByRole("button", { name: "Decline" })).toBeEnabled();
  });

  it("says when the service could not be reached, and lets the admin try again", async () => {
    vi.mocked(fetch).mockRejectedValueOnce(new TypeError("offline"));
    const { onDecided } = renderCard();
    await userEvent.click(screen.getByRole("button", { name: "Snooze 7 days" }));
    expect(await screen.findByText("That didn't save. Try again in a minute.")).toBeVisible();
    await userEvent.click(screen.getByRole("button", { name: "Snooze 7 days" }));
    await waitFor(() => expect(onDecided).toHaveBeenCalledWith("p1", "SNOOZE"));
  });

  it("a leaver's release says how many offboarding steps the admin log shows, and links to the checklist", () => {
    renderCard({ leaver: { seen: 3, total: 4, unknown: 0, logRead: true } });
    expect(screen.getByText("3 of 4 steps seen in Google's admin log")).toBeVisible();
    expect(screen.getByRole("link", { name: "Open the leaver checklist" })).toHaveAttribute("href", "/people#leaver-seat-1");
  });

  it("a leaver whose log could not be read says so", () => {
    renderCard({ leaver: { seen: 0, total: 4, unknown: 4, logRead: false } });
    expect(screen.getByText("Google's admin log could not be read on this scan")).toBeVisible();
  });
});

// Scheduled actions spec §5.1, §5.2, §4.1: approving for a date, a scheduled card, its holds, Change date and Run now.
describe("ProposalCard and a date", () => {
  const SCHEDULE = { scheduledFor: "2026-12-15", zone: "Europe/Berlin", dueAt: "2026-12-15T05:00:00Z", runBy: "2026-12-18T05:00:00Z", scheduledAt: "2026-11-21T10:00:00Z" };
  const OPTIONS = { today: "2026-11-21", earliest: "2026-11-22", latest: "2027-02-19", latestReason: "NINETY_DAYS", beforeRenewal: null, zone: "Europe/Berlin", dueTime: "06:00" };
  const scheduled = (over: Partial<ProposalDto> = {}) => proposalDto({ state: "APPROVED", decidedAt: "2026-11-21T10:00:00Z", schedule: SCHEDULE, ...over });

  type Route = (url: string, init?: RequestInit) => Response | Promise<Response> | undefined;
  /** Answers by URL: the options, then [route], then a 404. */
  function serveBy(route: Route = () => undefined) {
    vi.mocked(fetch).mockImplementation(async (input, init) => {
      const url = String(input);
      if (url === OPTIONS_URL) return jsonResponse(200, OPTIONS);
      return (await route(url, init)) ?? new Response(null, { status: 404 });
    });
  }
  const callsTo = (suffix: string, method?: string) =>
    vi.mocked(fetch).mock.calls.filter(([u, init]) => String(u).endsWith(suffix) && (method === undefined || (init?.method ?? "GET") === method));

  // The fixtures' "today" (OPTIONS.today): a scheduled date must stay in the future whenever the
  // suite runs. Only Date is faked, so waits and user events keep real timers.
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ["Date"] });
    vi.setSystemTime(new Date("2026-11-21T10:00:00Z"));
    vi.stubGlobal("fetch", vi.fn());
  });
  afterEach(() => {
    vi.unstubAllGlobals();
    vi.useRealTimers();
  });

  it("approves for a date: sends it, waits for nothing, and hands up the schedule", async () => {
    serveBy((url) => (url.endsWith("/decision") ? jsonResponse(200, { proposal: scheduled(), grantUrl: null }) : undefined));
    const { onDecided } = renderCard({}, { actionsEnabled: true });
    await userEvent.click(screen.getByRole("button", { name: "Approve" }));
    const dialog = await screen.findByRole("dialog");
    await userEvent.click(await within(dialog).findByRole("radio", { name: "On a date" }));
    fireEvent.change(within(dialog).getByLabelText("Date"), { target: { value: "2026-12-15" } });
    await userEvent.click(within(dialog).getByRole("button", { name: "Schedule release" }));
    await waitFor(() => expect(onDecided).toHaveBeenCalled());
    expect(decisionCall().body).toEqual({ decision: "APPROVE", scheduledFor: "2026-12-15" });
    expect(onDecided).toHaveBeenCalledWith("p1", "APPROVE", { state: "APPROVED", holdReason: null, outcome: null, reason: null, schedule: SCHEDULE });
    // Nothing runs before the date, so there is no poll for Google's answer.
    expect(callsTo("/proposals/p1")).toHaveLength(0);
    expect(screen.getByText("Scheduled · 15 Dec 2026")).toBeVisible();
    expect(screen.getByText("I'll release this on Tuesday 15 December 2026 at 06:00 (Europe/Berlin).")).toBeVisible();
  });

  it("shows a scheduled card with its chip, its day and time in its zone, and the figure as priced then", () => {
    renderCard(scheduled(), { actionsEnabled: true });
    const card = screen.getByRole("article");
    expect(within(card).getByText("Scheduled · 15 Dec 2026")).toBeVisible();
    expect(within(card).getByText("I'll release this on Tuesday 15 December 2026 at 06:00 (Europe/Berlin).")).toBeVisible();
    expect(figureOf(card)).toBe("14.40 EUR a month, as priced when you scheduled it");
    expect(within(card).queryByText(/Still working on it/)).toBeNull();
    expect(within(card).getByRole("button", { name: "Change date, alex@example.com" })).toBeEnabled();
    expect(within(card).getByRole("button", { name: "Run now, alex@example.com" })).toBeEnabled();
    expect(within(card).getByRole("button", { name: "Withdraw approval, alex@example.com" })).toBeEnabled();
    expect(within(card).queryByRole("button", { name: "Approve" })).toBeNull();
  });

  it.each([
    ["SCHEDULE_MISSED", "This was due on 15 December 2026 and could not run by 18 December 2026, 06:00 (Europe/Berlin). Nothing changed. Pick a new date, run it now, or withdraw it."],
    ["PLAN_CHANGED", "Your plan or renewal date changed after you scheduled this. Nothing will change until you confirm the date again."],
    ["NOT_PAID", "Approved actions are part of the paid plan, and this domain's plan has ended. It runs on its date if the plan is renewed before 18 December 2026."],
  ] as const)("says what %s means and what to do", (hold, text) => {
    renderCard(scheduled({ holdReason: hold }), { actionsEnabled: true });
    const alert = screen.getByText(text).closest('[role="status"]');
    expect(alert).toHaveClass("MuiAlert-colorWarning");
    expect(screen.getByRole("button", { name: /^Change date/ })).toBeEnabled();
  });

  // Final review item 2 (ruling 654): the future-tense line is a promise only while the row can still keep it.
  it.each(["SCHEDULE_MISSED", "PLAN_CHANGED", "NOT_PAID"] as const)("leaves out the future-tense line while it waits for you (%s)", (hold) => {
    renderCard(scheduled({ holdReason: hold }), { actionsEnabled: true });
    expect(screen.getByText("Scheduled · 15 Dec 2026")).toBeVisible();
    expect(screen.queryByText(/^I'll release this on/)).toBeNull();
  });

  it("leaves out the future-tense line while actions are off", () => {
    renderCard(scheduled(), { actionsEnabled: false });
    expect(screen.getByText("Scheduled · 15 Dec 2026")).toBeVisible();
    expect(screen.queryByText(/^I'll release this on/)).toBeNull();
  });

  it.each([null, "SCAN_STALE", "RATE_LIMITED"] as const)("says it was due, not that it will run, once its time has passed (hold %s)", (hold) => {
    const past = { ...SCHEDULE, scheduledFor: "2026-11-02", dueAt: "2026-11-02T05:00:00Z", runBy: "2099-11-05T05:00:00Z" };
    renderCard(scheduled({ schedule: past, holdReason: hold }), { actionsEnabled: true });
    expect(screen.queryByText(/^I'll release this on/)).toBeNull();
    expect(screen.getByText("This was due on Monday 2 November 2026 at 06:00 (Europe/Berlin).")).toBeVisible();
  });

  it("shows a suspended leaver's suspension date on its scheduled card", () => {
    renderCard(scheduled({ suspendedOn: "2026-10-02" }), { actionsEnabled: true });
    expect(screen.getByText("Suspended on 2 October 2026 (Google's admin log).")).toBeVisible();
  });

  it("offers only Withdraw while actions are off, and the paid buttons on a free domain", () => {
    const { unmount } = renderCard(scheduled(), { actionsEnabled: false });
    expect(screen.queryByRole("button", { name: /^Change date/ })).toBeNull();
    expect(screen.queryByRole("button", { name: /^Run now/ })).toBeNull();
    expect(screen.getByRole("button", { name: /^Withdraw approval/ })).toBeEnabled();
    unmount();
    renderCard(scheduled({ holdReason: "NOT_PAID" }), { actionsEnabled: true, locked: true });
    expect(screen.getByRole("button", { name: /^Change date, part of/ })).toBeVisible();
    expect(screen.getByRole("button", { name: /^Run now, part of/ })).toBeVisible();
  });

  it("changes the date: opens on its own date, sends the new one, and shows what the server now holds", async () => {
    const moved = { ...SCHEDULE, scheduledFor: "2026-12-20", dueAt: "2026-12-20T05:00:00Z", runBy: "2026-12-23T05:00:00Z", scheduledAt: "2026-11-21T11:00:00Z" };
    serveBy((url, init) => {
      if (url.endsWith("/schedule") && init?.method === "PUT") return new Response(null, { status: 204 });
      if (url.endsWith("/proposals/p1")) return jsonResponse(200, scheduled({ schedule: moved }));
    });
    renderCard(scheduled(), { actionsEnabled: true });
    await userEvent.click(screen.getByRole("button", { name: /^Change date/ }));
    const dialog = await screen.findByRole("dialog", { name: "Change the date" });
    expect(within(dialog).queryByRole("radio", { name: "Now" })).toBeNull();
    const field = await within(dialog).findByLabelText("Date");
    expect(field).toHaveValue("2026-12-15");
    fireEvent.change(field, { target: { value: "2026-12-20" } });
    await userEvent.click(within(dialog).getByRole("button", { name: "Change date" }));
    expect(await screen.findByText("Date changed.")).toBeVisible();
    expect(screen.getByText("Scheduled · 20 Dec 2026")).toBeVisible();
    const [put] = callsTo("/proposals/p1/schedule", "PUT");
    expect(JSON.parse(String(put[1]?.body))).toEqual({ scheduledFor: "2026-12-20" });
    expect(screen.queryByRole("dialog")).toBeNull();
  });

  it("confirms a plan-changed row by saving its own date again", async () => {
    serveBy((url, init) => {
      if (url.endsWith("/schedule") && init?.method === "PUT") return new Response(null, { status: 204 });
      if (url.endsWith("/proposals/p1")) return jsonResponse(200, scheduled({ schedule: { ...SCHEDULE, scheduledAt: "2026-11-21T12:00:00Z" } }));
    });
    renderCard(scheduled({ holdReason: "PLAN_CHANGED" }), { actionsEnabled: true });
    await userEvent.click(screen.getByRole("button", { name: /^Change date/ }));
    const dialog = await screen.findByRole("dialog", { name: "Change the date" });
    await within(dialog).findByLabelText("Date");
    // Review item 4: saving its own date again is confirming it.
    await userEvent.click(within(dialog).getByRole("button", { name: "Confirm date" }));
    expect(await screen.findByText("Date changed.")).toBeVisible();
    expect(JSON.parse(String(callsTo("/proposals/p1/schedule", "PUT")[0][1]?.body))).toEqual({ scheduledFor: "2026-12-15" });
    expect(screen.queryByText(/Your plan or renewal date changed/)).toBeNull();
  });

  it("says why a date change was refused, and sends the free domain to the plan", async () => {
    serveBy((url) => (url.endsWith("/schedule") ? jsonResponse(409, { reason: "SCHEDULE_FULL" }) : undefined));
    const { unmount } = renderCard(scheduled(), { actionsEnabled: true });
    await userEvent.click(screen.getByRole("button", { name: /^Change date/ }));
    await userEvent.click(await within(await screen.findByRole("dialog")).findByRole("button", { name: "Change date" }));
    expect(await screen.findByText(/^That date is full: I make at most 50 changes a day/)).toBeVisible();
    expect(screen.getByText("Scheduled · 15 Dec 2026")).toBeVisible();
    unmount();

    serveBy((url) => (url.endsWith("/schedule") ? jsonResponse(402, { reason: "PAID_FEATURE" }) : undefined));
    renderCard(scheduled(), { actionsEnabled: true });
    await userEvent.click(screen.getByRole("button", { name: /^Change date/ }));
    await userEvent.click(await within(await screen.findByRole("dialog")).findByRole("button", { name: "Change date" }));
    expect(await screen.findByRole("button", { name: "Upgrade" })).toBeVisible();
  });

  it("reads an unclear date change back: unchanged says so, unreadable says it doesn't know", async () => {
    serveBy((url) => {
      if (url.endsWith("/schedule")) return new Response(null, { status: 502 });
      if (url.endsWith("/proposals/p1")) return jsonResponse(200, scheduled());
    });
    const { unmount } = renderCard(scheduled(), { actionsEnabled: true });
    await userEvent.click(screen.getByRole("button", { name: /^Change date/ }));
    const dialog = await screen.findByRole("dialog");
    fireEvent.change(await within(dialog).findByLabelText("Date"), { target: { value: "2026-12-20" } });
    await userEvent.click(within(dialog).getByRole("button", { name: "Change date" }));
    expect(await screen.findByText("That didn't go through, so nothing changed. Try again.")).toBeVisible();
    unmount();

    serveBy(() => new Response(null, { status: 502 }));
    renderCard(scheduled(), { actionsEnabled: true });
    await userEvent.click(screen.getByRole("button", { name: /^Change date/ }));
    await userEvent.click(await within(await screen.findByRole("dialog")).findByRole("button", { name: "Change date" }));
    expect(await screen.findByText("I couldn't confirm whether that went through. Check under Activity before you try again.")).toBeVisible();
  });

  it("reads an unclear date change back: the new date there means it took", async () => {
    const moved = { ...SCHEDULE, scheduledFor: "2026-12-20", dueAt: "2026-12-20T05:00:00Z", scheduledAt: "2026-11-21T11:00:00Z" };
    serveBy((url) => {
      if (url.endsWith("/schedule")) return new Response(null, { status: 502 });
      if (url.endsWith("/proposals/p1")) return jsonResponse(200, scheduled({ schedule: moved }));
    });
    renderCard(scheduled(), { actionsEnabled: true });
    await userEvent.click(screen.getByRole("button", { name: /^Change date/ }));
    const dialog = await screen.findByRole("dialog");
    fireEvent.change(await within(dialog).findByLabelText("Date"), { target: { value: "2026-12-20" } });
    await userEvent.click(within(dialog).getByRole("button", { name: "Change date" }));
    expect(await screen.findByText("Date changed.")).toBeVisible();
    expect(screen.getByText("Scheduled · 20 Dec 2026")).toBeVisible();
  });

  it("runs it now only after confirming what it does now, sending an explicit null, then waits for Google", async () => {
    serveBy((url, init) => {
      if (url.endsWith("/schedule") && init?.method === "PUT") return new Response(null, { status: 204 });
      if (url.endsWith("/proposals/p1")) return jsonResponse(200, proposalDto({ state: "EXECUTED", latestAction: action() }));
    });
    const { onDecided } = renderCard(scheduled(), { actionsEnabled: true });
    await userEvent.click(screen.getByRole("button", { name: /^Run now/ }));
    const dialog = await screen.findByRole("dialog", { name: "Release the Business Standard licence now?" });
    expect(within(dialog).getByText("It was scheduled for Tuesday 15 December 2026; it runs now instead.")).toBeVisible();
    expect(within(dialog).getByText("On the Flexible plan the charge stops from the next billing cycle: 14.40 EUR a month.")).toBeVisible();
    await userEvent.click(within(dialog).getByRole("button", { name: "Cancel" }));
    expect(callsTo("/schedule")).toHaveLength(0);

    await userEvent.click(screen.getByRole("button", { name: /^Run now/ }));
    await userEvent.click(within(await screen.findByRole("dialog")).getByRole("button", { name: "Release licence now" }));
    expect(await screen.findByText("Done. The licence is released; Google confirmed it.")).toBeVisible();
    expect(vi.mocked(fetch).mock.calls.find(([u]) => String(u).endsWith("/schedule"))?.[1]?.body).toBe('{"scheduledFor":null}');
    expect(onDecided).toHaveBeenCalledWith("p1", "APPROVE", { state: "EXECUTED", holdReason: null, outcome: "DONE", reason: null });
  });

  it("reads an unclear Run now back: still scheduled means nothing changed", async () => {
    serveBy((url) => {
      if (url.endsWith("/schedule")) return new Response(null, { status: 503 });
      if (url.endsWith("/proposals/p1")) return jsonResponse(200, scheduled());
    });
    renderCard(scheduled(), { actionsEnabled: true });
    await userEvent.click(screen.getByRole("button", { name: /^Run now/ }));
    await userEvent.click(within(await screen.findByRole("dialog")).getByRole("button", { name: "Release licence now" }));
    expect(await screen.findByText("That didn't go through, so nothing changed. Try again.")).toBeVisible();
    expect(screen.getByText("Scheduled · 15 Dec 2026")).toBeVisible();
  });

  it("reads an unclear Run now back: no date any more means it went, and it waits for the outcome", async () => {
    serveBy((url) => {
      if (url.endsWith("/schedule")) return new Response(null, { status: 503 });
      if (url.endsWith("/proposals/p1")) return jsonResponse(200, proposalDto({ state: "EXECUTED", latestAction: action() }));
    });
    renderCard(scheduled(), { actionsEnabled: true });
    await userEvent.click(screen.getByRole("button", { name: /^Run now/ }));
    await userEvent.click(within(await screen.findByRole("dialog")).getByRole("button", { name: "Release licence now" }));
    expect(await screen.findByText("Done. The licence is released; Google confirmed it.")).toBeVisible();
  });

  it("does not offer a date for an undo", async () => {
    serveBy();
    renderCard({ kind: "REASSIGN_LICENCE", undoOfActionId: "a0" }, { actionsEnabled: true });
    await userEvent.click(screen.getByRole("button", { name: "Approve" }));
    await screen.findByRole("dialog");
    expect(screen.queryByRole("radiogroup")).toBeNull();
    expect(callsTo("/schedule-options")).toHaveLength(0);
  });

// Review items 1 and 4.
describe("ProposalCard, a scheduled row that has started, and the date dialog", () => {
  const SCHEDULE = { scheduledFor: "2026-12-15", zone: "Europe/Berlin", dueAt: "2026-12-15T05:00:00Z", runBy: "2026-12-18T05:00:00Z", scheduledAt: "2026-11-21T10:00:00Z" };
  const OPTIONS = { today: "2026-11-21", earliest: "2026-11-22", latest: "2027-02-19", latestReason: "NINETY_DAYS", beforeRenewal: null, zone: "Europe/Berlin", dueTime: "06:00" };
  beforeEach(() => vi.stubGlobal("fetch", vi.fn(async (input: RequestInfo | URL) => (String(input) === OPTIONS_URL ? jsonResponse(200, OPTIONS) : new Response(null, { status: 404 })))));
  afterEach(() => vi.unstubAllGlobals());

  it.each([
    ["its call is running", { latestAction: action({ outcome: "RUNNING", finishedAt: null }) }],
    ["Google did not confirm it", { holdReason: "UNKNOWN_OUTCOME" as const, withdrawable: false, latestAction: action({ outcome: "UNKNOWN_OUTCOME" }) }],
  ])("no longer shows its date, Change date or Run now once %s", (_name, over) => {
    renderCard(proposalDto({ state: "APPROVED", schedule: SCHEDULE, ...over }), { actionsEnabled: true });
    expect(screen.queryByText("Scheduled · 15 Dec 2026")).toBeNull();
    expect(screen.queryByRole("button", { name: /^Change date/ })).toBeNull();
    expect(screen.queryByRole("button", { name: /^Run now/ })).toBeNull();
    expect(figureOf()).toBe("14.40 EUR a month");
  });

  it("says what waiting costs in Change date, and is described by its content", async () => {
    renderCard(proposalDto({ state: "APPROVED", schedule: SCHEDULE }), { actionsEnabled: true });
    await userEvent.click(screen.getByRole("button", { name: /^Change date/ }));
    const dialog = await screen.findByRole("dialog", { name: "Change the date" });
    expect(await within(dialog).findByText("Until then the licence stays assigned and is billed as now (about 14.40 EUR a month).")).toBeVisible();
    expect(dialog).toHaveAccessibleDescription(/I'll release this licence on Tuesday 15 December 2026/);
    expect(within(dialog).getByRole("button", { name: "Change date" })).toBeEnabled();
  });

  // Ruling 659: confirming a plan-changed row is a decision on the plan now, so waiting is priced on it.
  it("prices the cost of waiting on a plan-changed row at the current plan's figure", async () => {
    renderCard(
      proposalDto({
        state: "APPROVED", schedule: SCHEDULE, holdReason: "PLAN_CHANGED", realisable: "AT_RENEWAL",
        currentFigure: { monthlyMinor: 1620, currency: "EUR", provenance: "LIST_PRICE_ESTIMATE", realisable: "NOW" },
      }),
      { actionsEnabled: true, planType: "FLEXIBLE" },
    );
    await userEvent.click(screen.getByRole("button", { name: /^Change date/ }));
    const dialog = await screen.findByRole("dialog", { name: "Change the date" });
    expect(await within(dialog).findByText("Until then the licence stays assigned and is billed as now (about 16.20 EUR a month).")).toBeVisible();
  });

  it("asks to confirm the date on a plan-changed row opened on its own date, and to change it once another is picked", async () => {
    renderCard(proposalDto({ state: "APPROVED", schedule: SCHEDULE, holdReason: "PLAN_CHANGED" }), { actionsEnabled: true });
    await userEvent.click(screen.getByRole("button", { name: /^Change date/ }));
    const dialog = await screen.findByRole("dialog", { name: "Change the date" });
    expect(await within(dialog).findByRole("button", { name: "Confirm date" })).toBeEnabled();
    fireEvent.change(within(dialog).getByLabelText("Date"), { target: { value: "2026-12-20" } });
    expect(within(dialog).getByRole("button", { name: "Change date" })).toBeEnabled();
  });
});
});
