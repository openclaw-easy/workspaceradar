import { LOCALE } from "../lib/locale";

/**
 * Date formatters for the reconciliation's provenance captions -- "Measured 16 Sept" and
 * "Releasable at renewal (31 March 2027)". Both formatters pin `timeZone: "UTC"` as well as
 * `LOCALE`: every date this app formats (`snapshotDate`, `renewalDate`) is a Kotlin
 * `LocalDate` on the wire -- a bare `YYYY-MM-DD` with no time component -- and without a fixed
 * time zone, `Intl.DateTimeFormat` would render it in the viewer's local zone, which can shift
 * the displayed calendar date backwards by a day for any negative UTC offset. Pinning UTC on
 * both the parse and the format side keeps the date exactly what the string said, on every
 * machine.
 */

const shortDateFormatter = new Intl.DateTimeFormat(LOCALE, {
  day: "numeric",
  month: "short",
  timeZone: "UTC",
});

const longDateFormatter = new Intl.DateTimeFormat(LOCALE, {
  day: "numeric",
  month: "long",
  year: "numeric",
  timeZone: "UTC",
});

/** "16 Sept, 08:00" -- day, month and 24-hour time, no year. For `SavingsDto.pricedAt` (an
 *  `Instant`, so it has a real time of day, unlike `snapshotDate`/`renewalDate`). Pinned to UTC
 *  for the same determinism reason as the two formatters above. */
const shortDateTimeFormatter = new Intl.DateTimeFormat(LOCALE, {
  day: "numeric",
  month: "short",
  hour: "2-digit",
  minute: "2-digit",
  hour12: false,
  timeZone: "UTC",
});

function parseIsoDate(isoDate: string): Date {
  const [year, month, day] = isoDate.split("-").map(Number);
  return new Date(Date.UTC(year, month - 1, day));
}

/** "16 Sept" -- day and month, no year. For a snapshot date, which is always recent. */
export function formatShortDate(isoDate: string): string {
  return shortDateFormatter.format(parseIsoDate(isoDate));
}

/** "31 March 2027" -- day, full month name and year. For a renewal date, which may be distant. */
export function formatLongDate(isoDate: string): string {
  return longDateFormatter.format(parseIsoDate(isoDate));
}

/** "16 Sept, 08:00" -- for an ISO instant string (`SavingsDto.pricedAt`), not a bare date. */
export function formatShortDateTime(isoInstant: string): string {
  return shortDateTimeFormatter.format(new Date(isoInstant));
}

/**
 * Today as a bare `YYYY-MM-DD`, in UTC -- the same zone every other date in this file is pinned
 * to, so it compares directly (as a string) against a wire `LocalDate` like `renewalDate`.
 */
export function todayIsoDate(): string {
  return new Date().toISOString().slice(0, 10);
}
