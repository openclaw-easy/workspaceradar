/**
 * Scheduled actions (spec 2026-11-21 §1.3, §5.1): what the When group can hand back, and which date that is. Pure: the window is
 * the server's (`GET /schedule-options`), and nothing here guesses one.
 */
import type { ScheduleOptions } from "../api/client";
import type { ProposalDto, ScheduleOptionsDto } from "../api/types";
import { formatMoney } from "../format/money";

/** "14.40 EUR", or null with no figure: the cost-of-waiting sentence needs one (ruling 608). */
export function monthlyFigure(p: Pick<ProposalDto, "monthlyMinor" | "currency" | "realisable">): string | null {
  if (p.monthlyMinor === null || p.currency === null || p.realisable === "NONE") return null;
  return `${formatMoney({ minorUnits: p.monthlyMinor, currency: p.currency })} ${p.currency}`;
}

/** What the admin chose; null is nothing chosen yet (the confirm button waits). */
export type When = { kind: "now" } | { kind: "beforeRenewal" } | { kind: "date"; date: string } | null;

export type OptionsState = { kind: "loading" } | ScheduleOptions;

/** Whether [date] lies inside the server's window, both ends included. ISO dates compare as strings. */
export function inWindow(date: string, o: Pick<ScheduleOptionsDto, "earliest" | "latest">): boolean {
  return /^\d{4}-\d{2}-\d{2}$/.test(date) && date >= o.earliest && date <= o.latest;
}

/**
 * The date [when] asks for: `undefined` for Now, a date inside the window, or `null` when nothing that can be sent is chosen
 * (nothing chosen, the options not read, a date outside the window, or the renewal choice no longer offered).
 */
export function chosenDate(when: When, options: OptionsState, offerBeforeRenewal: boolean): string | null | undefined {
  if (when === null) return null;
  if (when.kind === "now") return undefined;
  if (options.kind !== "ok") return null;
  const o = options.options;
  if (when.kind === "beforeRenewal") return offerBeforeRenewal && o.beforeRenewal && inWindow(o.beforeRenewal, o) ? o.beforeRenewal : null;
  return inWindow(when.date, o) ? when.date : null;
}
