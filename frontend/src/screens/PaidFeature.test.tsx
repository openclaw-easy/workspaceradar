import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import { billingDto, WithBilling } from "../test/billing";
import { render, screen } from "../test/render";
import { LockedFeatureCard, PaidButton } from "./PaidFeature";

describe("PaidFeature", () => {
  it("a locked card names the plan and this domain's price, with one Upgrade that opens the plan", async () => {
    const openPlan = vi.fn();
    render(
      <WithBilling billing={billingDto({ tier: "BUSINESS", licensedUsers: 40 })} openPlan={openPlan}>
        <LockedFeatureCard title="History" />
      </WithBilling>,
    );
    expect(screen.getByRole("heading", { name: "History" })).toBeVisible();
    expect(
      screen.getByText("Part of WorkspaceRadar Paid: weekly rescans with the weekly briefing, approved actions, history, AI seats and exports. €15 a month for your domain."),
    ).toBeVisible();
    expect(screen.getAllByRole("button")).toHaveLength(1);
    await userEvent.click(screen.getByRole("button", { name: "Upgrade" }));
    expect(openPlan).toHaveBeenCalledOnce();
  });

  it("a locked export keeps its label, says it is paid, and opens the plan instead of downloading", async () => {
    const openPlan = vi.fn();
    render(
      <WithBilling billing={billingDto()} openPlan={openPlan}>
        <PaidButton label="Download seats as CSV" variant="outlined" />
      </WithBilling>,
    );
    const button = screen.getByRole("button", { name: "Download seats as CSV, part of WorkspaceRadar Paid" });
    expect(button).toHaveTextContent("Download seats as CSV");
    expect(screen.queryByRole("link")).toBeNull();
    await userEvent.click(button);
    expect(openPlan).toHaveBeenCalledOnce();
  });
});
