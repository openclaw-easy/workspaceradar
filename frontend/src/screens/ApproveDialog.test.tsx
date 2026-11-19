import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import type { PlanType, ProposalDto } from "../api/types";
import { proposalDto } from "../test/agent";
import { render, screen, within } from "../test/render";
import ApproveDialog from "./ApproveDialog";

const NOTE = "The first time, Google will ask you to allow WorkspaceRadar to suspend users; you come straight back here.";

function renderDialog(
  over: Partial<ProposalDto> = {},
  props: Partial<{ canSuspend: boolean; busy: boolean; planType: PlanType; renewalDate: string | null }> = {},
) {
  const onConfirm = vi.fn();
  const onCancel = vi.fn();
  render(
    <ApproveDialog
      proposal={proposalDto(over)}
      planType={props.planType ?? "FLEXIBLE"}
      renewalDate={props.renewalDate ?? null}
      canSuspend={props.canSuspend ?? false}
      busy={props.busy ?? false}
      onConfirm={onConfirm}
      onCancel={onCancel}
    />,
  );
  return { onConfirm, onCancel };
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
});
