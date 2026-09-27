import { describe, expect, it } from "vitest";
import { formatMoney, formatMoneyOrDash, parseMoneyInputMinorUnits } from "./money";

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

  it("keeps the sign of a negative amount smaller than one unit", () => {
    // The whole part of -50 minor units is -0, which prints as "0" -- so the sign was lost and
    // a negative 0.50 read as a positive one.
    expect(formatMoney({ minorUnits: -50, currency: "EUR" })).toBe("-0.50");
    expect(formatMoney({ minorUnits: -5, currency: "EUR" })).toBe("-0.05");
  });

  it("formats a larger negative amount with one sign, grouped", () => {
    expect(formatMoney({ minorUnits: -533420, currency: "EUR" })).toBe("-5,334.20");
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

describe("parseMoneyInputMinorUnits", () => {
  it("parses a whole amount with no decimal part", () => {
    expect(parseMoneyInputMinorUnits("12")).toBe(1200);
  });

  it("parses a single decimal digit as a trailing zero cent", () => {
    expect(parseMoneyInputMinorUnits("12.3")).toBe(1230);
  });

  it("parses two decimal digits exactly", () => {
    expect(parseMoneyInputMinorUnits("12.34")).toBe(1234);
  });

  it("rejects more than two decimal digits rather than rounding", () => {
    expect(parseMoneyInputMinorUnits("12.345")).toBeNull();
  });

  it("trims leading and trailing whitespace", () => {
    expect(parseMoneyInputMinorUnits(" 12.34 ")).toBe(1234);
  });

  it("rejects a comma decimal separator rather than reinterpreting it", () => {
    expect(parseMoneyInputMinorUnits("12,34")).toBeNull();
  });

  it("rejects an empty string", () => {
    expect(parseMoneyInputMinorUnits("")).toBeNull();
  });

  it("rejects a whitespace-only string", () => {
    expect(parseMoneyInputMinorUnits("   ")).toBeNull();
  });

  it("rejects non-numeric text", () => {
    expect(parseMoneyInputMinorUnits("twelve euros")).toBeNull();
  });

  it("rejects a negative amount", () => {
    expect(parseMoneyInputMinorUnits("-12.34")).toBeNull();
  });

  it("is exact for a value the banned parseFloat(x) * 100 pattern would drift on", () => {
    // Number.parseFloat("19.90") * 100 === 1989.9999999999998 in JS float arithmetic -- 12.34
    // happens not to drift under that pattern, so this case is the one that actually catches a
    // regression to it. This must still be exactly 1990.
    expect(parseMoneyInputMinorUnits("19.90")).toBe(1990);
    // Number.parseFloat("0.29") * 100 === 28.999999999999996 -- a second, independent example.
    expect(parseMoneyInputMinorUnits("0.29")).toBe(29);
  });
});
