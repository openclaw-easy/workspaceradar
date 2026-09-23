import { describe, expect, it } from "vitest";
import { hasLocaleLessCall } from "./locale-guard";

/**
 * Proves the Ruling C1 detection logic actually catches what it claims to, rather than merely
 * asserting a file scan came back empty. A guard whose own detection function is untested is
 * exactly how two earlier guards in this project (a log-leak guard that only captured INFO, a
 * savings guard blocklisting three literal field names) turned out structurally unable to catch
 * their own target case while staying green.
 */
describe("hasLocaleLessCall", () => {
  it("flags an empty-parens toLocaleDateString call", () => {
    expect(hasLocaleLessCall('x.toLocaleDateString()')).toBe(true);
  });

  it("flags an empty-parens toLocaleString call", () => {
    expect(hasLocaleLessCall('x.toLocaleString()')).toBe(true);
  });

  it("flags an empty-parens toLocaleTimeString call", () => {
    expect(hasLocaleLessCall('x.toLocaleTimeString()')).toBe(true);
  });

  it("flags an empty-parens new Intl.NumberFormat call", () => {
    expect(hasLocaleLessCall('new Intl.NumberFormat()')).toBe(true);
  });

  it("flags an empty-parens new Intl.DateTimeFormat call", () => {
    expect(hasLocaleLessCall('new Intl.DateTimeFormat()')).toBe(true);
  });

  it("flags toLocaleDateString with an explicit undefined locale plus options -- the natural way to write a date formatter with options and no locale thought", () => {
    const code = 'x.toLocaleDateString(undefined, { day: "numeric", month: "long", year: "numeric" })';
    expect(hasLocaleLessCall(code)).toBe(true);
  });

  it("flags new Intl.NumberFormat with an explicit undefined locale plus options", () => {
    const code = 'new Intl.NumberFormat(undefined, { useGrouping: true })';
    expect(hasLocaleLessCall(code)).toBe(true);
  });

  it("does NOT flag a call that passes the LOCALE constant", () => {
    const code = 'x.toLocaleDateString(LOCALE, { day: "numeric", month: "long", year: "numeric" })';
    expect(hasLocaleLessCall(code)).toBe(false);
  });

  it("does NOT flag new Intl.NumberFormat given the LOCALE constant", () => {
    const code = 'new Intl.NumberFormat(LOCALE, { useGrouping: true })';
    expect(hasLocaleLessCall(code)).toBe(false);
  });

  it("does NOT flag a call that passes a literal locale string", () => {
    const code = 'x.toLocaleDateString("en-GB", { day: "numeric" })';
    expect(hasLocaleLessCall(code)).toBe(false);
  });

  it("does NOT flag ordinary text with no formatter call at all", () => {
    expect(hasLocaleLessCall("const total = formatMoney(money);")).toBe(false);
  });
});
