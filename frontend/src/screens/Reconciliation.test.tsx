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
import { render, screen } from "../test/render";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import Reconciliation from "./Reconciliation";
import type { SavingsDto } from "../api/types";
import { MEETINGS_ONLY_NOTE } from "../lib/copy";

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
  lastLoginMisleadingCount: 0,
};

const committedMonthly = { minorUnits: 533420, currency: "EUR" as const };

/** The figure on the row whose label matches `label` -- assertions about a null figure must name
 *  the row they are about, not just find some em dash somewhere on the statement. */
function valueOf(label: RegExp): string | undefined {
  const row = screen.getByText(label).closest("tr") as HTMLElement;
  return row.querySelector('[data-cell="value"]')?.textContent ?? undefined;
}

/** The value cell itself, which is where provenance attributes live. */
function valueCellOf(label: RegExp): HTMLElement {
  const row = screen.getByText(label).closest("tr") as HTMLElement;
  return row.querySelector('[data-cell="value"]') as HTMLElement;
}

describe("Reconciliation", () => {
  // B27: several renewal dates below are real calendar dates. Against the real clock, a test
  // written for a future renewal silently starts testing the "has passed" copy once that day
  // comes. Pinned for the whole file (the passed-renewal block below also pins it, explicitly).
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ["Date"] });
    vi.setSystemTime(new Date("2026-09-27T12:00:00Z"));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it("never renders a null savings figure as a zero amount", () => {
    render(
      <Reconciliation
        committedMonthly={committedMonthly}
        savings={{ ...baseSavings, realisableNow: null, realisableAtRenewal: null }}
        sessionCurrency="EUR"
      />,
    );
    expect(screen.queryByText(/\b0\.00\b/)).toBeNull();
    // Aimed at the row it is about: a bare `getByText("—")` would also be satisfied by a dash
    // in any other row (the unknown-seat and unpriced-seat lines each carry one too).
    expect(valueOf(/releasable this month/i)).toBe("—");
  });

  /** Audit: an all-Enterprise domain showed "Monthly licence spend 0.00" (unpriced is not free). */
  it("shows a dash for spend nothing could price, and names the seats a partial total leaves out", () => {
    const { unmount } = render(
      <Reconciliation committedMonthly={null} unpricedSeatCount={12} savings={null} sessionCurrency="EUR" />,
    );
    expect(valueOf(/monthly licence spend/i)).toBe("—");
    expect(screen.getByText("not including 12 seats with a licence we could not price")).toBeVisible();
    unmount();

    render(<Reconciliation committedMonthly={committedMonthly} unpricedSeatCount={0} savings={null} sessionCurrency="EUR" />);
    expect(screen.queryByText(/with a licence we could not price/)).toBeNull();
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
    expect(valueOf(/releasable this month/i)).toBe("—");
    expect(valueOf(/releasable at renewal/i)).toBe("—");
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

  describe("a renewal date that has already passed", () => {
    beforeEach(() => {
      vi.useFakeTimers({ toFake: ["Date"] });
      vi.setSystemTime(new Date("2026-09-27T12:00:00Z"));
    });

    afterEach(() => {
      vi.useRealTimers();
    });

    it("says the date has passed and where to update it, rather than promising savings at a renewal that is over", () => {
      render(
        <Reconciliation
          committedMonthly={committedMonthly}
          savings={{
            ...baseSavings,
            planType: "ANNUAL_COMMITMENT",
            realisableNow: null,
            realisableAtRenewal: { minorUnits: 91690, currency: "EUR" },
            renewalDate: "2026-03-01",
          }}
          sessionCurrency="EUR"
        />,
      );

      const label = screen.getByRole("rowheader", { name: /releasable at renewal/i });
      expect(label).toHaveTextContent(/1 March 2026/);
      expect(label).toHaveTextContent(/has passed/i);
      expect(label).toHaveTextContent(/settings/i);
      expect(label).not.toHaveTextContent(/^Releasable at renewal \(1 March 2026\)$/);
    });

    it("leaves a renewal date of today, or later, unqualified", () => {
      render(
        <Reconciliation
          committedMonthly={committedMonthly}
          savings={{ ...baseSavings, planType: "ANNUAL_COMMITMENT", realisableNow: null, renewalDate: "2026-09-27" }}
          sessionCurrency="EUR"
        />,
      );

      expect(screen.getByRole("rowheader", { name: /releasable at renewal/i })).toHaveTextContent(
        /^Releasable at renewal \(27 September 2026\), if you renew for fewer licences$/,
      );
    });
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
        onDeclarePlan={() => {}}
      />,
    );
    expect(screen.getByText(/this month/i)).toBeVisible();
    expect(screen.getByText(/at renewal/i)).toBeVisible();
    expect(screen.getByRole("button", { name: /tell us your plan/i })).toBeVisible();
  });

  it("qualifies the this-month figure when the plan is unknown -- never an unconditional promise", () => {
    // D1 (2026-09-27): a fresh install is UNKNOWN. An annual-commitment customer cannot release
    // a licence this month (CLAUDE.md §6 risk 1), so the figure says which plan it assumes.
    render(<Reconciliation committedMonthly={committedMonthly} savings={{ ...baseSavings, planType: "UNKNOWN" }} sessionCurrency="EUR" />);
    expect(screen.getByText("Releasable this month, if you're on the Flexible plan")).toBeVisible();
  });

  it("does not qualify the this-month figure once the plan is declared Flexible", () => {
    render(<Reconciliation committedMonthly={committedMonthly} savings={{ ...baseSavings, planType: "FLEXIBLE" }} sessionCurrency="EUR" />);
    expect(screen.getByText("Releasable this month")).toBeVisible();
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
    expect(thisMonthRow).toHaveAttribute("data-row", "total");
    expect(atRenewalRow).toHaveAttribute("data-row", "total");
    expect(thisMonthRow).not.toHaveAttribute("data-row", "sub");
    expect(atRenewalRow).not.toHaveAttribute("data-row", "sub");
  });

  it("fires onDeclarePlan when the invitation is activated -- it is a control, not a URL", async () => {
    // Final whole-branch review, critical 1. The previous test asserted only that a LINK with
    // this name existed; it never asserted where it went, and it went to `/settings/plan`, a
    // path mapped by nothing on either side of the wire. A fresh install has
    // `planType === "UNKNOWN"`, so that dead link was the first user's only call to action.
    const onDeclarePlan = vi.fn();
    const user = userEvent.setup();

    render(
      <Reconciliation
        committedMonthly={committedMonthly}
        savings={{ ...baseSavings, planType: "UNKNOWN" }}
        sessionCurrency="EUR"
        onDeclarePlan={onDeclarePlan}
      />,
    );

    const invite = screen.getByRole("button", { name: /tell us your plan/i });
    // Not an anchor: there is no router and therefore no URL it could honestly point at.
    expect(screen.queryByRole("link", { name: /tell us your plan/i })).toBeNull();
    expect(invite).not.toHaveAttribute("href");

    await user.click(invite);
    expect(onDeclarePlan).toHaveBeenCalledTimes(1);
  });

  it("renders no invitation at all when there is nowhere to send the admin", () => {
    // An inert invitation is the bug, not the fix: with no `onDeclarePlan` the sentence is not
    // rendered rather than rendered as a control that does nothing.
    render(
      <Reconciliation
        committedMonthly={committedMonthly}
        savings={{ ...baseSavings, planType: "UNKNOWN" }}
        sessionCurrency="EUR"
      />,
    );

    expect(screen.queryByRole("button", { name: /tell us your plan/i })).toBeNull();
    expect(screen.queryByRole("link", { name: /tell us your plan/i })).toBeNull();
    // The figures themselves are unaffected -- only the invitation is withheld.
    expect(screen.getByText(/releasable this month/i)).toBeVisible();
  });

  it("gives unjudged seats their own line instead of burying them in the denominator", () => {
    // Final whole-branch review, important 2. `totalSeats = dormant + active + unknown`, so a
    // tenant with 200 unjudged seats read "60 of 316" as 256 confirmed-active seats. The engine
    // honours "absence of data is UNKNOWN, never DORMANT" all the way through classification;
    // this is the one surface the admin actually reads.
    render(
      <Reconciliation
        committedMonthly={committedMonthly}
        savings={{ ...baseSavings, dormantSeatCount: 60, activeSeatCount: 56, unknownSeatCount: 200 }}
        sessionCurrency="EUR"
      />,
    );

    expect(screen.getByText(/dormant seats \(60 of 316\)/i)).toBeVisible();
    const unknownRow = screen.getByText(/200 seats we could not judge/i);
    expect(unknownRow).toBeVisible();
    expect(unknownRow).toHaveTextContent(/neither dormant nor active/i);
    // Counted, never priced -- an unjudged seat has no money of its own on this statement.
    expect(valueOf(/we could not judge/i)).toBe("—");
  });

  it("says, directly under the dormant row, that Meet and Calendar use alone isn't counted", () => {
    // The blind spot was only stated inside one seat's evidence drawer, while the headline count
    // is where an admin decides. Same shared string as the drawer's clause, so they cannot drift.
    render(<Reconciliation committedMonthly={committedMonthly} savings={baseSavings} sessionCurrency="EUR" />);

    const dormantRow = screen.getByText(/dormant seats \(60 of 316\)/i).closest("tr") as HTMLElement;
    const noteRow = screen.getByText(MEETINGS_ONLY_NOTE).closest("tr") as HTMLElement;
    expect(noteRow).toBeVisible();
    expect(dormantRow.nextElementSibling).toBe(noteRow);
    // A qualifier, not a figure: it carries no money of its own.
    expect(valueOf(/meet and calendar use alone/i)).toBe("—");
  });

  it("says nothing about unjudged seats when every seat was judged", () => {
    render(
      <Reconciliation
        committedMonthly={committedMonthly}
        savings={{ ...baseSavings, unknownSeatCount: 0 }}
        sessionCurrency="EUR"
      />,
    );
    expect(screen.queryByText(/could not judge/i)).toBeNull();
  });

  it("surfaces suspended dormant seats, whose licences are still in the dormant total", () => {
    // Final whole-branch review, important 3. `SavingsEngine` counts a suspended dormant seat
    // into the dormant money total (a suspended seat can still hold and bill a licence), and
    // `suspendedDormantSeatCount` was carried all the way to the wire and rendered nowhere --
    // which is exactly what makes a figure untraceable (CLAUDE.md rule 9).
    render(
      <Reconciliation
        committedMonthly={committedMonthly}
        savings={{ ...baseSavings, dormantSeatCount: 60, suspendedDormantSeatCount: 7 }}
        sessionCurrency="EUR"
      />,
    );

    const row = screen.getByText(/7 of these are suspended seats/i);
    expect(row).toBeVisible();
    expect(row).toHaveTextContent(/can still hold a licence/i);
  });

  it("says nothing about suspended seats when there are none", () => {
    render(
      <Reconciliation
        committedMonthly={committedMonthly}
        savings={{ ...baseSavings, suspendedDormantSeatCount: 0 }}
        sessionCurrency="EUR"
      />,
    );
    expect(screen.queryByText(/suspended/i)).toBeNull();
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
    expect(estimated).toHaveAttribute("data-provenance", "estimated");
    // The blind spot: this content lives in aria-description/title, not textContent -- read the
    // attributes directly rather than scanning rendered text for them. aria-description is ARIA
    // 1.3 and not reliably announced everywhere, so title (also a mouse tooltip) must carry the
    // same information, not just the attribute a screen reader might miss.
    expect(estimated.getAttribute("aria-description")).toMatch(/list price/i);
    expect(estimated.getAttribute("title")).toMatch(/list price/i);

    const declared = screen.getByText("450.00");
    expect(declared).not.toHaveAttribute("data-provenance");
    expect(declared.getAttribute("aria-description")).toBeNull();
    expect(declared.getAttribute("title")).toBeNull();
  });

  it("marks every total a list-price estimate contributes to as estimated, not only the sub-row (Rule 3)", () => {
    // The dormant total and both releasable figures are sums that include the list-price
    // amount. Showing the provenance on the sub-row alone let the headline figure -- the one an
    // admin actually quotes -- read as if it were measured.
    render(
      <Reconciliation
        committedMonthly={committedMonthly}
        savings={{ ...baseSavings, planType: "UNKNOWN", realisableAtRenewal: { minorUnits: 91690, currency: "EUR" } }}
        sessionCurrency="EUR"
      />,
    );

    for (const label of [/^dormant seats/i, /releasable this month/i, /releasable at renewal/i]) {
      const cell = valueCellOf(label);
      expect(cell).toHaveAttribute("data-provenance", "estimated");
      expect(cell.getAttribute("title")).toMatch(/list price/i);
      expect(cell.getAttribute("aria-description")).toMatch(/list price/i);
    }
    // Committed spend is what the tenant is billed, not a dormancy figure; it is not marked.
    expect(valueCellOf(/monthly licence spend/i)).not.toHaveAttribute("data-provenance");
  });

  it("leaves the totals unmarked when every priced seat is at a rate the admin declared", () => {
    render(
      <Reconciliation
        committedMonthly={committedMonthly}
        savings={{ ...baseSavings, byProvenance: { ADMIN_DECLARED: { minorUnits: 91690, currency: "EUR" } } }}
        sessionCurrency="EUR"
      />,
    );

    expect(valueCellOf(/^dormant seats/i)).not.toHaveAttribute("data-provenance");
    expect(valueCellOf(/releasable this month/i)).not.toHaveAttribute("data-provenance");
    expect(valueCellOf(/releasable this month/i).getAttribute("title")).toBeNull();
  });

  it("does not mark a dash as estimated -- there is no figure to qualify", () => {
    render(
      <Reconciliation
        committedMonthly={committedMonthly}
        savings={{ ...baseSavings, realisableNow: null }}
        sessionCurrency="EUR"
      />,
    );

    expect(valueCellOf(/releasable this month/i)).toHaveTextContent("—");
    expect(valueCellOf(/releasable this month/i)).not.toHaveAttribute("data-provenance");
  });

  it("explains the dotted underline in a visible legend, not only an attribute", () => {
    render(
      <Reconciliation committedMonthly={committedMonthly} savings={baseSavings} sessionCurrency="EUR" />,
    );
    expect(screen.getByText(/dotted underline/i)).toBeVisible();
  });

  it("says which plan's list price the estimate uses: a flexible tenant's own, with no understatement warning", () => {
    const { unmount } = render(
      <Reconciliation committedMonthly={committedMonthly} savings={baseSavings} sessionCurrency="EUR" />,
    );
    const flexible = screen.getByText(/dotted underline/i);
    expect(flexible).toHaveTextContent("Estimates use Google's Flexible-plan list price, which matches the plan you declared.");
    expect(flexible.textContent).not.toMatch(/higher than shown/);
    unmount();

    render(
      <Reconciliation
        committedMonthly={committedMonthly}
        savings={{ ...baseSavings, planType: "ANNUAL_COMMITMENT", renewalDate: "2027-03-31" }}
        sessionCurrency="EUR"
      />,
    );
    const legend = screen.getByText(/dotted underline/i);
    expect(legend).toHaveTextContent("which matches the plan you declared");
    expect(legend.textContent).not.toMatch(/overstate|higher/);
  });

  it("shows seats that could not be priced as a dash, not a zero, and names the count", () => {
    render(
      <Reconciliation
        committedMonthly={committedMonthly}
        savings={{ ...baseSavings, unpricedDormantSeatCount: 2 }}
        sessionCurrency="EUR"
      />,
    );
    expect(screen.getByText(/2 seats we could not fully price/i)).toBeVisible();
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

describe("the last-login accuracy note", () => {
  it("states how many seats a last-login tool would have got wrong", () => {
    render(
      <Reconciliation
        savings={{ ...baseSavings, lastLoginMisleadingCount: 4 }}
        committedMonthly={committedMonthly}
        sessionCurrency="EUR"
      />,
    );

    const note = screen.getByTestId("last-login-note");
    expect(note).toHaveTextContent(/4 seats are in use but have not signed in recently/i);
    // The consequence, not just the count -- this is the sentence that makes the number mean
    // something to an admin, and it is the part a competitor cannot copy without the data.
    expect(note).toHaveTextContent(/would have told you to reclaim them/i);
  });

  it("says nothing at all when no seat diverges", () => {
    render(
      <Reconciliation
        savings={{ ...baseSavings, lastLoginMisleadingCount: 0 }}
        committedMonthly={committedMonthly}
        sessionCurrency="EUR"
      />,
    );

    // "0 seats would have been wrong" reads as "this distinction does not matter", which is
    // the opposite of what a zero here means.
    expect(screen.queryByTestId("last-login-note")).toBeNull();
    expect(document.body.textContent).not.toMatch(/would have told you to reclaim/i);
  });

  it("reads as singular for exactly one seat", () => {
    render(
      <Reconciliation
        savings={{ ...baseSavings, lastLoginMisleadingCount: 1 }}
        committedMonthly={committedMonthly}
        sessionCurrency="EUR"
      />,
    );

    const note = screen.getByTestId("last-login-note");
    expect(note).toHaveTextContent(/1 seat is in use but has not signed in recently/i);
    expect(note).toHaveTextContent(/to reclaim it\./i);
    expect(note).not.toHaveTextContent(/seats are/i);
    expect(note).not.toHaveTextContent(/\bhave not\b/i);
  });

  it("is not dressed as an alert -- it is a fact about the domain, not a problem", () => {
    render(
      <Reconciliation
        savings={{ ...baseSavings, lastLoginMisleadingCount: 4 }}
        committedMonthly={committedMonthly}
        sessionCurrency="EUR"
      />,
    );

    const note = screen.getByTestId("last-login-note");
    expect(note.className).not.toMatch(/partial-note/);
    expect(note).not.toHaveAttribute("role", "alert");
  });
});

describe("the last-login note's drill-down", () => {
  it("offers to show the seats, and says which ones by calling back", async () => {
    const onShowMissedSeats = vi.fn();
    const user = userEvent.setup();
    render(
      <Reconciliation
        savings={{ ...baseSavings, lastLoginMisleadingCount: 4 }}
        committedMonthly={committedMonthly}
        sessionCurrency="EUR"
        onShowMissedSeats={onShowMissedSeats}
      />,
    );

    await user.click(screen.getByRole("button", { name: "Show these seats" }));
    expect(onShowMissedSeats).toHaveBeenCalledTimes(1);
  });

  it("uses the singular for one seat", () => {
    render(
      <Reconciliation
        savings={{ ...baseSavings, lastLoginMisleadingCount: 1 }}
        committedMonthly={committedMonthly}
        sessionCurrency="EUR"
        onShowMissedSeats={vi.fn()}
      />,
    );

    expect(screen.getByRole("button", { name: "Show this seat" })).toBeVisible();
  });

  it("renders the sentence but no dead button when nothing can handle the click", () => {
    render(
      <Reconciliation
        savings={{ ...baseSavings, lastLoginMisleadingCount: 4 }}
        committedMonthly={committedMonthly}
        sessionCurrency="EUR"
      />,
    );

    expect(screen.getByTestId("last-login-note")).toBeVisible();
    expect(screen.queryByRole("button", { name: /show th/i })).toBeNull();
  });
});
