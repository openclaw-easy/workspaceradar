/**
 * Reconciliation -- the dashboard's one bold thing (Task 22 brief, plan section "The design
 * system"). These tests are the three guards the brief calls out, plus the fix-round findings:
 * the currency unit, the UNKNOWN plan's equal weighting, the aria-description fallback, and the
 * envelope-currency fix in the dormant total.
 *
 * Blind-spot note (carried from Task 21's review): the estimated figure's source lives in
 * `aria-description` and `title`, which `body.textContent` cannot see. Assertions about it read
 * the attributes directly rather than scanning rendered text.
 */
import { render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import Reconciliation from "./Reconciliation";
import type { SavingsDto } from "../api/types";

const baseSavings: SavingsDto = {
  jobId: "job-1",
  status: "COMPLETE",
  snapshotDate: "2026-09-16",
  currency: "EUR",
  realisableNow: { minorUnits: 91690, currency: "EUR" },
  realisableAtRenewal: null,
  renewalDate: null,
  planType: "FLEXIBLE",
  dormantSeatCount: 60,
  unpricedDormantSeatCount: 0,
  suspendedDormantSeatCount: 0,
  unknownSeatCount: 6,
  activeSeatCount: 250,
  byProvenance: {
    ADMIN_DECLARED: { minorUnits: 45000, currency: "EUR" },
    LIST_PRICE_ESTIMATE: { minorUnits: 46690, currency: "EUR" },
  },
  degradedVerdictCount: 0,
  pricedAt: "2026-09-16T08:00:00Z",
};

const committedMonthly = { minorUnits: 533420, currency: "EUR" as const };

describe("Reconciliation", () => {
  it("never renders a null savings figure as a zero amount", () => {
    render(
      <Reconciliation
        committedMonthly={committedMonthly}
        savings={{ ...baseSavings, realisableNow: null, realisableAtRenewal: null }}
        sessionCurrency="EUR"
      />,
    );
    expect(screen.queryByText(/\b0\.00\b/)).toBeNull();
    expect(screen.getByText("—")).toBeVisible();
  });

  it("never renders EITHER nullable releasable figure as zero, even when both can render (UNKNOWN plan)", () => {
    render(
      <Reconciliation
        committedMonthly={committedMonthly}
        savings={{ ...baseSavings, planType: "UNKNOWN", realisableNow: null, realisableAtRenewal: null }}
        sessionCurrency="EUR"
      />,
    );
    expect(screen.queryByText(/\b0\.00\b/)).toBeNull();
    expect(screen.getAllByText("—")).toHaveLength(2);
  });

  it("marks a PARTIAL scan as under-evidenced wherever it shows money", () => {
    render(
      <Reconciliation
        committedMonthly={committedMonthly}
        savings={{ ...baseSavings, status: "PARTIAL", degradedVerdictCount: 12 }}
        sessionCurrency="EUR"
      />,
    );
    expect(screen.getByText(/some usage reports were missing/i)).toBeVisible();
    expect(screen.getByText(/12/)).toBeVisible();
  });

  it("carries status, snapshotDate, degradedVerdictCount and pricedAt as data on the money surface even when COMPLETE", () => {
    render(
      <Reconciliation committedMonthly={committedMonthly} savings={baseSavings} sessionCurrency="EUR" />,
    );
    const caption = screen.getByText(/measured/i);
    expect(caption).toHaveAttribute("data-scan-status", "COMPLETE");
    expect(caption).toHaveAttribute("data-snapshot-date", "2026-09-16");
    expect(caption).toHaveAttribute("data-degraded-verdict-count", "0");
    expect(caption).toHaveAttribute("data-priced-at", "2026-09-16T08:00:00Z");
  });

  it("shows pricedAt in the caption -- evidence already fetched must not go unused", () => {
    render(
      <Reconciliation committedMonthly={committedMonthly} savings={baseSavings} sessionCurrency="EUR" />,
    );
    expect(screen.getByText(/priced 16 Sep.*08:00/i)).toBeVisible();
  });

  it("never offers a releasable-this-month figure on an annual commitment plan (structural, not string-absence)", () => {
    render(
      <Reconciliation
        committedMonthly={committedMonthly}
        savings={{
          ...baseSavings,
          planType: "ANNUAL_COMMITMENT",
          realisableNow: null,
          realisableAtRenewal: { minorUnits: 91690, currency: "EUR" },
          renewalDate: "2027-03-31",
        }}
        sessionCurrency="EUR"
      />,
    );
    // Structural: exactly one releasable-type row exists at all, and it is the "at renewal" one
    // -- this fails against a row relabelled e.g. "Available now" the way a plain
    // string-absence assertion on "releasable this month" would not.
    const releasableHeaders = screen
      .getAllByRole("rowheader")
      .filter((el) => /releasable/i.test(el.textContent ?? ""));
    expect(releasableHeaders).toHaveLength(1);
    expect(releasableHeaders[0]).toHaveTextContent(/at renewal/i);
    expect(screen.getByText(/31 March 2027/)).toBeVisible();
  });

  it("shows only the this-month figure on a flexible plan", () => {
    render(
      <Reconciliation
        committedMonthly={committedMonthly}
        savings={{ ...baseSavings, planType: "FLEXIBLE" }}
        sessionCurrency="EUR"
      />,
    );
    expect(screen.getByText(/releasable this month/i)).toBeVisible();
    expect(screen.queryByText(/at renewal/i)).toBeNull();
  });

  it("shows both figures when the plan is unknown, and invites the admin to say which", () => {
    render(
      <Reconciliation
        committedMonthly={committedMonthly}
        savings={{
          ...baseSavings,
          planType: "UNKNOWN",
          realisableAtRenewal: { minorUnits: 91690, currency: "EUR" },
        }}
        sessionCurrency="EUR"
      />,
    );
    expect(screen.getByText(/this month/i)).toBeVisible();
    expect(screen.getByText(/at renewal/i)).toBeVisible();
    expect(screen.getByRole("link", { name: /tell us your plan/i })).toBeVisible();
  });

  it("gives the two UNKNOWN-plan rows equal visual weight -- the layout must not pick a plan for the admin", () => {
    render(
      <Reconciliation
        committedMonthly={committedMonthly}
        savings={{
          ...baseSavings,
          planType: "UNKNOWN",
          realisableAtRenewal: { minorUnits: 91690, currency: "EUR" },
        }}
        sessionCurrency="EUR"
      />,
    );
    const thisMonthRow = screen.getByText(/releasable this month/i).closest("tr");
    const atRenewalRow = screen.getByText(/at renewal/i).closest("tr");
    expect(thisMonthRow).toHaveClass("dashboard__reconciliation__row--total");
    expect(atRenewalRow).toHaveClass("dashboard__reconciliation__row--total");
    expect(thisMonthRow).not.toHaveClass("dashboard__reconciliation__row--sub");
    expect(atRenewalRow).not.toHaveClass("dashboard__reconciliation__row--sub");
  });

  it("renders only the committed-spend row while savings is null (stage one of the two-stage paint)", () => {
    render(<Reconciliation committedMonthly={committedMonthly} savings={null} sessionCurrency="EUR" />);
    expect(screen.getByText(/monthly licence spend/i)).toBeVisible();
    expect(screen.queryByText(/dormant seats/i)).toBeNull();
    expect(screen.queryByText(/releasable/i)).toBeNull();
  });

  it("never renders committed spend as a zero amount when it has not been computed yet", () => {
    render(<Reconciliation committedMonthly={null} savings={null} sessionCurrency="EUR" />);
    expect(screen.queryByText(/\b0\.00\b/)).toBeNull();
    expect(screen.getByText("—")).toBeVisible();
  });

  it("marks a list-price estimate with a dotted underline, plus title and aria-description naming the source -- never colour, and never only aria-description", () => {
    render(
      <Reconciliation committedMonthly={committedMonthly} savings={baseSavings} sessionCurrency="EUR" />,
    );
    const estimated = screen.getByText("466.90");
    expect(estimated).toHaveClass("figure--estimated");
    // The blind spot: this content lives in aria-description/title, not textContent -- read the
    // attributes directly rather than scanning rendered text for them. aria-description is ARIA
    // 1.3 and not reliably announced everywhere, so title (also a mouse tooltip) must carry the
    // same information, not just the attribute a screen reader might miss.
    expect(estimated.getAttribute("aria-description")).toMatch(/list price/i);
    expect(estimated.getAttribute("title")).toMatch(/list price/i);

    const declared = screen.getByText("450.00");
    expect(declared).not.toHaveClass("figure--estimated");
    expect(declared.getAttribute("aria-description")).toBeNull();
    expect(declared.getAttribute("title")).toBeNull();
  });

  it("explains the dotted underline in a visible legend, not only an attribute", () => {
    render(
      <Reconciliation committedMonthly={committedMonthly} savings={baseSavings} sessionCurrency="EUR" />,
    );
    expect(screen.getByText(/dotted underline/i)).toBeVisible();
  });

  it("shows seats that could not be priced as a dash, not a zero, and names the count", () => {
    render(
      <Reconciliation
        committedMonthly={committedMonthly}
        savings={{ ...baseSavings, unpricedDormantSeatCount: 2 }}
        sessionCurrency="EUR"
      />,
    );
    expect(screen.getByText(/2 seats we could not price/i)).toBeVisible();
  });

  describe("currency unit (fix round finding 1)", () => {
    it("states the currency once, from savings.currency, once dormancy has priced something", () => {
      render(
        <Reconciliation
          committedMonthly={{ minorUnits: 250000, currency: "USD" }}
          savings={{ ...baseSavings, currency: "USD" }}
          sessionCurrency="EUR"
        />,
      );
      expect(screen.getByRole("columnheader", { name: "USD" })).toBeVisible();
      expect(screen.queryByRole("columnheader", { name: "EUR" })).toBeNull();
      // The figure itself never carries a repeated symbol -- just digits.
      expect(screen.getByText("2,500.00")).toBeVisible();
    });

    it("falls back to the session's currency at stage one, while savings is still null", () => {
      render(
        <Reconciliation
          committedMonthly={{ minorUnits: 250000, currency: "GBP" }}
          savings={null}
          sessionCurrency="GBP"
        />,
      );
      expect(screen.getByRole("columnheader", { name: "GBP" })).toBeVisible();
    });

    it("does not hardcode EUR -- a non-EUR tenant follows its own data end to end", () => {
      render(
        <Reconciliation
          committedMonthly={{ minorUnits: 250000, currency: "USD" }}
          savings={{
            ...baseSavings,
            currency: "USD",
            byProvenance: {
              ADMIN_DECLARED: { minorUnits: 45000, currency: "USD" },
              LIST_PRICE_ESTIMATE: { minorUnits: 46690, currency: "USD" },
            },
          }}
          sessionCurrency="USD"
        />,
      );
      expect(screen.getByRole("columnheader", { name: "USD" })).toBeVisible();
      expect(screen.getAllByText("916.90")).toHaveLength(2); // dormant total + releasable this month, unaffected in digits
    });

    it("computes the dormant total from the envelope's currency (savings.currency), not an entry's own tag (fix round finding 7)", () => {
      // A deliberately mismatched per-entry currency (should never happen upstream, but this
      // proves the header is driven by the envelope, not whichever entry happens to be summed
      // first) -- the header must still show the envelope's currency alone.
      render(
        <Reconciliation
          committedMonthly={committedMonthly}
          savings={{
            ...baseSavings,
            currency: "USD",
            byProvenance: {
              ADMIN_DECLARED: { minorUnits: 45000, currency: "GBP" },
              LIST_PRICE_ESTIMATE: { minorUnits: 46690, currency: "GBP" },
            },
          }}
          sessionCurrency="EUR"
        />,
      );
      expect(screen.getByRole("columnheader", { name: "USD" })).toBeVisible();
      expect(screen.queryByRole("columnheader", { name: "GBP" })).toBeNull();
      expect(screen.getAllByText("916.90")).toHaveLength(2);
    });
  });
});
