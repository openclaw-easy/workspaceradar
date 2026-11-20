import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { RenewalPlanDto, RenewalSeatDto } from "../api/types";
import { act, render, screen, within } from "../test/render";
import { ESTIMATE_SOURCE } from "../lib/copy";
import RenewalPlan from "./RenewalPlan";
import { billingDto, WithBilling } from "../test/billing";

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
}

function seat(n: number, overrides: Partial<RenewalSeatDto> = {}): RenewalSeatDto {
  return {
    seatId: `s${n}`,
    primaryEmail: `person${n}@example.com`,
    skuIds: ["1010020027"],
    monthlyAtRenewal: { minorUnits: 1380, currency: "EUR" },
    provenance: "LIST_PRICE_ESTIMATE",
    unpricedLicenceCount: 0,
    confidence: "HIGH",
    daysInactive: 120,
    suspended: false,
    ...overrides,
  };
}

function plan(overrides: Partial<RenewalPlanDto> = {}): RenewalPlanDto {
  return {
    jobId: "job-1",
    status: "COMPLETE",
    state: "READY",
    renewalDate: "2027-01-01",
    daysToRenewal: 98,
    atRenewalTotal: { minorUnits: 4960, currency: "EUR" },
    seats: [
      seat(1, { monthlyAtRenewal: { minorUnits: 2200, currency: "EUR" }, skuIds: ["1010020020"] }),
      seat(2, { confidence: "DEGRADED", suspended: true }),
      seat(3, { unpricedLicenceCount: 1 }),
      seat(4, { monthlyAtRenewal: null, provenance: null, unpricedLicenceCount: 1, daysInactive: null }),
    ],
    listPriceOnAnnualPlan: true,
    atRiskBeforeRenewal: null,
    ...overrides,
  };
}

async function renderWith(response: Response, onDeclarePlan?: () => void) {
  vi.mocked(fetch).mockResolvedValueOnce(response);
  await act(async () => {
    render(<RenewalPlan jobId="job-1" onDeclarePlan={onDeclarePlan} />);
  });
}

function rows(): HTMLElement[] {
  return within(screen.getByRole("table", { name: "Renewal plan" })).getAllByRole("row").slice(1);
}

describe("RenewalPlan", () => {
  beforeEach(() => {
    vi.stubGlobal("fetch", vi.fn());
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("brings a READY plan into view for #renewal-plan, and keeps its hooks in order while it loads (spec 2026-11-20 §2.4)", async () => {
    const original = Element.prototype.scrollIntoView;
    const scroll = vi.fn();
    Element.prototype.scrollIntoView = scroll;
    window.history.replaceState(null, "", "/people#renewal-plan");
    try {
      vi.mocked(fetch).mockImplementation(async (input) =>
        String(input) === "/api/v1/scans/job-1/renewal-plan" ? jsonResponse(200, plan()) : new Response(null, { status: 404 }),
      );
      await act(async () => {
        render(<RenewalPlan jobId="job-1" />);
      });
      expect(scroll).toHaveBeenCalledTimes(1);
      expect(scroll.mock.contexts[0]).toBe(document.getElementById("renewal-plan"));
    } finally {
      Element.prototype.scrollIntoView = original;
      window.history.replaceState(null, "", "/");
    }
  });

  it("shows the renewal, the at-renewal total, and the seats in the server's order", async () => {
    await renderWith(jsonResponse(200, plan()));
    expect(vi.mocked(fetch).mock.calls[0][0]).toBe("/api/v1/scans/job-1/renewal-plan");
    expect(screen.getByRole("heading", { name: "Renewal plan" })).toBeVisible();
    expect(screen.getByText(/renews on 1 january 2027, in 98 days/i)).toBeVisible();
    expect(screen.getByText("49.60 EUR a month")).toBeVisible();
    expect(screen.getByText(/releasable at renewal if you renew for fewer licences, across/i)).toBeVisible();
    expect(screen.getByRole("columnheader", { name: "Saves if you renew for fewer" })).toBeVisible();
    expect(rows().map((r) => within(r).getByRole("rowheader").textContent)).toEqual([
      "person1@example.com",
      "person2@example.comSuspended",
      "person3@example.com",
      "person4@example.com",
    ]);
  });

  it("marks list-price figures as estimated, per seat and on the total they feed (Rule 3)", async () => {
    await renderWith(
      jsonResponse(
        200,
        plan({
          seats: [
            seat(1, { monthlyAtRenewal: { minorUnits: 2200, currency: "EUR" }, provenance: "ADMIN_DECLARED" }),
            seat(2),
          ],
          atRenewalTotal: { minorUnits: 3580, currency: "EUR" },
        }),
      ),
    );

    const estimated = screen.getByText("13.80 EUR");
    expect(estimated).toHaveAttribute("data-provenance", "estimated");
    expect(estimated.getAttribute("title")).toMatch(/list price/i);
    expect(estimated.getAttribute("aria-description")).toMatch(/list price/i);

    const declared = screen.getByText("22.00 EUR");
    expect(declared).not.toHaveAttribute("data-provenance");
    expect(declared.getAttribute("title")).toBeNull();

    // The total includes the estimated seat, so it is an estimate too.
    const total = screen.getByText("35.80 EUR a month");
    expect(total).toHaveAttribute("data-provenance", "estimated");
    expect(total.getAttribute("aria-description")).toMatch(/list price/i);
  });

  it("leaves the total unmarked when every priced seat is at a declared rate", async () => {
    await renderWith(
      jsonResponse(
        200,
        plan({
          seats: [seat(1, { provenance: "ADMIN_DECLARED" })],
          atRenewalTotal: { minorUnits: 1380, currency: "EUR" },
          listPriceOnAnnualPlan: false,
        }),
      ),
    );

    expect(screen.getByText("13.80 EUR a month")).not.toHaveAttribute("data-provenance");
  });

  it("shows each seat's evidence and never shows a missing price as zero", async () => {
    await renderWith(jsonResponse(200, plan()));
    const [first, second, third, fourth] = rows();
    expect(within(first).getByText("22.00 EUR")).toBeVisible();
    expect(within(first).getByText("Complete")).toBeVisible();
    expect(within(second).getByText("Some reports missing")).toBeVisible();
    expect(within(third).getByText("+ 1 unpriced")).toBeVisible();
    expect(within(fourth).getByText("No price")).toBeVisible();
    expect(within(fourth).queryByText(/0\.00/)).toBeNull();
  });

  it("says list prices are annual-commitment rates that match the plan, only when list prices are used", async () => {
    await renderWith(jsonResponse(200, plan()));
    const note = screen.getByText(/annual-commitment list price/i);
    expect(note).toBeVisible();
    expect(note).toHaveTextContent(/matches the plan you declared/);
    // The seeded prices ARE annual rates: an annual tenant is never told they overstate.
    expect(note.textContent).not.toMatch(/overstate|flexible/i);
  });

  it("drops the list-price warning when every price is declared", async () => {
    await renderWith(jsonResponse(200, plan({ listPriceOnAnnualPlan: false })));
    expect(screen.queryByText(/annual-commitment list price/i)).toBeNull();
  });

  it("offers the whole plan as a CSV", async () => {
    await renderWith(jsonResponse(200, plan()));
    expect(screen.getByRole("link", { name: /download plan/i })).toHaveAttribute(
      "href",
      "/api/v1/scans/job-1/renewal-plan.csv",
    );
  });

  it("shows the top 10 first, and all of them on request", async () => {
    const many = Array.from({ length: 12 }, (_, i) => seat(i + 1));
    await renderWith(jsonResponse(200, plan({ seats: many })));
    expect(rows()).toHaveLength(10);
    await userEvent.setup().click(screen.getByRole("button", { name: "Show all 12" }));
    expect(rows()).toHaveLength(12);
    await userEvent.setup().click(screen.getByRole("button", { name: "Show the top 10" }));
    expect(rows()).toHaveLength(10);
  });

  it("says when there is nothing to release", async () => {
    await renderWith(jsonResponse(200, plan({ seats: [], atRenewalTotal: null })));
    expect(screen.getByText(/nothing to release at renewal/i)).toBeVisible();
    expect(screen.queryByRole("link", { name: /download plan/i })).toBeNull();
  });

  it("says when no dormant seat is priced, without a figure", async () => {
    await renderWith(jsonResponse(200, plan({ atRenewalTotal: null })));
    expect(screen.getByText("4 dormant seats, but none of their licences have a price yet.")).toBeVisible();
  });

  it("says it in the singular when the one dormant seat is unpriced", async () => {
    await renderWith(jsonResponse(200, plan({ atRenewalTotal: null, seats: [seat(1, { monthlyAtRenewal: null, provenance: null })] })));
    expect(screen.getByText("1 dormant seat, but none of its licences has a price yet.")).toBeVisible();
  });

  it("asks for a renewal date instead of guessing one", async () => {
    const onDeclarePlan = vi.fn();
    await renderWith(jsonResponse(200, plan({ state: "NEEDS_RENEWAL_DATE", renewalDate: null, seats: [] })), onDeclarePlan);
    expect(screen.getByText(/add your renewal date/i)).toBeVisible();
    expect(screen.queryByRole("table")).toBeNull();
    await userEvent.setup().click(screen.getByRole("button", { name: "Add renewal date" }));
    expect(onDeclarePlan).toHaveBeenCalledOnce();
  });

  it("asks for the next date when the declared one has passed", async () => {
    await renderWith(jsonResponse(200, plan({ state: "RENEWAL_PASSED", renewalDate: "2026-09-01", seats: [] })), vi.fn());
    expect(screen.getByText(/the renewal date you gave \(1 september 2026\) has passed/i)).toBeVisible();
    expect(screen.getByRole("button", { name: "Add renewal date" })).toBeVisible();
  });

  it("renders nothing for a tenant who is not on an annual plan", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(200, plan({ state: "NOT_ANNUAL", seats: [] })));
    let container!: HTMLElement;
    await act(async () => {
      container = render(<RenewalPlan jobId="job-1" />).container;
    });
    expect(container).toBeEmptyDOMElement();
  });

  it("reports a failed load", async () => {
    await renderWith(jsonResponse(500, {}));
    expect(screen.getByText(/couldn't load the renewal plan/i)).toBeVisible();
  });

  it("says today when the renewal is today", async () => {
    await renderWith(jsonResponse(200, plan({ daysToRenewal: 0 })));
    expect(screen.getByText(/renews on 1 january 2027, today/i)).toBeVisible();
  });

  it("shows seats projected to go unused before renewal as their own group, excluded from the total (Task 11)", async () => {
    await renderWith(
      jsonResponse(
        200,
        plan({
          atRiskBeforeRenewal: {
            seatCount: 2,
            monthlyTotal: { minorUnits: 5060, currency: "EUR" },
            unpricedLicenceCount: 0,
            seats: [
              { seatId: "r1", primaryEmail: "risky1@example.com", projectedDormantOn: "2026-12-01", monthly: { minorUnits: 2530, currency: "EUR" } },
              { seatId: "r2", primaryEmail: "risky2@example.com", projectedDormantOn: "2026-12-15", monthly: { minorUnits: 2530, currency: "EUR" } },
            ],
            provenance: "ADMIN_DECLARED",
          },
        }),
      ),
    );

    expect(screen.getByRole("heading", { name: "Likely unused by renewal" })).toBeVisible();
    expect(screen.getByText(/not included in the releasable total/i)).toBeVisible();
    expect(screen.getByText(/2 seats are projected to go unused before your renewal/i)).toBeVisible();
    const sentence = screen.getByText(/2 seats are projected to go unused before your renewal/i);
    expect(sentence).toHaveTextContent("(50.60 EUR a month).");
    expect(within(sentence).getByText("50.60 EUR")).not.toHaveAttribute("data-provenance");
    expect(screen.getByText(/risky1@example\.com — projected 1 Dec/)).toBeVisible();
    expect(screen.getByText(/risky2@example\.com — projected 15 Dec/)).toBeVisible();
  });

  it("never shows a false zero when no at-risk seat has a price yet, and says 1 seat in the singular", async () => {
    await renderWith(
      jsonResponse(
        200,
        plan({
          atRiskBeforeRenewal: {
            seatCount: 1,
            monthlyTotal: null,
            unpricedLicenceCount: 1,
            seats: [{ seatId: "r1", primaryEmail: "risky1@example.com", projectedDormantOn: "2026-12-01", monthly: null }],
            provenance: null,
          },
        }),
      ),
    );

    expect(
      screen.getByText(/1 seat is projected to go unused before your renewal, and none of its licences has a price yet\./),
    ).toBeVisible();
    expect(screen.queryByText(/0\.00/)).toBeNull();
    expect(screen.queryByText(/seats are projected/)).toBeNull();
  });

  it("says it in the plural when several at-risk seats are unpriced", async () => {
    await renderWith(
      jsonResponse(
        200,
        plan({
          atRiskBeforeRenewal: {
            seatCount: 3,
            monthlyTotal: null,
            unpricedLicenceCount: 3,
            seats: [1, 2, 3].map((i) => ({
              seatId: `r${i}`, primaryEmail: `risky${i}@example.com`, projectedDormantOn: "2026-12-01", monthly: null,
            })),
            provenance: null,
          },
        }),
      ),
    );

    expect(
      screen.getByText(/3 seats are projected to go unused before your renewal, and none of their licences have a price yet\./),
    ).toBeVisible();
  });

  it("marks a list-price at-risk total as estimated, with the annual-plan note, and counts the unpriced licences (Rule 3)", async () => {
    await renderWith(
      jsonResponse(
        200,
        plan({
          seats: [],
          atRenewalTotal: null,
          listPriceOnAnnualPlan: false,
          atRiskBeforeRenewal: {
            seatCount: 2,
            monthlyTotal: { minorUnits: 3580, currency: "EUR" },
            unpricedLicenceCount: 1,
            seats: [
              { seatId: "r1", primaryEmail: "risky1@example.com", projectedDormantOn: "2026-12-01", monthly: { minorUnits: 1380, currency: "EUR" } },
              { seatId: "r2", primaryEmail: "risky2@example.com", projectedDormantOn: "2026-12-15", monthly: { minorUnits: 2200, currency: "EUR" } },
            ],
            provenance: "LIST_PRICE_ESTIMATE",
          },
        }),
      ),
    );

    const figure = screen.getByText("35.80 EUR");
    expect(figure).toHaveAttribute("data-provenance", "estimated");
    expect(figure).toHaveAttribute("title", ESTIMATE_SOURCE);
    expect(screen.getByText(/1 more licence has no price\./)).toBeVisible();
    expect(screen.getByText(/annual-commitment list price/)).toBeVisible();
    expect(document.querySelectorAll("[data-provenance='estimated']")).toHaveLength(1);
  });

  it("does not repeat the annual-plan note under the at-risk group when the plan above already shows it", async () => {
    await renderWith(
      jsonResponse(
        200,
        plan({
          listPriceOnAnnualPlan: true,
          atRiskBeforeRenewal: {
            seatCount: 1,
            monthlyTotal: { minorUnits: 1380, currency: "EUR" },
            unpricedLicenceCount: 2,
            seats: [{ seatId: "r1", primaryEmail: "risky1@example.com", projectedDormantOn: "2026-12-01", monthly: { minorUnits: 1380, currency: "EUR" } }],
            provenance: "LIST_PRICE_ESTIMATE",
          },
        }),
      ),
    );

    expect(screen.getAllByText(/annual-commitment list price/)).toHaveLength(1);
    expect(screen.getByText(/2 more licences have no price\./)).toBeVisible();
    const sentence = screen.getByText(/1 seat is projected to go unused before your renewal/);
    expect(within(sentence).getByText("13.80 EUR")).toHaveAttribute("data-provenance", "estimated");
  });

  it("does not mark an admin-declared at-risk total as estimated", async () => {
    await renderWith(
      jsonResponse(
        200,
        plan({
          seats: [],
          atRenewalTotal: null,
          atRiskBeforeRenewal: {
            seatCount: 1,
            monthlyTotal: { minorUnits: 1000, currency: "EUR" },
            unpricedLicenceCount: 0,
            seats: [{ seatId: "r1", primaryEmail: "risky1@example.com", projectedDormantOn: "2026-12-01", monthly: { minorUnits: 1000, currency: "EUR" } }],
            provenance: "ADMIN_DECLARED",
          },
        }),
      ),
    );

    expect(screen.getByText("10.00 EUR")).not.toHaveAttribute("data-provenance");
    expect(screen.queryByText(/no price/)).toBeNull();
    expect(screen.queryByText(/annual-commitment list price/)).toBeNull();
  });

  it("does not show the at-risk group when there is none", async () => {
    await renderWith(jsonResponse(200, plan({ atRiskBeforeRenewal: null })));
    expect(screen.queryByRole("heading", { name: "Likely unused by renewal" })).toBeNull();
  });

  it("has no control that releases a licence (Rule 8)", async () => {
    const many = Array.from({ length: 12 }, (_, i) => seat(i + 1));
    await renderWith(jsonResponse(200, plan({ seats: many })));
    // Guard the guard: the full plan rendered.
    expect(rows()).toHaveLength(10);
    const controls = [...screen.queryAllByRole("button"), ...screen.queryAllByRole("link")].map((el) => el.textContent);
    expect(controls.sort()).toEqual(["Download plan (CSV)", "Show all 12"]);
  });

  it("keeps the plan free and locks only its CSV for a free domain", async () => {
    const openPlan = vi.fn();
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(200, plan()));
    await act(async () => {
      render(
        <WithBilling billing={billingDto()} openPlan={openPlan}>
          <RenewalPlan jobId="job-1" />
        </WithBilling>,
      );
    });
    expect(screen.getByRole("table", { name: "Renewal plan" })).toBeVisible();
    expect(screen.queryByRole("link", { name: /download plan/i })).toBeNull();
    await userEvent.click(screen.getByRole("button", { name: "Download plan (CSV), part of WorkspaceRadar Paid" }));
    expect(openPlan).toHaveBeenCalledOnce();
  });

  it.each([
    ["no billing state", null],
    ["billing switched off", billingDto({ enabled: false })],
  ])("keeps the plan CSV a plain download with %s", async (_name, billing) => {
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(200, plan()));
    await act(async () => {
      render(
        <WithBilling billing={billing}>
          <RenewalPlan jobId="job-1" />
        </WithBilling>,
      );
    });
    expect(screen.getByRole("link", { name: /download plan/i })).toBeVisible();
  });
});
