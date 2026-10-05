/**
 * UnassignedSeatsCard -- licences paid for but assigned to no one. Honest about the plan: money
 * to drop at renewal on an annual plan, nothing on Flexible (no card), qualified with no plan.
 */
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { UnassignedSeatsDto } from "../api/types";
import { unassignedCopy } from "../lib/unassigned";
import { render, screen } from "../test/render";
import UnassignedSeatsCard from "./UnassignedSeatsCard";

const eur = (minorUnits: number) => ({ minorUnits, currency: "EUR" as const });

function dto(over: Partial<UnassignedSeatsDto> = {}): UnassignedSeatsDto {
  return {
    realisation: "AT_RENEWAL",
    renewalDate: "2027-03-31",
    unassignedSeats: 4,
    monthlyValue: eur(5440),
    unpricedSkuCount: 0,
    byProvenance: { LIST_PRICE_ESTIMATE: eur(5440) },
    lines: [
      { skuId: "1010020028", skuName: "Google Workspace Business Standard", committed: 30, assigned: 26, unassigned: 4, monthlyValue: eur(5440), provenance: "LIST_PRICE_ESTIMATE", moreAssignedThanDeclared: false },
    ],
    ...over,
  };
}

function mock(status: number, body?: unknown) {
  vi.mocked(fetch).mockImplementation(
    async () => new Response(body === undefined ? null : JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } }),
  );
}

describe("unassignedCopy", () => {
  it("on an annual plan names the seats, the licence and the renewal to drop them at", () => {
    const c = unassignedCopy(dto());
    expect(c.headline).toBe("54.40 EUR a month");
    expect(c.detail).toBe("4 seats you pay for are assigned to no one (4 Business Standard). Lower your licence count when you renew on 31 March 2027.");
    expect(c.needsPlan).toBe(false);
  });

  it("with no plan declared says when it applies and asks for the plan", () => {
    const c = unassignedCopy(dto({ realisation: "DEPENDS_ON_PLAN" }));
    expect(c.detail).toContain("On an annual plan you can drop them at renewal; on Flexible they already cost nothing.");
    expect(c.needsPlan).toBe(true);
  });

  it("without a price shows the seat count, never a zero", () => {
    const c = unassignedCopy(dto({ monthlyValue: null, byProvenance: {}, unpricedSkuCount: 1 }));
    expect(c.headline).toBe("4 seats unassigned");
    expect(c.detail).toContain("We couldn't price them.");
  });

  it("on Flexible says they cost nothing", () => {
    expect(unassignedCopy(dto({ realisation: "NOT_BILLED", monthlyValue: null })).detail).toContain("bills per user");
  });

  it("speaks in the singular for one seat", () => {
    const one = dto({ unassignedSeats: 1, renewalDate: null, lines: [{ ...dto().lines[0], committed: 27, unassigned: 1 }] });
    expect(unassignedCopy(one).detail).toBe(
      "1 seat you pay for is assigned to no one (1 Business Standard). Lower your licence count when you renew.",
    );
  });
});

describe("UnassignedSeatsCard", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));
  afterEach(() => vi.unstubAllGlobals());

  it("shows the figure, marked as an estimate, and leads to the seat counts", async () => {
    mock(200, dto());
    const onOpenSettings = vi.fn();
    render(<UnassignedSeatsCard onOpenSettings={onOpenSettings} />);

    expect(await screen.findByRole("heading", { name: "Paid but unassigned" })).toBeVisible();
    expect(screen.getByText("54.40 EUR a month").closest("[data-provenance]")).toHaveAttribute("data-provenance", "estimated");
    await userEvent.click(screen.getByRole("button", { name: "Check your seat counts" }));
    expect(onOpenSettings).toHaveBeenCalledOnce();
  });

  it("says when a declared count looks out of date", async () => {
    mock(200, dto({
      lines: [
        ...dto().lines,
        { skuId: "1010020025", skuName: "Google Workspace Business Plus", committed: 5, assigned: 7, unassigned: 0, monthlyValue: null, provenance: "LIST_PRICE_ESTIMATE", moreAssignedThanDeclared: true },
      ],
    }));
    render(<UnassignedSeatsCard />);

    expect(await screen.findByText(/more seats are assigned than you entered for Business Plus/i)).toBeVisible();
  });

  it.each([
    ["nothing is unassigned", dto({ unassignedSeats: 0, monthlyValue: null, lines: [] })],
    ["the plan is Flexible", dto({ realisation: "NOT_BILLED", monthlyValue: null })],
  ])("shows nothing when %s", async (_why, body) => {
    mock(200, body);
    const { container } = render(<UnassignedSeatsCard />);
    await vi.waitFor(() => expect(vi.mocked(fetch)).toHaveBeenCalled());
    await new Promise((r) => setTimeout(r, 0));
    expect(container).toBeEmptyDOMElement();
  });

  it("shows nothing when the figure can't be read", async () => {
    mock(500);
    const { container } = render(<UnassignedSeatsCard />);
    await vi.waitFor(() => expect(vi.mocked(fetch)).toHaveBeenCalled());
    expect(container).toBeEmptyDOMElement();
  });
});
