import { describe, expect, it } from "vitest";
import { formatMoney, formatMoneyOrDash } from "./money";

describe("formatMoney", () => {
  it("formats minor units without floating-point division", () => {
    expect(formatMoney({ minorUnits: 91690, currency: "EUR" })).toBe("916.90");
  });

  it("pads a remainder below ten", () => {
    expect(formatMoney({ minorUnits: 91605, currency: "EUR" })).toBe("916.05");
  });

  it("groups thousands", () => {
    expect(formatMoney({ minorUnits: 533420, currency: "EUR" })).toBe("5,334.20");
  });

  it("renders zero as zero, not as a dash", () => {
    expect(formatMoney({ minorUnits: 0, currency: "EUR" })).toBe("0.00");
  });

  it("NEVER renders null as a zero amount", () => {
    expect(formatMoneyOrDash(null)).toBe("—");
    expect(formatMoneyOrDash(null)).not.toContain("0");
  });

  it("is exact for a value that floating-point division would drift on", () => {
    // 1 cent short of a round euro, repeated -- catches a toFixed round-trip
    expect(formatMoney({ minorUnits: 99999999, currency: "EUR" })).toBe("999,999.99");
  });
});
