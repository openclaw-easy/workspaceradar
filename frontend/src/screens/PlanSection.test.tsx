import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { BillingProvider } from "../hooks/BillingProvider";
import { BillingContext } from "../hooks/useBilling";
import { billingDto, jsonResponse, WithBilling } from "../test/billing";
import { act, render, screen, waitFor } from "../test/render";
import PlanSection from "./PlanSection";

const PAID = billingDto({
  paid: true,
  status: "active",
  subscribedTier: "SMALL",
  interval: "MONTH",
  currentPeriodEnd: "2026-11-09T00:00:00Z",
});

describe("PlanSection", () => {
  beforeEach(() => {
    vi.stubGlobal("fetch", vi.fn());
    window.history.replaceState(null, "", "/");
  });
  afterEach(() => vi.unstubAllGlobals());

  it("renders nothing while billing is dark, or before its state is known", () => {
    const { unmount } = render(
      <WithBilling billing={billingDto({ enabled: false, paid: true })}>
        <PlanSection />
      </WithBilling>,
    );
    expect(screen.queryByRole("heading")).toBeNull();
    unmount();
    render(<PlanSection />);
    expect(screen.queryByRole("heading")).toBeNull();
  });

  it("with billing switched off, still shows a subscription Stripe holds, so it can be managed", () => {
    const { unmount } = render(
      <WithBilling billing={{ ...PAID, enabled: false, prices: [] }}>
        <PlanSection />
      </WithBilling>,
    );
    expect(screen.getByRole("button", { name: "Manage subscription" })).toBeVisible();
    expect(screen.queryByRole("button", { name: "Upgrade" })).toBeNull();
    unmount();
    render(
      <WithBilling billing={{ ...PAID, enabled: false, status: "canceled", prices: [] }}>
        <PlanSection />
      </WithBilling>,
    );
    expect(screen.queryByRole("heading")).toBeNull();
  });

  it("before the first scan, says why there is no upgrade yet", () => {
    render(
      <WithBilling billing={billingDto({ tier: null, licensedUsers: null })}>
        <PlanSection />
      </WithBilling>,
    );
    expect(screen.getByRole("heading", { name: "Your WorkspaceRadar plan" })).toBeVisible();
    expect(screen.getByText(/once your first scan has finished/i)).toBeVisible();
    expect(screen.queryByRole("button", { name: "Upgrade" })).toBeNull();
  });

  it("states the tier and why, both prices with their currency, and starts a yearly checkout", async () => {
    const navigate = vi.fn();
    vi.mocked(fetch).mockResolvedValue(jsonResponse(200, { url: "https://checkout.stripe.test/cs_1" }));
    render(
      <WithBilling billing={billingDto({ nextFreeScanAt: "2026-11-09T10:00:00Z" })}>
        <PlanSection navigate={navigate} />
      </WithBilling>,
    );

    expect(screen.getByText(/18 licensed users, so Small/)).toBeVisible();
    expect(
      screen.getByText(/adds scans any time, weekly rescans with the weekly briefing, approved actions, history, AI seats and exports\./),
    ).toBeVisible();
    expect(screen.getByText("Your next free scan is on 9 November 2026. Paid scans any time.")).toBeVisible();
    expect(screen.getByLabelText("Monthly: €5 a month")).toBeChecked();
    await userEvent.click(screen.getByLabelText("Yearly: €50 a year"));
    await userEvent.click(screen.getByRole("button", { name: "Upgrade" }));

    await waitFor(() => expect(navigate).toHaveBeenCalledWith("https://checkout.stripe.test/cs_1"));
    const [url, init] = vi.mocked(fetch).mock.calls[0];
    expect(url).toBe("/api/v1/billing/checkout");
    expect(init?.method).toBe("POST");
    expect(JSON.parse(String(init?.body))).toEqual({ interval: "YEAR" });
  });

  it("prices a Business domain at the Business rates", () => {
    render(
      <WithBilling billing={billingDto({ tier: "BUSINESS", licensedUsers: 26 })}>
        <PlanSection />
      </WithBilling>,
    );
    expect(screen.getByText(/26 licensed users, so Business/)).toBeVisible();
    expect(screen.getByLabelText("Monthly: €15 a month")).toBeInTheDocument();
    expect(screen.getByLabelText("Yearly: €150 a year")).toBeInTheDocument();
  });

  it("says so when the checkout can't be opened, and the button works again", async () => {
    vi.mocked(fetch).mockResolvedValue(new Response(null, { status: 502 }));
    render(
      <WithBilling billing={billingDto()}>
        <PlanSection navigate={vi.fn()} />
      </WithBilling>,
    );
    await userEvent.click(screen.getByRole("button", { name: "Upgrade" }));
    expect(await screen.findByText("We couldn't open the checkout. Try again in a minute.")).toBeVisible();
    expect(screen.getByRole("button", { name: "Upgrade" })).toBeEnabled();
  });

  it("shows a paid plan's tier, interval and renewal, and opens the subscription page", async () => {
    const navigate = vi.fn();
    vi.mocked(fetch).mockResolvedValue(jsonResponse(200, { url: "https://billing.stripe.test/p/cus_1" }));
    render(
      <WithBilling billing={PAID}>
        <PlanSection navigate={navigate} />
      </WithBilling>,
    );
    expect(screen.getByText("WorkspaceRadar Paid, Small, billed monthly.")).toBeVisible();
    expect(screen.getByText("Renews on 9 November 2026.")).toBeVisible();
    expect(screen.getByText(/also on link\.com/)).toBeVisible();
    await userEvent.click(screen.getByRole("button", { name: "Manage subscription" }));
    await waitFor(() => expect(navigate).toHaveBeenCalledWith("https://billing.stripe.test/p/cus_1"));
    expect(vi.mocked(fetch).mock.calls[0][0]).toBe("/api/v1/billing/manage");
  });

  it("says when a plan set to end ends, and that nothing more is charged", () => {
    render(
      <WithBilling billing={{ ...PAID, cancelAtPeriodEnd: true }}>
        <PlanSection />
      </WithBilling>,
    );
    expect(screen.getByText("Ends on 9 November 2026; no further charge.")).toBeVisible();
  });

  it("states what the current period costs", () => {
    render(
      <WithBilling billing={{ ...PAID, subscribedAmount: { minorUnits: 5000, currency: "EUR" }, interval: "YEAR" }}>
        <PlanSection />
      </WithBilling>,
    );
    expect(screen.getByText("WorkspaceRadar Paid, Small, €50 a year.")).toBeVisible();
  });

  it("before a size change takes effect, says when the new price starts and why", () => {
    render(
      <WithBilling
        billing={{
          ...PAID,
          tier: "BUSINESS",
          licensedUsers: 26,
          subscribedAmount: { minorUnits: 500, currency: "EUR" },
          nextPrice: { from: "2026-11-09T00:00:00Z", amount: { minorUnits: 1500, currency: "EUR" }, licensedUsers: 26 },
        }}
      >
        <PlanSection />
      </WithBilling>,
    );
    expect(screen.getByText("WorkspaceRadar Paid, Small, €5 a month.")).toBeVisible();
    expect(screen.getByText("From 9 November 2026: €15 a month, 26 licensed users.")).toBeVisible();
  });

  it("names the new price alone when the latest scan no longer explains it", () => {
    render(
      <WithBilling
        billing={{ ...PAID, nextPrice: { from: "2026-11-09T00:00:00Z", amount: { minorUnits: 1500, currency: "EUR" }, licensedUsers: null } }}
      >
        <PlanSection />
      </WithBilling>,
    );
    expect(screen.getByText("From 9 November 2026: €15 a month.")).toBeVisible();
  });

  it("shows no new price when none is coming", () => {
    render(
      <WithBilling billing={PAID}>
        <PlanSection />
      </WithBilling>,
    );
    expect(screen.queryByText(/^From /)).toBeNull();
  });

  it("promises no further charge only when no overdue invoice can still be collected", () => {
    render(
      <WithBilling billing={{ ...PAID, status: "past_due", cancelAtPeriodEnd: true }}>
        <PlanSection />
      </WithBilling>,
    );
    expect(screen.getByText("Ends on 9 November 2026.")).toBeVisible();
    expect(screen.queryByText(/no further charge/)).toBeNull();
  });

  it("after a declined card, offers Upgrade to try again and sends nobody to a portal that can't help", () => {
    render(
      <WithBilling billing={billingDto({ status: "incomplete", subscribedTier: "SMALL", interval: "MONTH" })}>
        <PlanSection />
      </WithBilling>,
    );
    expect(screen.getByText("The last payment didn't go through, so the paid plan isn't active. Choose Upgrade to try again.")).toBeVisible();
    expect(screen.queryByText(/card can be updated/i)).toBeNull();
    expect(screen.getByRole("button", { name: "Upgrade" })).toBeEnabled();
  });

  it("a refused checkout while a payment attempt is still open says to wait, not to update the card", async () => {
    const incomplete = billingDto({ status: "incomplete" });
    vi.mocked(fetch).mockResolvedValue(jsonResponse(409, { reason: "SUBSCRIPTION_NEEDS_ATTENTION" }));
    render(
      <BillingContext.Provider value={{ billing: billingDto(), refresh: async () => incomplete, openPlan: () => {} }}>
        <PlanSection navigate={vi.fn()} />
      </BillingContext.Provider>,
    );
    await userEvent.click(screen.getByRole("button", { name: "Upgrade" }));
    expect(
      await screen.findByText("An earlier payment attempt is still open at Stripe, so a new one can't start yet. It clears within a day; try again then."),
    ).toBeVisible();
  });

  it("names complimentary access, and warns while Stripe retries a failed payment", () => {
    const { unmount } = render(
      <WithBilling billing={billingDto({ paid: true, complimentary: true })}>
        <PlanSection />
      </WithBilling>,
    );
    expect(screen.getByText("WorkspaceRadar Paid, complimentary for this domain.")).toBeVisible();
    expect(screen.queryByRole("button")).toBeNull();
    unmount();
    render(
      <WithBilling billing={{ ...PAID, status: "past_due" }}>
        <PlanSection />
      </WithBilling>,
    );
    expect(screen.getByText(/the last payment didn't go through/i)).toBeVisible();
  });

  it("after checkout, syncs the session and polls until the plan is paid", async () => {
    window.history.replaceState(null, "", "/?checkout=success&session_id=cs_test_1");
    let billingReads = 0;
    vi.mocked(fetch).mockImplementation(async (input) => {
      const url = String(input);
      if (url === "/api/v1/billing/checkout/cs_test_1/sync") return jsonResponse(200, billingDto());
      if (url === "/api/v1/billing") {
        billingReads += 1;
        return jsonResponse(200, billingReads < 3 ? billingDto() : PAID);
      }
      throw new Error(`unhandled fetch: ${url}`);
    });
    render(
      <BillingProvider onOpenPlan={() => {}}>
        <PlanSection pollIntervalMs={300} />
      </BillingProvider>,
    );

    expect(await screen.findByText("Payment received, your plan is being activated.")).toBeVisible();
    expect(await screen.findByText("Renews on 9 November 2026.")).toBeVisible();
    expect(screen.queryByText(/being activated/)).toBeNull();
    expect(window.location.search).toBe("");
    expect(
      vi.mocked(fetch).mock.calls.some(([u, i]) => String(u) === "/api/v1/billing/checkout/cs_test_1/sync" && i?.method === "POST"),
    ).toBe(true);
  });

  it("when activation is slow, says to reload in a minute", async () => {
    window.history.replaceState(null, "", "/?checkout=success&session_id=cs_test_2");
    vi.mocked(fetch).mockImplementation(async () => jsonResponse(200, billingDto()));
    render(
      <BillingProvider onOpenPlan={() => {}}>
        <PlanSection pollIntervalMs={1} maxPolls={2} />
      </BillingProvider>,
    );
    expect(await screen.findByText(/taking longer than usual/i)).toBeVisible();
  });

  it("after a checkout left before paying, says nothing was charged", async () => {
    window.history.replaceState(null, "", "/?checkout=cancelled");
    render(
      <WithBilling billing={billingDto()}>
        <PlanSection />
      </WithBilling>,
    );
    expect(await screen.findByText("Checkout was left before paying, so nothing was charged.")).toBeVisible();
    expect(window.location.search).toBe("");
  });
  it("a plain 500 from Stripe shows a retryable error on checkout and on the subscription page", async () => {
    vi.mocked(fetch).mockResolvedValue(new Response(null, { status: 500 }));
    const { unmount } = render(
      <WithBilling billing={billingDto()}>
        <PlanSection navigate={vi.fn()} />
      </WithBilling>,
    );
    await userEvent.click(screen.getByRole("button", { name: "Upgrade" }));
    expect(await screen.findByText("We couldn't open the checkout. Try again in a minute.")).toBeVisible();
    expect(screen.getByRole("button", { name: "Upgrade" })).toBeEnabled();
    unmount();
    render(
      <WithBilling billing={PAID}>
        <PlanSection navigate={vi.fn()} />
      </WithBilling>,
    );
    await userEvent.click(screen.getByRole("button", { name: "Manage subscription" }));
    expect(await screen.findByText("We couldn't open the subscription page. Try again in a minute.")).toBeVisible();
    expect(screen.getByRole("button", { name: "Manage subscription" })).toBeEnabled();
  });

  it.each([
    ["ALREADY_PAID", "This domain already has a paid plan; it is shown above."],
    ["NO_SCAN_YET", "A plan can be chosen once the first scan has finished."],
    [
      "SUBSCRIPTION_NEEDS_ATTENTION",
      "This domain already has a subscription waiting on a payment. Update the card under Manage subscription rather than buying a second plan.",
    ],
  ])("a 409 %s re-reads the plan instead of spinning, and says why", async (reason, copy) => {
    const refresh = vi.fn(async () => billingDto());
    vi.mocked(fetch).mockResolvedValue(jsonResponse(409, { reason }));
    render(
      <BillingContext.Provider value={{ billing: billingDto(), refresh, openPlan: () => {} }}>
        <PlanSection navigate={vi.fn()} />
      </BillingContext.Provider>,
    );
    await userEvent.click(screen.getByRole("button", { name: "Upgrade" }));
    expect(await screen.findByText(copy)).toBeVisible();
    expect(refresh).toHaveBeenCalledOnce();
    expect(screen.getByRole("button", { name: "Upgrade" })).toBeEnabled();
  });

  it("a 409 with no reason it knows is the plain retryable error", async () => {
    vi.mocked(fetch).mockResolvedValue(jsonResponse(409, { reason: "SOMETHING_NEW" }));
    render(
      <WithBilling billing={billingDto()}>
        <PlanSection navigate={vi.fn()} />
      </WithBilling>,
    );
    await userEvent.click(screen.getByRole("button", { name: "Upgrade" }));
    expect(await screen.findByText("We couldn't open the checkout. Try again in a minute.")).toBeVisible();
  });

  it("a free domain whose subscription failed to pay can open the subscription page to fix the card", async () => {
    const navigate = vi.fn();
    vi.mocked(fetch).mockResolvedValue(jsonResponse(200, { url: "https://billing.stripe.test/p/cus_1" }));
    render(
      <WithBilling billing={billingDto({ status: "unpaid", subscribedTier: "SMALL", interval: "MONTH" })}>
        <PlanSection navigate={navigate} />
      </WithBilling>,
    );
    expect(screen.getByText(/subscription is waiting on a payment/i)).toBeVisible();
    await userEvent.click(screen.getByRole("button", { name: "Manage subscription" }));
    await waitFor(() => expect(navigate).toHaveBeenCalledWith("https://billing.stripe.test/p/cus_1"));
    expect(vi.mocked(fetch).mock.calls[0][0]).toBe("/api/v1/billing/manage");
  });

  it("a free domain whose subscription has ended can still open the subscription page for its invoices, with no payment warning", () => {
    render(
      <WithBilling billing={billingDto({ status: "canceled" })}>
        <PlanSection />
      </WithBilling>,
    );
    expect(screen.getByRole("button", { name: "Manage subscription" })).toBeVisible();
    expect(screen.queryByText(/waiting on a payment/i)).toBeNull();
  });

  it("after a redirect, coming back from Stripe through the back/forward cache re-enables the button", async () => {
    vi.mocked(fetch).mockResolvedValue(jsonResponse(200, { url: "https://checkout.stripe.test/cs_1" }));
    render(
      <WithBilling billing={billingDto()}>
        <PlanSection navigate={vi.fn()} />
      </WithBilling>,
    );
    await userEvent.click(screen.getByRole("button", { name: "Upgrade" }));
    await waitFor(() => expect(screen.getByRole("button", { name: "Upgrade" })).toBeDisabled());
    act(() => {
      window.dispatchEvent(new PageTransitionEvent("pageshow", { persisted: true }));
    });
    expect(screen.getByRole("button", { name: "Upgrade" })).toBeEnabled();
  });

  it("disables Upgrade when the chosen interval has no price", () => {
    render(
      <WithBilling billing={billingDto({ prices: [] })}>
        <PlanSection />
      </WithBilling>,
    );
    expect(screen.getByLabelText("Monthly: price unavailable")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Upgrade" })).toBeDisabled();
  });
});
