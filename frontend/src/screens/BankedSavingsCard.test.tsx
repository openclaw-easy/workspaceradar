/**
 * BankedSavingsCard -- "Saved with WorkspaceRadar" on the dashboard. The wording must follow the
 * declared plan (CLAUDE.md §6 risk 1): money saved on Flexible, from the renewal on an annual plan,
 * and no claim at all without a plan. Figures come from the backend only (Rule 9).
 */
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { BankedSavingsDto, HistoryDto, ReleasedSummaryDto } from "../api/types";
import { render, screen } from "../test/render";
import { bankedCopy } from "../lib/banked";
import BankedSavingsCard from "./BankedSavingsCard";

const eur = (minorUnits: number) => ({ minorUnits, currency: "EUR" as const });

function released(banked: Partial<BankedSavingsDto> = {}, over: Partial<ReleasedSummaryDto> = {}): ReleasedSummaryDto {
  return {
    since: "2026-08-01T08:00:00Z",
    count: 2,
    monthlyValue: eur(2720),
    unpricedCount: 0,
    byProvenance: {},
    items: [],
    banked: {
      realisation: "NOW",
      monthlyValue: eur(2720),
      accruedToDate: eur(5440),
      countingFrom: "2026-08-01",
      nextEffectiveOn: null,
      ...banked,
    },
    ...over,
  };
}

function history(r: ReleasedSummaryDto): HistoryDto {
  return {
    monitoringEnabled: true, intervalDays: 7, nextScanDueAfter: null, scans: [], finishedScanCount: 2,
    latestChange: null, released: r, neverUsedLicenceCount: 0,
  };
}

function mockHistory(status: number, body?: unknown) {
  vi.mocked(fetch).mockResolvedValue(new Response(body === undefined ? null : JSON.stringify(body), {
    status, headers: { "Content-Type": "application/json" },
  }));
}

describe("bankedCopy", () => {
  it("reads as money saved on a flexible plan, with the estimate so far", () => {
    const c = bankedCopy(released());
    expect(c.headline).toBe("27.20 EUR a month");
    expect(c.detail).toBe("2 licences released since 1 August 2026. About 54.40 EUR saved so far (estimated by day).");
    expect(c.needsPlan).toBe(false);
  });

  it("leaves out the so-far sentence while nothing has accrued yet", () => {
    expect(bankedCopy(released({ accruedToDate: eur(0) })).detail).not.toContain("so far");
  });

  it("on an annual plan names the renewal it waits for", () => {
    const c = bankedCopy(released({ realisation: "AT_RENEWAL", accruedToDate: eur(0), countingFrom: null, nextEffectiveOn: "2027-03-01" }));
    expect(c.detail).toContain("comes off the bill from your renewal on 1 March 2027, if you renew for fewer licences.");
    expect(c.detail).not.toContain("so far");
  });

  it("on an annual plan with no renewal date says 'next renewal'", () => {
    const c = bankedCopy(released({ realisation: "AT_RENEWAL", accruedToDate: null, countingFrom: null }));
    expect(c.detail).toContain("from your next renewal, if you renew for fewer licences.");
  });

  it("without a declared plan claims nothing saved and asks for the plan", () => {
    const c = bankedCopy(released({ realisation: "DEPENDS_ON_PLAN", accruedToDate: null, countingFrom: null }));
    expect(c.detail).toContain("depends on your plan");
    expect(c.detail).toContain("on an annual plan from your renewal, if you renew for fewer licences.");
    expect(c.detail).not.toContain("so far");
    expect(c.needsPlan).toBe(true);
  });

  it("counts unpriced releases without valuing them", () => {
    expect(bankedCopy(released({}, { count: 3, unpricedCount: 1 })).detail).toContain("3 licences released since 1 August 2026 (1 licence not priced)");
  });

  it("shows no figure when none could be priced -- never a zero", () => {
    const c = bankedCopy(released({ monthlyValue: null, accruedToDate: null }, { count: 1, unpricedCount: 1, monthlyValue: null }));
    expect(c.headline).toBe("1 licence released");
    expect(c.detail).toContain("couldn't price it");
    expect(c.headline).not.toMatch(/0\.00/);
  });
});

describe("BankedSavingsCard", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));
  afterEach(() => vi.unstubAllGlobals());

  it("shows the saved figure and opens History", async () => {
    mockHistory(200, history(released()));
    const onOpenHistory = vi.fn();
    render(<BankedSavingsCard onOpenHistory={onOpenHistory} />);

    expect(await screen.findByText("27.20 EUR a month")).toBeVisible();
    expect(screen.getByRole("heading", { name: "Saved with WorkspaceRadar" })).toBeVisible();
    await userEvent.click(screen.getByRole("button", { name: "See what was released" }));
    expect(onOpenHistory).toHaveBeenCalledOnce();
  });

  it("offers to declare the plan when the saving depends on it", async () => {
    mockHistory(200, history(released({ realisation: "DEPENDS_ON_PLAN", accruedToDate: null })));
    const onDeclarePlan = vi.fn();
    render(<BankedSavingsCard onDeclarePlan={onDeclarePlan} />);

    await userEvent.click(await screen.findByRole("button", { name: "Declare your plan" }));
    expect(onDeclarePlan).toHaveBeenCalledOnce();
  });

  it("says plainly that nothing has been released yet", async () => {
    mockHistory(200, history(released({ monthlyValue: null, accruedToDate: null, countingFrom: null }, { count: 0, monthlyValue: null, since: null })));
    render(<BankedSavingsCard />);

    expect(await screen.findByText(/No licences released yet/)).toBeVisible();
    expect(screen.queryByText(/EUR/)).toBeNull();
  });

  it("asks for a review once something was saved: G2 first, the Marketplace only for domains that installed from it", async () => {
    mockHistory(200, history(released()));
    render(<BankedSavingsCard />);

    await screen.findByText("27.20 EUR a month");
    const g2 = screen.getByRole("link", { name: "review it on G2" });
    expect(g2).toHaveAttribute("href", "https://www.g2.com/products/workspaceradar/reviews");
    expect(g2).toHaveAttribute("target", "_blank");
    expect(screen.getByRole("link", { name: "Google Workspace Marketplace" })).toHaveAttribute(
      "href",
      "https://workspace.google.com/marketplace/app/workspaceradar/914438602226",
    );
    expect(document.querySelector("[data-review-ask]")).toHaveTextContent("if your domain installed it from there.");
  });

  it("asks for no review while nothing is released, or while no plan says the release saved anything", async () => {
    mockHistory(200, history(released({ monthlyValue: null, accruedToDate: null, countingFrom: null }, { count: 0, monthlyValue: null, since: null })));
    const { unmount } = render(<BankedSavingsCard />);
    await screen.findByText(/No licences released yet/);
    expect(screen.queryByRole("link", { name: "review it on G2" })).toBeNull();
    unmount();

    mockHistory(200, history(released({ realisation: "DEPENDS_ON_PLAN", accruedToDate: null })));
    render(<BankedSavingsCard onDeclarePlan={() => {}} />);
    await screen.findByRole("button", { name: "Declare your plan" });
    expect(screen.queryByRole("link", { name: "review it on G2" })).toBeNull();
  });

  it("hides itself when history can't be read", async () => {
    mockHistory(500);
    const { container } = render(<BankedSavingsCard />);

    await vi.waitFor(() => expect(container).toBeEmptyDOMElement());
  });
});
