import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import type { ProposalDto } from "../api/types";
import { proposalDto } from "../test/agent";
import { render, screen, within } from "../test/render";
import ApproveDialog from "./ApproveDialog";

const NOTE = "The first time, Google will ask you to allow WorkspaceRadar to suspend users; you come straight back here.";

function renderDialog(over: Partial<ProposalDto> = {}, props: Partial<{ canSuspend: boolean; busy: boolean }> = {}) {
  const onConfirm = vi.fn();
  const onCancel = vi.fn();
  render(
    <ApproveDialog
      proposal={proposalDto(over)}
      planType="FLEXIBLE"
      renewalDate={null}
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

  it("names the undo actions too", () => {
    renderDialog({ kind: "UNSUSPEND_USER", skuName: null });
    expect(screen.getByRole("button", { name: "Unsuspend account" })).toBeVisible();
  });
});
