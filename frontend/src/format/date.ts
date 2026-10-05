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

/**
 * "16 Sept, 08:00 UTC" -- for an ISO instant string (`SavingsDto.pricedAt`), not a bare date.
 * Labelled (audit B23): an admin in Berlin would otherwise read 08:00 as their own 08:00.
 */
export function formatShortDateTime(isoInstant: string): string {
  return `${shortDateTimeFormatter.format(new Date(isoInstant))} UTC`;
}

/**
 * Today as a bare `YYYY-MM-DD` -- the admin's own calendar day, from the browser's clock, so it
 * compares directly (as a string) against a wire `LocalDate` like `renewalDate`, which is a
 * calendar date the admin typed. It used to be UTC's day, which between midnight and 02:00 in
 * Central Europe is still yesterday (audit B23).
 */
export function todayIsoDate(now: Date = new Date()): string {
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())}`;
}

const relativeFormatter = new Intl.RelativeTimeFormat(LOCALE, { numeric: "auto" });
const DAY_MS = 86_400_000;

/**
 * "today", "yesterday", "5 days ago", "3 weeks ago", "4 months ago" -- for an ISO instant
 * (`SeatDto.lastActivityAt`). Whole days, counted from `now`; a future instant (clock skew)
 * reads as "today" rather than "in 2 hours". Callers put the exact date in a `title`.
 */
export function formatRelativeDays(isoInstant: string, now: Date = new Date()): string {
  const days = Math.max(0, Math.floor((now.getTime() - new Date(isoInstant).getTime()) / DAY_MS));
  if (days < 14) return relativeFormatter.format(-days, "day");
  if (days < 60) return relativeFormatter.format(-Math.floor(days / 7), "week");
  if (days < 730) return relativeFormatter.format(-Math.floor(days / 30), "month");
  return relativeFormatter.format(-Math.floor(days / 365), "year");
}
