import { describe, expect, it } from "vitest";
import { billingDto } from "../test/billing";
import { amountText, isLocked, nextFreeScanText, paidFeatureLine, priceOf, tierReason } from "./billing";

describe("billing copy", () => {
  it("is locked only when billing is on and the domain is not paid", () => {
    expect(isLocked(null)).toBe(false);
    expect(isLocked(billingDto({ enabled: false, paid: true }))).toBe(false);
    expect(isLocked(billingDto({ paid: true }))).toBe(false);
    expect(isLocked(billingDto())).toBe(true);
  });

  it("states every amount with its currency", () => {
    expect(amountText({ minorUnits: 500, currency: "EUR" })).toBe("€5");
    expect(amountText({ minorUnits: 15000, currency: "EUR" })).toBe("€150");
    expect(amountText({ minorUnits: 550, currency: "EUR" })).toBe("€5.50");
    expect(amountText({ minorUnits: 500, currency: "USD" })).toBe("5.00 USD");
  });

  it("finds a tier's price, and nothing for one Stripe didn't send", () => {
    expect(priceOf(billingDto(), "BUSINESS", "YEAR")).toEqual({ minorUnits: 15000, currency: "EUR" });
    expect(priceOf(billingDto({ prices: [] }), "SMALL", "MONTH")).toBeNull();
  });

  it("names the paid plan at the domain's own monthly price", () => {
    expect(paidFeatureLine(billingDto())).toBe(
      "Part of WorkspaceRadar Paid: weekly rescans with the weekly briefing, approved actions, history, AI seats and exports. €5 a month for your domain.",
    );
    expect(paidFeatureLine(billingDto({ tier: "BUSINESS" }))).toContain("€15 a month for your domain.");
  });

  it("never quotes one amount for a domain whose size or price it does not know", () => {
    const both = "€5 a month per domain, or €15 from 26 licensed users (€50 and €150 a year).";
    expect(paidFeatureLine(null)).toContain(both);
    expect(paidFeatureLine(billingDto({ tier: null }))).toContain(both);
    expect(paidFeatureLine(null)).not.toContain("for your domain");
  });

  it("states both of Stripe's prices, when loaded, for a domain of unknown size", () => {
    const prices = billingDto().prices.map((p) =>
      p.lookupKey === "wr_small_month" ? { ...p, amount: { minorUnits: 600, currency: "EUR" as const } } : p,
    );
    expect(paidFeatureLine(billingDto({ tier: null, prices }))).toContain(
      "€6 a month per domain, or €15 from 26 licensed users (€50 and €150 a year).",
    );
  });

  it("falls back to the tier's published price when Stripe's prices did not load", () => {
    expect(paidFeatureLine(billingDto({ tier: "BUSINESS", prices: [] }))).toContain("€15 a month for your domain.");
    expect(paidFeatureLine(billingDto({ tier: "SMALL", prices: [] }))).toContain("€5 a month for your domain.");
    expect(paidFeatureLine(billingDto({ tier: null, prices: [] }))).toContain(
      "€5 a month per domain, or €15 from 26 licensed users (€50 and €150 a year).",
    );
  });

  it("says when the next free scan is, as a date", () => {
    expect(nextFreeScanText("2026-11-09T10:00:00Z")).toBe("Your next free scan is on 9 November 2026. Paid scans any time.");
  });

  it("explains the tier by the number of licensed users", () => {
    expect(tierReason(18, "SMALL")).toBe("18 licensed users, so Small");
    expect(tierReason(1, "SMALL")).toBe("1 licensed user, so Small");
    expect(tierReason(26, "BUSINESS")).toBe("26 licensed users, so Business");
  });
});
