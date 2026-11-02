/** Billing test support: a `BillingDto` with sensible defaults, and a fixed billing context. */
import type { ReactNode } from "react";
import type { BillingDto } from "../api/types";
import { BillingContext } from "../hooks/useBilling";

export function billingDto(overrides: Partial<BillingDto> = {}): BillingDto {
  return {
    enabled: true,
    paid: false,
    complimentary: false,
    tier: "SMALL",
    licensedUsers: 18,
    subscribedTier: null,
    subscribedAmount: null,
    nextPrice: null,
    status: null,
    interval: null,
    currentPeriodEnd: null,
    cancelAtPeriodEnd: false,
    nextFreeScanAt: null,
    chargesFrom: null,
    prices: [
      { lookupKey: "wr_small_month", tier: "SMALL", interval: "MONTH", amount: { minorUnits: 500, currency: "EUR" } },
      { lookupKey: "wr_small_year", tier: "SMALL", interval: "YEAR", amount: { minorUnits: 5000, currency: "EUR" } },
      { lookupKey: "wr_business_month", tier: "BUSINESS", interval: "MONTH", amount: { minorUnits: 1500, currency: "EUR" } },
      { lookupKey: "wr_business_year", tier: "BUSINESS", interval: "YEAR", amount: { minorUnits: 15000, currency: "EUR" } },
    ],
    ...overrides,
  };
}

export function WithBilling({
  billing,
  openPlan = () => {},
  refresh = async () => billing,
  children,
}: {
  billing: BillingDto | null;
  openPlan?: () => void;
  refresh?: () => Promise<BillingDto | null>;
  children: ReactNode;
}) {
  return (
    <BillingContext.Provider value={{ billing, refresh, openPlan }}>{children}</BillingContext.Provider>
  );
}

export function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
}
