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

// ---- scheduled actions (spec 2026-11-21 §5) ----
//
// A scheduled date (`scheduledFor`) is a wire `LocalDate` like `renewalDate`, so it is formatted pinned to UTC as above: the day
// the server said. A due time, a run-by time or the moment a date was set is an instant, and is shown in the zone the date was
// set in (`ScheduleDto.zone`), never the browser's: "06:00 (Europe/Berlin)" must mean 06:00 in Berlin on every machine.

const weekdayFormatter = new Intl.DateTimeFormat(LOCALE, { weekday: "long", timeZone: "UTC" });

const mediumDateFormatter = new Intl.DateTimeFormat(LOCALE, { day: "numeric", month: "short", year: "numeric", timeZone: "UTC" });

/** "Tuesday 15 December 2026": a scheduled date in the dialog and on the card (en-GB's own form has a comma the spec's has not). */
export function formatWeekdayDate(isoDate: string): string {
  return `${weekdayFormatter.format(parseIsoDate(isoDate))} ${formatLongDate(isoDate)}`;
}

/** "15 Dec 2026": a scheduled date in a chip or a table, where the year still matters. */
export function formatMediumDate(isoDate: string): string {
  return mediumDateFormatter.format(parseIsoDate(isoDate));
}

/** A formatter for [zone], or null when this browser does not know the zone (its ICU may lag the server's tz data). */
function inZone(zone: string, options: Intl.DateTimeFormatOptions): Intl.DateTimeFormat | null {
  try {
    return new Intl.DateTimeFormat(LOCALE, { ...options, timeZone: zone });
  } catch {
    return null;
  }
}

const TIME: Intl.DateTimeFormatOptions = { hour: "2-digit", minute: "2-digit", hourCycle: "h23" };

/** The calendar date of [isoInstant] in [zone], as `YYYY-MM-DD`; in UTC when the zone is unknown here. */
export function isoDateIn(isoInstant: string, zone: string): string {
  const f = inZone(zone, { year: "numeric", month: "2-digit", day: "2-digit" }) ?? new Intl.DateTimeFormat(LOCALE, { year: "numeric", month: "2-digit", day: "2-digit", timeZone: "UTC" });
  const parts = Object.fromEntries(f.formatToParts(new Date(isoInstant)).map((p) => [p.type, p.value]));
  return `${parts.year}-${parts.month}-${parts.day}`;
}

/**
 * "06:00 (Europe/Berlin)": the time of [isoInstant] in [zone], labelled with the zone. A zone this browser does not know is
 * shown in UTC and labelled so, never in the viewer's own zone.
 */
export function formatTimeIn(isoInstant: string, zone: string): string {
  const f = inZone(zone, TIME);
  return f ? `${f.format(new Date(isoInstant))} (${zone})` : `${new Intl.DateTimeFormat(LOCALE, { ...TIME, timeZone: "UTC" }).format(new Date(isoInstant))} (UTC)`;
}

/** "18 December 2026, 06:00 (Europe/Berlin)": a moment in [zone], with its date. */
export function formatDateTimeIn(isoInstant: string, zone: string): string {
  return `${formatLongDate(isoDateIn(isoInstant, zone))}, ${formatTimeIn(isoInstant, zone)}`;
}
