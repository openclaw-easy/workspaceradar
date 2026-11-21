import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { ScheduleOptionsDto } from "../api/types";
import { proposalDto } from "../test/agent";
import { jsonResponse } from "../test/billing";
import { fireEvent, render, screen, within } from "../test/render";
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

// Scheduled actions spec §6: one date for the whole list; the week before renewal only when every listed release meets §2.
describe("ApproveAllDialog with a date", () => {
  const OPTIONS: ScheduleOptionsDto = {
    today: "2026-11-21",
    earliest: "2026-11-22",
    latest: "2027-05-31",
    latestReason: "RENEWAL",
    beforeRenewal: "2027-05-25",
    zone: "Europe/Berlin",
    dueTime: "06:00",
  };
  const annual = [proposalDto({ id: "a", realisable: "AT_RENEWAL" }), proposalDto({ id: "b", primaryEmail: "sam@example.com", realisable: "AT_RENEWAL", monthlyMinor: 720 })];

  beforeEach(() => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL) => (String(input) === "/api/v1/agent/schedule-options" ? jsonResponse(200, OPTIONS) : new Response(null, { status: 404 }))),
    );
  });
  afterEach(() => vi.unstubAllGlobals());

  it("defaults to Now and sends exactly the ids, with no date", async () => {
    const { onConfirm } = renderDialog({ scheduling: true });
    await screen.findByRole("radio", { name: "On a date" });
    expect(screen.getByRole("radio", { name: "Now" })).toBeChecked();
    await userEvent.click(screen.getByRole("button", { name: "Release 3 licences" }));
    expect(onConfirm).toHaveBeenCalledWith(["a", "b", "c"]);
  });

  it("offers the week before renewal when every listed release is realisable at renewal, and says what that means", async () => {
    const { onConfirm } = renderDialog({ scheduling: true, releases: annual, planType: "ANNUAL_COMMITMENT", renewalDate: "2027-06-01" });
    await userEvent.click(await screen.findByRole("radio", { name: "The week before renewal (Tuesday 25 May 2027)" }));
    expect(screen.getByText(/^I'll release these 2 licences on Tuesday 25 May 2027 at 06:00 \(Europe\/Berlin\)\./)).toBeVisible();
    expect(screen.getByText("The seats are paid until 1 June 2027 either way. Lower your licence count for the renewal in the Admin console.")).toBeVisible();
    await userEvent.click(screen.getByRole("button", { name: "Schedule 2 releases" }));
    expect(onConfirm).toHaveBeenCalledWith(["a", "b"], "2027-05-25");
  });

  it("does not offer it when one listed release is not realisable at renewal", async () => {
    const mixed = [...annual, proposalDto({ id: "x", addOn: true, realisable: "UNKNOWN_PLAN" })];
    renderDialog({ scheduling: true, releases: mixed, planType: "ANNUAL_COMMITMENT", renewalDate: "2027-06-01" });
    await screen.findByRole("radio", { name: "On a date" });
    expect(screen.queryByRole("radio", { name: /The week before renewal/ })).toBeNull();
  });

  it("opens on the week before renewal when asked (the renewal planner), and sends nothing until it is offered", async () => {
    let answer: (r: Response) => void = () => {};
    vi.mocked(fetch).mockReturnValue(new Promise<Response>((resolve) => (answer = resolve)));
    renderDialog({ scheduling: true, releases: annual, planType: "ANNUAL_COMMITMENT", renewalDate: "2027-06-01", initialWhen: "beforeRenewal" });
    // While the dates load, the date it opens on is unknown: nothing can be confirmed.
    expect(screen.getByRole("button", { name: "Release 2 licences" })).toBeDisabled();
    answer(jsonResponse(200, OPTIONS));
    expect(await screen.findByRole("radio", { name: "The week before renewal (Tuesday 25 May 2027)" })).toBeChecked();
    expect(screen.getByRole("button", { name: "Schedule 2 releases" })).toBeEnabled();
  });

  it("opened on the week before renewal when it is not offered, chooses nothing rather than Now", async () => {
    vi.mocked(fetch).mockResolvedValue(jsonResponse(200, { ...OPTIONS, beforeRenewal: null }));
    const { onConfirm } = renderDialog({ scheduling: true, releases: annual, planType: "ANNUAL_COMMITMENT", initialWhen: "beforeRenewal" });
    await screen.findByRole("radio", { name: "On a date" });
    expect(screen.getByRole("radio", { name: "Now" })).not.toBeChecked();
    expect(screen.getByRole("button", { name: "Release 2 licences" })).toBeDisabled();
    expect(onConfirm).not.toHaveBeenCalled();
  });

  it("schedules all of them for a date of the admin's, saying what waiting costs on Flexible", async () => {
    const { onConfirm } = renderDialog({ scheduling: true });
    await userEvent.click(await screen.findByRole("radio", { name: "On a date" }));
    fireEvent.change(screen.getByLabelText("Date"), { target: { value: "2026-12-15" } });
    expect(screen.getByText("Until then the licences stay assigned and are billed as now (about 21.60 EUR a month).")).toBeVisible();
    await userEvent.click(screen.getByRole("button", { name: "Schedule 3 releases" }));
    expect(onConfirm).toHaveBeenCalledWith(["a", "b", "c"], "2026-12-15");
  });

// Review item 2: on an annual plan the Workspace seats are paid until renewal either way; only add-ons cost money while waiting.
describe("ApproveAllDialog, what waiting costs on an annual plan", () => {
  const OPTIONS = { today: "2026-11-21", earliest: "2026-11-22", latest: "2027-05-31", latestReason: "RENEWAL", beforeRenewal: null, zone: "Europe/Berlin", dueTime: "06:00" };
  beforeEach(() => vi.stubGlobal("fetch", vi.fn(async () => jsonResponse(200, OPTIONS))));
  afterEach(() => vi.unstubAllGlobals());

  async function pickDate() {
    await userEvent.click(await screen.findByRole("radio", { name: "On a date" }));
    fireEvent.change(screen.getByLabelText("Date"), { target: { value: "2026-12-15" } });
  }

  it("sums only the add-on lines", async () => {
    renderDialog({
      scheduling: true,
      planType: "ANNUAL_COMMITMENT",
      releases: [
        proposalDto({ id: "a", monthlyMinor: 1440, realisable: "AT_RENEWAL" }),
        proposalDto({ id: "x", addOn: true, skuName: "AppSheet", monthlyMinor: 1000, realisable: "UNKNOWN_PLAN" }),
      ],
    });
    await pickDate();
    expect(screen.getByText("Until then the licence stays assigned and may be billed as now (about 10.00 EUR a month).")).toBeVisible();
    expect(screen.queryByText(/24.40 EUR a month\)/)).toBeNull();
  });

  it("says nothing when no add-on is listed", async () => {
    renderDialog({ scheduling: true, planType: "ANNUAL_COMMITMENT", releases: [proposalDto({ id: "a", realisable: "AT_RENEWAL" }), proposalDto({ id: "b", realisable: "AT_RENEWAL" })] });
    await pickDate();
    expect(screen.getByText(/^I'll release these 2 licences on/)).toBeVisible();
    expect(screen.queryByText(/Until then the licence/)).toBeNull();
  });
});
});
