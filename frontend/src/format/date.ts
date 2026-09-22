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
