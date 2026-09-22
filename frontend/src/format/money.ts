import type { Money } from "../api/types";
import { LOCALE } from "../lib/locale";

/**
 * The most dangerous file in this batch (Task 20 dispatch). Two rules, and breaking either
 * produces a wrong number in front of a paying customer:
 *
 * 1. `null` is not zero. A `null` `Money` means "not computed" or "we could not price
 *    anything" -- rendering it as `0.00` silently converts "we don't know" into "there is
 *    nothing to save". `formatMoney` therefore only accepts a non-null `Money`; callers that
 *    may have `null` MUST go through `formatMoneyOrDash`, which renders an em dash instead.
 * 2. No lossy float round-trip. The banned pattern is formatting money by converting it to a
 *    fractional float and reading digits back off it -- `(minorUnits / 100).toFixed(2)` --
 *    because `toFixed` rounds a float whose fractional part may already have drifted, and that
 *    rounding is exactly what can turn `999999.99` into `"1000000.00"` or `"999999.98"`. This
 *    file instead recovers the whole part and the cent remainder as two separate *integers*.
 *    The remainder, `minorUnits % 100`, is always an integer -- `%` gives an exact result for
 *    integer operands. The whole part is then `(minorUnits - remainder) / 100`: that numerator
 *    is, BY CONSTRUCTION, an exact multiple of 100 (it is `minorUnits` with its last two decimal
 *    digits' worth zeroed out), so this division's true mathematical result genuinely *is* an
 *    integer -- not merely close to one -- and IEEE-754's correctly-rounded division returns
 *    that integer exactly, with no magnitude-bound argument required. (An earlier version of
 *    this comment justified `Math.trunc(minorUnits / 100)` by claiming its division was already
 *    exact, which is false for 99 of every 100 `minorUnits` values -- true only when
 *    `minorUnits` happens to be a multiple of 100. `Math.trunc` still recovers the correct
 *    integer there, but by a magnitude-bound argument (the rounding error is far too small to
 *    cross an integer boundary within the safe-integer range), not by the division being exact.
 *    Restructuring the numerator to `minorUnits - remainder` gets the *actually*-exact-division
 *    property the comment always meant to claim.) Neither integer is ever rounded,
 *    truncated-with-loss, or run through `toFixed`; `Intl.NumberFormat` is used only to group
 *    the already-exact whole part's digits with commas, never to divide or round money itself.
 *    The money.test.ts case built from `99999999` exists to catch the `toFixed` round-trip this
 *    guards against.
 */

const CENTS_PER_UNIT = 100;

/** Thousands-grouping for the integer part only -- never touches the fractional cents. */
const groupingFormatter = new Intl.NumberFormat(LOCALE, {
  useGrouping: true,
  maximumFractionDigits: 0,
});

/**
 * Formats a non-null `Money` as `"1,234.56"` -- no currency symbol (callers that need one
 * compose it themselves from `money.currency`), and never a `toFixed` round-trip.
 */
export function formatMoney(money: Money): string {
  const { minorUnits } = money;
  const remainder = minorUnits % CENTS_PER_UNIT;
  // minorUnits - remainder is, by construction, an exact multiple of 100 -- so this division's
  // true mathematical result is itself an integer, and IEEE-754 division returns it exactly.
  const wholeUnits = (minorUnits - remainder) / CENTS_PER_UNIT;
  const cents = Math.abs(remainder).toString().padStart(2, "0");
  return `${groupingFormatter.format(wholeUnits)}.${cents}`;
}

/**
 * Formats a possibly-absent `Money`. Review Focus 1: `null` renders as an em dash, never as
 * `"0.00"` -- absence of a figure must never be mistaken for a figure of zero.
 */
export function formatMoneyOrDash(money: Money | null): string {
  if (money === null) return "—";
  return formatMoney(money);
}
