import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { PlanType, ProposalDto, ScheduleOptionsDto } from "../api/types";
import { proposalDto } from "../test/agent";
import { jsonResponse } from "../test/billing";
import { cleanup, fireEvent, render, screen, within } from "../test/render";
import { RELEASE_AFTER_UNRESOLVED, RELEASE_WAIT_FOR_TRANSFER } from "../lib/transferCopy";
import ApproveDialog from "./ApproveDialog";

const NOTE = "The first time, Google will ask you to allow WorkspaceRadar to suspend users; you come straight back here.";

function renderDialog(
  over: Partial<ProposalDto> = {},
  props: Partial<{ canSuspend: boolean; busy: boolean; planType: PlanType; renewalDate: string | null; scheduling: boolean }> = {},
) {
  const onConfirm = vi.fn();
  const onCancel = vi.fn();
  const view = render(
    <ApproveDialog
      proposal={proposalDto(over)}
      planType={props.planType ?? "FLEXIBLE"}
      renewalDate={props.renewalDate ?? null}
      canSuspend={props.canSuspend ?? false}
      busy={props.busy ?? false}
      scheduling={props.scheduling}
      onConfirm={onConfirm}
      onCancel={onCancel}
    />,
  );
  return { onConfirm, onCancel, unmount: view.unmount };
}

const SUSPEND: Partial<ProposalDto> = { kind: "SUSPEND_USER", skuId: null, skuName: null, monthlyMinor: null, currency: null, realisable: "NONE" };

describe("ApproveDialog", () => {
  it("asks about the licence, names the seat and states the effect", () => {
    renderDialog();
    const dialog = screen.getByRole("dialog", { name: "Release the Business Standard licence?" });
    expect(within(dialog).getByText("alex@example.com")).toBeVisible();
    expect(within(dialog).getByText("The Business Standard licence is removed from alex@example.com. The account stays, but Google warns that removing a licence can lose the person's data.")).toBeVisible();
    expect(within(dialog).getByText("On the Flexible plan the charge stops from the next billing cycle: 14.40 EUR a month.")).toBeVisible();
    expect(within(dialog).getAllByRole("listitem")).toHaveLength(3);
    expect(within(dialog).queryByText(NOTE)).toBeNull();
  });

  it("confirms with the action's own name and cancels", async () => {
    const { onConfirm, onCancel } = renderDialog();
    await userEvent.click(screen.getByRole("button", { name: "Release licence" }));
    expect(onConfirm).toHaveBeenCalledTimes(1);
    await userEvent.click(screen.getByRole("button", { name: "Cancel" }));
    expect(onCancel).toHaveBeenCalledTimes(1);
  });

  it("warns a suspension about Google's permission screen until it is granted", async () => {
    renderDialog(SUSPEND, { canSuspend: false });
    expect(screen.getByRole("dialog", { name: "Suspend the account?" })).toBeVisible();
    expect(screen.getByText(NOTE)).toBeVisible();
    expect(screen.getByRole("button", { name: "Suspend account" })).toBeEnabled();
  });

  it("leaves the note out once the permission is granted", () => {
    renderDialog(SUSPEND, { canSuspend: true });
    expect(screen.queryByText(NOTE)).toBeNull();
  });

  it("disables both buttons while the answer is on its way", () => {
    renderDialog({}, { busy: true });
    expect(screen.getByRole("button", { name: "Release licence" })).toBeDisabled();
    expect(screen.getByRole("button", { name: "Cancel" })).toBeDisabled();
  });

  // Ruling 197: the bill sentence of an add-on release names no Workspace timing and no renewal date, whatever plan is declared.
  describe("an add-on release", () => {
    const ADD_ON: Partial<ProposalDto> = { addOn: true, skuId: "1010380002", skuName: "AppSheet Enterprise Standard", monthlyMinor: 1000, realisable: "UNKNOWN_PLAN" };
    const BILL =
      "This add-on is billed as its own subscription, on terms I can't see, so I can't say when the charge stops: from the next billing cycle " +
      "if it is billed flexibly, at its own renewal on an annual term if you renew for fewer licences. It is worth 10.00 EUR a month.";

    it.each<[PlanType, string | null]>([["FLEXIBLE", null], ["ANNUAL_COMMITMENT", "2027-02-17"], ["UNKNOWN", null]])(
      "on a %s tenant states the add-on's own terms",
      (planType, renewalDate) => {
        renderDialog(ADD_ON, { planType, renewalDate });
        const dialog = screen.getByRole("dialog", { name: "Release the AppSheet Enterprise Standard licence?" });
        expect(within(dialog).getByText(BILL)).toBeVisible();
        expect(within(dialog).queryByText(/17 February 2027/)).toBeNull();
        expect(within(dialog).queryByText(/On the Flexible plan|On your annual plan|which plan you're on/)).toBeNull();
      },
    );

    it("a Workspace release keeps the plan's sentence, the renewal date included", () => {
      renderDialog({}, { planType: "ANNUAL_COMMITMENT", renewalDate: "2027-02-17" });
      expect(
        screen.getByText(
          'On your annual plan the seat stays paid until renewal on 17 February 2027; it is free for the next hire now. It lowers the bill by up to 14.40 EUR a month at renewal, and only if you choose "Auto-renew my contract with fewer licenses" under Billing.',
        ),
      ).toBeVisible();
    });
  });

  it("names the undo actions too", () => {
    renderDialog({ kind: "UNSUSPEND_USER", skuName: null });
    expect(screen.getByRole("button", { name: "Unsuspend account" })).toBeVisible();
  });

  it("a release of a leaver whose file transfer is not over says to wait for it, and only then (ruling 1071)", () => {
    const { unmount } = renderDialog({ transferUnfinished: true });
    expect(screen.getByText(RELEASE_WAIT_FOR_TRANSFER)).toBeVisible();
    unmount();
    renderDialog();
    expect(screen.queryByText(RELEASE_WAIT_FOR_TRANSFER)).toBeNull();
  });

  it("a release after a transfer that closed with no word from Google says to check the console (ruling 1100)", () => {
    renderDialog({ transferUnresolved: true });
    expect(screen.getByText(RELEASE_AFTER_UNRESOLVED)).toBeVisible();
  });
});

// Scheduled actions spec §5.1: the When group, each sentence a date adds, and the renewal choice offered and not.
describe("ApproveDialog with a date", () => {
  const OPTIONS: ScheduleOptionsDto = {
    today: "2026-11-21",
    earliest: "2026-11-22",
    latest: "2027-05-31",
    latestReason: "RENEWAL",
    beforeRenewal: "2027-05-25",
    zone: "Europe/Berlin",
    dueTime: "06:00",
  };
  const FLEX_OPTIONS: ScheduleOptionsDto = { ...OPTIONS, latest: "2027-02-19", latestReason: "NINETY_DAYS", beforeRenewal: null };
  const ANNUAL = { planType: "ANNUAL_COMMITMENT" as const, renewalDate: "2027-06-01", scheduling: true };

  function answerOptions(response: Response) {
    vi.mocked(fetch).mockImplementation(async (input) =>
      String(input) === "/api/v1/agent/schedule-options" ? response.clone() : new Response(null, { status: 404 }),
    );
  }

  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));
  afterEach(() => vi.unstubAllGlobals());

  const dateField = () => screen.getByLabelText("Date");

  it("reads nothing and offers no date without scheduling: the dialog it always was", () => {
    renderDialog();
    expect(screen.queryByRole("radiogroup")).toBeNull();
    expect(fetch).not.toHaveBeenCalled();
  });

  it("defaults to Now, which confirms with no date, exactly as before", async () => {
    answerOptions(jsonResponse(200, FLEX_OPTIONS));
    const { onConfirm } = renderDialog({}, { scheduling: true });
    const group = await screen.findByRole("radiogroup", { name: "When" });
    await within(group).findByRole("radio", { name: "On a date" });
    expect(within(group).getByRole("radio", { name: "Now" })).toBeChecked();
    await userEvent.click(screen.getByRole("button", { name: "Release licence" }));
    expect(onConfirm).toHaveBeenCalledWith();
    expect(vi.mocked(fetch).mock.calls.map(([u]) => String(u))).toEqual(["/api/v1/agent/schedule-options"]);
  });

  it("offers the week before renewal on an annual plan for a release realisable at renewal, with its sentence", async () => {
    answerOptions(jsonResponse(200, OPTIONS));
    const { onConfirm } = renderDialog({ realisable: "AT_RENEWAL" }, ANNUAL);
    await userEvent.click(await screen.findByRole("radio", { name: "The week before renewal (Tuesday 25 May 2027)" }));
    expect(
      screen.getByText(
        "I'll release this licence on Tuesday 25 May 2027 at 06:00 (Europe/Berlin). Until then nothing changes, and you can change the date or withdraw it. On the day it runs only if the account is still idle, the licence is still assigned, and your plan and renewal date are as they are now.",
      ),
    ).toBeVisible();
    expect(screen.getByText("The seat is paid until 1 June 2027 either way. Lower your licence count for the renewal in the Admin console.")).toBeVisible();
    // An annual Workspace seat is paid until renewal either way: no cost-of-waiting sentence.
    expect(screen.queryByText(/Until then the licence stays assigned/)).toBeNull();
    await userEvent.click(screen.getByRole("button", { name: "Schedule release" }));
    expect(onConfirm).toHaveBeenCalledWith("2027-05-25");
  });

  it.each<[string, Partial<ProposalDto>, PlanType]>([
    ["on the Flexible plan", {}, "FLEXIBLE"],
    ["for an add-on, billed on its own terms", { addOn: true, realisable: "UNKNOWN_PLAN" }, "ANNUAL_COMMITMENT"],
    ["for a suspension", { kind: "SUSPEND_USER", skuId: null, skuName: null, monthlyMinor: null, currency: null, realisable: "NONE" }, "ANNUAL_COMMITMENT"],
  ])("does not offer the week before renewal %s", async (_name, over, planType) => {
    answerOptions(jsonResponse(200, OPTIONS));
    renderDialog(over, { planType, renewalDate: "2027-06-01", scheduling: true });
    await screen.findByRole("radio", { name: "On a date" });
    expect(screen.queryByRole("radio", { name: /The week before renewal/ })).toBeNull();
  });

  it("bounds the date field by the server's window, and never confirms a date outside it", async () => {
    answerOptions(jsonResponse(200, FLEX_OPTIONS));
    const { onConfirm } = renderDialog({}, { scheduling: true });
    await userEvent.click(await screen.findByRole("radio", { name: "On a date" }));
    expect(dateField()).toHaveAttribute("min", "2026-11-22");
    expect(dateField()).toHaveAttribute("max", "2027-02-19");
    expect(screen.getByText("From 22 November 2026 to 19 February 2027 (90 days from today).")).toBeVisible();
    // Nothing typed yet: nothing to confirm.
    const confirm = screen.getByRole("button", { name: "Release licence" });
    expect(confirm).toBeDisabled();
    fireEvent.change(dateField(), { target: { value: "2027-03-01" } });
    expect(screen.getByText("Pick a date from 22 November 2026 to 19 February 2027.")).toBeVisible();
    expect(screen.getByRole("button", { name: "Release licence" })).toBeDisabled();
    fireEvent.change(dateField(), { target: { value: "2026-12-15" } });
    expect(screen.getByText(/^I'll release this licence on Tuesday 15 December 2026 at 06:00 \(Europe\/Berlin\)\./)).toBeVisible();
    expect(screen.getByText("Until then the licence stays assigned and is billed as now (about 14.40 EUR a month).")).toBeVisible();
    await userEvent.click(screen.getByRole("button", { name: "Schedule release" }));
    expect(onConfirm).toHaveBeenCalledWith("2026-12-15");
  });

  it("says waiting may cost money on an unknown plan, and nothing without a figure", async () => {
    answerOptions(jsonResponse(200, FLEX_OPTIONS));
    renderDialog({ realisable: "UNKNOWN_PLAN" }, { planType: "UNKNOWN", scheduling: true });
    await userEvent.click(await screen.findByRole("radio", { name: "On a date" }));
    fireEvent.change(dateField(), { target: { value: "2026-12-15" } });
    expect(screen.getByText("Until then the licence stays assigned and may be billed as now (about 14.40 EUR a month).")).toBeVisible();
    cleanup();
    renderDialog({ monthlyMinor: null, currency: null }, { scheduling: true });
    await userEvent.click(await screen.findByRole("radio", { name: "On a date" }));
    fireEvent.change(dateField(), { target: { value: "2026-12-15" } });
    expect(screen.queryByText(/Until then the licence stays assigned/)).toBeNull();
  });

  it("offers only Now, and says why, when the renewal date has passed or is tomorrow (ruling 643)", async () => {
    answerOptions(jsonResponse(409, { reason: "RENEWAL_DATE_PASSED" }));
    renderDialog({ realisable: "AT_RENEWAL" }, ANNUAL);
    expect(await screen.findByText("The renewal date has passed or is tomorrow; update it in Settings.")).toBeVisible();
    expect(screen.getAllByRole("radio")).toHaveLength(1);
    expect(screen.getByRole("radio", { name: "Now" })).toBeChecked();
    expect(screen.getByRole("button", { name: "Release licence" })).toBeEnabled();
  });

  it("offers only Now when the dates don't load", async () => {
    answerOptions(new Response(null, { status: 500 }));
    renderDialog({}, { scheduling: true });
    expect(await screen.findByText("The dates you can choose didn't load, so this can only run now. Close this and try again to pick a date.")).toBeVisible();
    expect(screen.getAllByRole("radio")).toHaveLength(1);
  });

  it("keeps Now pressable while the dates load", () => {
    vi.mocked(fetch).mockReturnValue(new Promise<Response>(() => {}));
    const { onConfirm } = renderDialog({}, { scheduling: true });
    expect(screen.getByText("Loading the dates you can choose…")).toBeVisible();
    fireEvent.click(screen.getByRole("button", { name: "Release licence" }));
    expect(onConfirm).toHaveBeenCalledWith();
  });

  it("shows a suspended leaver's suspension date beside the date field, and suggests nothing from it", async () => {
    answerOptions(jsonResponse(200, FLEX_OPTIONS));
    renderDialog({ suspendedOn: "2026-10-02" }, { scheduling: true });
    expect(await screen.findByText("Suspended on 2 October 2026 (Google's admin log).")).toBeVisible();
    expect(screen.getByRole("radio", { name: "Now" })).toBeChecked();
  });

  it("names a scheduled suspension's button", async () => {
    answerOptions(jsonResponse(200, FLEX_OPTIONS));
    renderDialog(SUSPEND, { canSuspend: true, scheduling: true });
    await userEvent.click(await screen.findByRole("radio", { name: "On a date" }));
    fireEvent.change(dateField(), { target: { value: "2026-12-15" } });
    expect(screen.getByRole("button", { name: "Schedule suspension" })).toBeEnabled();
    expect(screen.getByText(/^I'll suspend this account on Tuesday 15 December 2026/)).toBeVisible();
  });
});
