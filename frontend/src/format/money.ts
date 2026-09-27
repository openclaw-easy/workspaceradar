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
  // The sign is handled once, up front, and the digits are built from the magnitude. Left to the
  // whole part, it vanished below one unit: -50 minor units has a whole part of -0, which
  // formats as "0", so the result read "0.50". `Math.abs` of an integer is exact.
  const sign = money.minorUnits < 0 ? "-" : "";
  const magnitude = Math.abs(money.minorUnits);
  const remainder = magnitude % CENTS_PER_UNIT;
  // magnitude - remainder is, by construction, an exact multiple of 100 -- so this division's
  // true mathematical result is itself an integer, and IEEE-754 division returns it exactly.
  const wholeUnits = (magnitude - remainder) / CENTS_PER_UNIT;
  const cents = remainder.toString().padStart(2, "0");
  return `${sign}${groupingFormatter.format(wholeUnits)}.${cents}`;
}

/**
 * Formats a possibly-absent `Money`. Review Focus 1: `null` renders as an em dash, never as
 * `"0.00"` -- absence of a figure must never be mistaken for a figure of zero.
 */
export function formatMoneyOrDash(money: Money | null): string {
  if (money === null) return "—";
  return formatMoney(money);
}

/**
 * Parses an admin's typed price -- `Settings`'s price-override field -- into integer minor
 * units, e.g. `"12.34"` -> `1234`. The other direction of the same "no lossy float round-trip"
 * rule this file's doc comment states for `formatMoney`: the banned pattern here is
 * `Math.round(parseFloat(x) * 100)`. `parseFloat("12.34") * 100` happens to come out exact in
 * JS, which is exactly why picking that as the canonical example would be the wrong lesson --
 * `parseFloat("19.90") * 100` is `1989.9999999999998`, not `1990` (`money.test.ts`'s
 * `parseMoneyInputMinorUnits` "drift" case uses this value for that reason, not `12.34`). Which
 * inputs happen to survive the float round-trip and which don't is not something a caller can
 * predict, which is the whole argument for never taking that path at all. Every step below
 * works on strings and integers only; nothing is ever divided or multiplied by a non-integer.
 *
 * Deliberately strict, and every rejection returns `null` rather than guessing:
 *  - empty or whitespace-only input -- `null` (leading/trailing whitespace around real digits
 *    IS trimmed and accepted, e.g. `" 12.34 "`)
 *  - no decimal part (`"12"`) -- accepted, treated as whole currency units (`1200`)
 *  - one decimal digit (`"12.3"`) -- accepted, treated as a trailing zero cent (`1230`)
 *  - more than two decimal digits (`"12.345"`) -- rejected; a fraction of a cent has nowhere to
 *    go and silently rounding it would be its own lossy round-trip
 *  - a comma decimal separator (`"12,34"`) -- rejected, not reinterpreted. This app is en-GB
 *    throughout (`src/lib/locale.ts`), where a comma is a thousands separator, not a decimal
 *    point; silently accepting one here would make the SAME typed string mean two different
 *    amounts depending on which rule fired first.
 *  - a negative amount -- rejected. `PriceOverrideRequestDto.monthlyPriceMinor` has no negative
 *    case; `TenantSettingsController.updatePrice` rejects one server-side as a 400, and this
 *    parser refuses to construct one in the first place rather than relying on that round trip.
 *  - anything else non-numeric -- rejected
 */
export function parseMoneyInputMinorUnits(input: string): number | null {
  const trimmed = input.trim();
  const match = /^(\d+)(?:\.(\d{1,2}))?$/.exec(trimmed);
  if (!match) return null;

  const [, wholePart, fractionPart] = match;
  const cents = (fractionPart ?? "").padEnd(2, "0");
  return Number.parseInt(wholePart, 10) * CENTS_PER_UNIT + Number.parseInt(cents, 10);
}
