import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import { proposalDto } from "../test/agent";
import { render, screen, within } from "../test/render";
import ApproveAllDialog from "./ApproveAllDialog";

const releases = [
  proposalDto({ id: "a", primaryEmail: "alex@example.com", monthlyMinor: 1440 }),
  proposalDto({ id: "b", primaryEmail: "sam@example.com", skuName: "Business Starter", monthlyMinor: 720, realisable: "AT_RENEWAL", provenance: "LIST_PRICE_ESTIMATE" }),
  proposalDto({ id: "c", primaryEmail: "kim@example.com", monthlyMinor: null, currency: null, realisable: "NONE" }),
];

function renderDialog(over: Partial<Parameters<typeof ApproveAllDialog>[0]> = {}) {
  const onConfirm = vi.fn();
  const onCancel = vi.fn();
  render(<ApproveAllDialog releases={releases} currency="EUR" planType="FLEXIBLE" busy={false} onConfirm={onConfirm} onCancel={onCancel} {...over} />);
  return { onConfirm, onCancel };
}

describe("ApproveAllDialog", () => {
  it("lists every release with its seat, licence and figure, and the total of what is priced", () => {
    renderDialog();
    expect(screen.getByRole("dialog", { name: "Approve all 3 releases?" })).toBeVisible();
    const items = screen.getAllByRole("listitem");
    expect(items).toHaveLength(3);
    expect(items[0]).toHaveTextContent("alex@example.com");
    expect(items[0]).toHaveTextContent("Business Standard");
    expect(items[0]).toHaveTextContent("14.40 EUR a month");
    expect(items[1]).toHaveTextContent("Business Starter");
    expect(items[1]).toHaveTextContent("7.20 EUR a month (estimate)");
    // No price is said so, never shown as zero.
    expect(items[2]).toHaveTextContent("No price known");
    expect(items[2]).not.toHaveTextContent("0.00");
    expect(screen.getByText("Together: 21.60 EUR a month (estimate), for the 2 releases priced in EUR.")).toBeVisible();
  });

  it("on an annual plan every line and the total read at renewal, whatever the row stored when it was made", () => {
    renderDialog({
      planType: "ANNUAL_COMMITMENT",
      releases: [proposalDto({ id: "a", monthlyMinor: 1000, realisable: "NOW" }), proposalDto({ id: "b", monthlyMinor: 500, realisable: "AT_RENEWAL" })],
    });
    const items = screen.getAllByRole("listitem");
    expect(items[0]).toHaveTextContent("10.00 EUR a month at renewal if you renew for fewer licences");
    expect(items[1]).toHaveTextContent("5.00 EUR a month at renewal if you renew for fewer licences");
    expect(screen.getByText("Together: 15.00 EUR a month at renewal if you renew for fewer licences, for the 2 releases priced in EUR.")).toBeVisible();
    expect(screen.queryByText(/ a month now/)).toBeNull();
  });

  it("on an unknown plan the total is qualified like its lines", () => {
    renderDialog({ planType: "UNKNOWN", releases: [proposalDto({ id: "a", monthlyMinor: 1000, realisable: "NOW" })] });
    expect(screen.getByText("Together: 10.00 EUR a month, if you're on the Flexible plan, for the 1 release priced in EUR.")).toBeVisible();
  });

  // Ruling 197: add-on releases are summed apart, with their own conditional; the plan's total covers Workspace releases only.
  describe("with add-on releases", () => {
    const addOn = (id: string, monthlyMinor: number) =>
      proposalDto({ id, addOn: true, skuId: "1010380002", skuName: "AppSheet Enterprise Standard", monthlyMinor, realisable: "UNKNOWN_PLAN" });
    const mixed = [proposalDto({ id: "a", monthlyMinor: 1000, realisable: "AT_RENEWAL" }), proposalDto({ id: "b", monthlyMinor: 500 }), addOn("c", 1000)];

    it("on an annual plan the add-on line and its sum keep the add-on's conditional", () => {
      renderDialog({ planType: "ANNUAL_COMMITMENT", releases: mixed });
      const items = screen.getAllByRole("listitem");
      expect(items[0]).toHaveTextContent("10.00 EUR a month at renewal if you renew for fewer licences");
      expect(items[2]).toHaveTextContent("AppSheet Enterprise Standard — 10.00 EUR a month, if the add-on is billed flexibly");
      expect(items[2]).not.toHaveTextContent("at renewal");
      expect(
        screen.getByText(
          "Together: 15.00 EUR a month at renewal if you renew for fewer licences, for the 2 releases priced in EUR; plus 10.00 EUR a month, if the add-on is billed flexibly, for the 1 add-on release priced in EUR.",
        ),
      ).toBeVisible();
    });

    it("on the Flexible plan the add-on is not counted as stopping next cycle", () => {
      renderDialog({ planType: "FLEXIBLE", releases: mixed });
      expect(screen.getAllByRole("listitem")[2]).toHaveTextContent("10.00 EUR a month, if the add-on is billed flexibly");
      expect(
        screen.getByText("Together: 15.00 EUR a month, for the 2 releases priced in EUR; plus 10.00 EUR a month, if the add-on is billed flexibly, for the 1 add-on release priced in EUR."),
      ).toBeVisible();
    });

    it("add-ons alone are summed under their own conditional", () => {
      renderDialog({ planType: "ANNUAL_COMMITMENT", releases: [addOn("c", 1000), addOn("d", 500)] });
      expect(screen.getByText("Together: 15.00 EUR a month, if the add-ons are billed flexibly, for the 2 add-on releases priced in EUR.")).toBeVisible();
    });
  });

  it("leaves out of the total what is priced in another currency", () => {
    renderDialog({ releases: [proposalDto({ id: "a", monthlyMinor: 1000 }), proposalDto({ id: "b", monthlyMinor: 900, currency: "USD" })] });
    expect(screen.getByText("Together: 10.00 EUR a month, for the 1 release priced in EUR.")).toBeVisible();
  });

  it("says the fresh check before anything is released, and names the button for the count", () => {
    renderDialog();
    expect(
      screen.getByText("Each one is released only after a fresh check that the licence is still assigned. Anything that changed since the scan is skipped, not released."),
    ).toBeVisible();
    expect(screen.getByRole("button", { name: "Release 3 licences" })).toBeEnabled();
  });

  it("confirms with exactly the ids it lists", async () => {
    const { onConfirm } = renderDialog();
    await userEvent.click(screen.getByRole("button", { name: "Release 3 licences" }));
    expect(onConfirm).toHaveBeenCalledWith(["a", "b", "c"]);
  });

  it("cancels without confirming, and cannot be pressed while the approval is on its way", async () => {
    const { onConfirm, onCancel } = renderDialog();
    await userEvent.click(within(screen.getByRole("dialog")).getByRole("button", { name: "Cancel" }));
    expect(onCancel).toHaveBeenCalled();
    expect(onConfirm).not.toHaveBeenCalled();
  });

  it("disables both buttons while busy", () => {
    renderDialog({ busy: true });
    expect(screen.getByRole("button", { name: "Cancel" })).toBeDisabled();
    expect(screen.getByRole("button", { name: "Release 3 licences" })).toBeDisabled();
  });

  it("is described by what it lists and says", () => {
    renderDialog();
    expect(screen.getByRole("dialog")).toHaveAccessibleDescription(/alex@example.com/);
  });

  it("reads right for a single release", () => {
    renderDialog({ releases: [releases[0]] });
    expect(screen.getByRole("dialog", { name: "Approve 1 release?" })).toBeVisible();
    expect(screen.getByRole("button", { name: "Release 1 licence" })).toBeVisible();
  });

  it("says when nothing is priced instead of a zero total", () => {
    renderDialog({ releases: [releases[2]] });
    expect(screen.queryByText(/Together/)).toBeNull();
  });
});
