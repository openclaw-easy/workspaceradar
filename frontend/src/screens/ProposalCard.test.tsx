/**
 * ProposalCard: one thing the agent proposes, with every way the admin can answer it. Nothing
 * here changes the domain (Rule 8): Approve is disabled until execution ships, and the other
 * answers only tell the agent what the admin decided.
 */
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { billingDto, jsonResponse, WithBilling } from "../test/billing";
import { proposalDto } from "../test/agent";
import { render, screen, waitFor, within } from "../test/render";
import ProposalCard from "./ProposalCard";
import type { ProposalDto } from "../api/types";

function renderCard(over: Partial<ProposalDto> = {}, props: Partial<{ actionsEnabled: boolean; locked: boolean }> = {}) {
  const onDecided = vi.fn();
  const openPlan = vi.fn();
  const utils = render(
    <WithBilling billing={props.locked ? billingDto() : null} openPlan={openPlan}>
      <ProposalCard
        proposal={proposalDto(over)}
        jobId="job-1"
        actionsEnabled={props.actionsEnabled ?? false}
        locked={props.locked ?? false}
        onDecided={onDecided}
      />
    </WithBilling>,
  );
  return { ...utils, onDecided, openPlan };
}

function decisionCall() {
  const call = vi.mocked(fetch).mock.calls.find(([url]) => String(url).endsWith("/decision"));
  expect(call).toBeDefined();
  const [url, init] = call!;
  return { url: String(url), method: init?.method, body: JSON.parse(String(init?.body)) };
}

describe("ProposalCard", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn().mockResolvedValue(new Response(null, { status: 204 }))));
  afterEach(() => vi.unstubAllGlobals());

  it("shows the seat, what is proposed, why, and the figure with its currency", () => {
    renderCard();
    const card = screen.getByRole("article", { name: "Release the Business Standard licence" });
    expect(within(card).getByText("alex@example.com")).toBeVisible();
    expect(within(card).getByText(/No activity for 94 days/)).toBeVisible();
    expect(within(card).getByText("14.40 EUR a month")).toBeVisible();
  });

  it("says when the saving can be had, and when it is an estimate", () => {
    const { unmount } = renderCard({ realisable: "AT_RENEWAL" });
    expect(screen.getByText("14.40 EUR a month at renewal")).toBeVisible();
    unmount();
    renderCard({ realisable: "UNKNOWN_PLAN", provenance: "LIST_PRICE_ESTIMATE" });
    expect(screen.getByText("14.40 EUR a month, if you're on the Flexible plan (estimate)")).toBeVisible();
  });

  it("shows no figure when the proposal has none", () => {
    renderCard({ kind: "SUSPEND_USER", monthlyMinor: null, currency: null, provenance: null, realisable: "NONE" });
    expect(screen.queryByText(/a month/)).toBeNull();
  });

  it("keeps Approve disabled, with the reason, until approvals ship", async () => {
    renderCard({}, { actionsEnabled: false });
    const approve = screen.getByRole("button", { name: "Approve" });
    expect(approve).toBeDisabled();
    await userEvent.hover(approve.parentElement!);
    expect(await screen.findByRole("tooltip")).toHaveTextContent("Approvals arrive in the next release");
  });

  it("offers Approve as part of the paid plan on a free domain", async () => {
    const { openPlan } = renderCard({}, { actionsEnabled: true, locked: true });
    await userEvent.click(screen.getByRole("button", { name: /^Approve, part of WorkspaceRadar Paid$/ }));
    expect(openPlan).toHaveBeenCalled();
    expect(fetch).not.toHaveBeenCalled();
  });

  it("approves when approvals are on and the domain is paid", async () => {
    const { onDecided } = renderCard({}, { actionsEnabled: true });
    await userEvent.click(screen.getByRole("button", { name: "Approve" }));
    await waitFor(() => expect(onDecided).toHaveBeenCalledWith("p1", "APPROVE"));
    expect(decisionCall().body).toEqual({ decision: "APPROVE" });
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

  it("shows the reason Approve is off to a keyboard user", async () => {
    renderCard({}, { actionsEnabled: false });
    await userEvent.tab();
    expect(document.activeElement).toHaveAttribute("aria-label", "Approve");
    expect(await screen.findByRole("tooltip")).toHaveTextContent("Approvals arrive in the next release");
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

  it("explains a refusal in plain words and stops offering answers to a closed proposal", async () => {
    vi.mocked(fetch).mockResolvedValue(jsonResponse(409, { reason: "EXPIRED" }));
    const { onDecided } = renderCard();
    await userEvent.click(screen.getByRole("button", { name: "Snooze 7 days" }));
    expect(await screen.findByText("This proposal expired; it will come back if the situation persists.")).toBeVisible();
    expect(screen.getByRole("button", { name: "Snooze 7 days" })).toBeDisabled();
    expect(onDecided).not.toHaveBeenCalled();
  });

  it("says Already decided for a proposal decided elsewhere", async () => {
    vi.mocked(fetch).mockResolvedValue(jsonResponse(409, { reason: "ALREADY_DECIDED" }));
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
});
