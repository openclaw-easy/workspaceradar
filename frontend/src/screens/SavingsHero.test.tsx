/**
 * SavingsHero -- the dashboard's first screenful. It restates Reconciliation's total for the
 * admin's plan (CLAUDE.md §6 risk 1), keeps the estimate marker (Rule 3), and never turns a
 * missing figure into a zero.
 */
import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import type { SavingsDto } from "../api/types";
import { render, screen } from "../test/render";
import SavingsHero from "./SavingsHero";

const eur = (minorUnits: number) => ({ minorUnits, currency: "EUR" as const });

function savings(over: Partial<SavingsDto> = {}): SavingsDto {
  return {
    jobId: "job-1", status: "COMPLETE", snapshotDate: "2026-10-02", currency: "EUR",
    realisableNow: eur(12310), realisableAtRenewal: null, renewalDate: null, planType: "FLEXIBLE",
    dormantSeatCount: 10, unpricedDormantSeatCount: 0, suspendedDormantSeatCount: 0, unknownSeatCount: 2,
    activeSeatCount: 36, byProvenance: { LIST_PRICE_ESTIMATE: eur(10270), ADMIN_DECLARED: eur(2040) },
    degradedVerdictCount: 0, pricedAt: null, lastLoginMisleadingCount: 0,
    ...over,
  };
}

describe("SavingsHero", () => {
  it("leads with this month's figure on a Flexible plan, its yearly equivalent and the context tiles", () => {
    render(<SavingsHero savings={savings()} committedMonthly={eur(61690)} />);

    expect(screen.getByRole("heading", { name: "Releasable this month" })).toBeVisible();
    expect(screen.getByTestId("hero-figure")).toHaveTextContent("123.10 EUR");
    expect(screen.getByText("1,477.20 EUR")).toBeVisible();
    expect(screen.getByText("10 of 48")).toBeVisible();
    expect(screen.getByText("616.90 EUR")).toBeVisible();
    // 123.10 of 616.90 sits on idle seats.
    expect(screen.getByText("20%")).toBeVisible();
  });

  it("marks the figure as an estimate when list prices feed it", () => {
    render(<SavingsHero savings={savings()} committedMonthly={eur(61690)} />);

    expect(screen.getByTestId("hero-figure").querySelector('[data-provenance="estimated"]')).not.toBeNull();
  });

  it("does not mark a figure built only from declared rates", () => {
    render(<SavingsHero savings={savings({ byProvenance: { ADMIN_DECLARED: eur(12310) } })} committedMonthly={eur(61690)} />);

    expect(screen.getByTestId("hero-figure").querySelector('[data-provenance="estimated"]')).toBeNull();
  });

  it("on an annual plan shows the at-renewal figure under the renewal qualifier", () => {
    render(
      <SavingsHero
        savings={savings({ planType: "ANNUAL_COMMITMENT", realisableNow: null, realisableAtRenewal: eur(12310), renewalDate: "2099-03-31" })}
        committedMonthly={eur(61690)}
      />,
    );

    expect(screen.getByRole("heading", { name: /releasable at renewal \(31 march 2099\)/i })).toBeVisible();
    expect(screen.getByTestId("hero-figure")).toHaveTextContent("123.10 EUR");
  });

  it("qualifies this month's figure when no plan is declared, in Reconciliation's words", () => {
    render(<SavingsHero savings={savings({ planType: "UNKNOWN", realisableAtRenewal: eur(12310) })} committedMonthly={null} />);

    expect(screen.getByRole("heading", { name: "Releasable this month, if you're on the Flexible plan" })).toBeVisible();
    // No committed spend: no share, never a made-up one.
    expect(screen.getAllByText("—")).toHaveLength(2);
  });

  it("says why there is no figure when nothing could be priced -- never a zero", () => {
    render(<SavingsHero savings={savings({ realisableNow: null, byProvenance: {} })} committedMonthly={eur(61690)} />);

    expect(screen.getByText("10 idle seats")).toBeVisible();
    expect(screen.getByText(/couldn't price their licences/)).toBeVisible();
    expect(screen.queryByText(/0\.00/)).toBeNull();
  });

  it("celebrates a domain with nothing idle, naming the threshold, and still offers the report", () => {
    render(
      <SavingsHero
        savings={savings({ dormantSeatCount: 0, realisableNow: eur(0), byProvenance: {} })}
        committedMonthly={eur(61690)}
        thresholdDays={60}
        onReviewSeats={vi.fn()}
        reportHref="/api/v1/scans/job-1/report.pdf"
      />,
    );

    expect(screen.getByText("No idle licences")).toBeVisible();
    expect(screen.getByText(/no seat we could judge has been idle for 60 days/i)).toBeVisible();
    expect(screen.queryByRole("button", { name: /review idle seats/i })).toBeNull();
    expect(screen.getByRole("link", { name: /download report \(pdf\)/i })).toBeVisible();
  });

  it("opens the idle seats and links the report", async () => {
    const onReviewSeats = vi.fn();
    render(
      <SavingsHero savings={savings()} committedMonthly={eur(61690)} onReviewSeats={onReviewSeats} reportHref="/api/v1/scans/job-1/report.pdf" />,
    );

    await userEvent.click(screen.getByRole("button", { name: /review idle seats/i }));
    expect(onReviewSeats).toHaveBeenCalledOnce();
    expect(screen.getByRole("link", { name: /download report \(pdf\)/i })).toHaveAttribute("href", "/api/v1/scans/job-1/report.pdf");
  });
});
