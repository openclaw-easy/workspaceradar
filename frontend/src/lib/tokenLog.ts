/**
 * Copy of "App requests and recent access changes" on Security (token log spec 2026-11-21 §3, §5). One file, so a wording ruling
 * changes one place. The one rule: what Radar could not read is never "none". A part says "Nobody …" only when its own names were
 * read in full (ruling 824). No sentence names a person: the endpoint carries none (ruling 809).
 */
import type { TokenChangeDto, TokenNameRead, TokenRequestDto } from "../api/types";
import { formatLongDate } from "../format/date";

const NAME = "Radar";

export const TOKEN_SECTION_ID = "app-requests";

export const TOKEN_HEADING = "App requests and recent access changes";
export const TOKEN_INTRO =
  "From Google's token log, the 30 days before this scan: apps people in your domain asked to use, and apps people gave or " +
  `removed access to. ${NAME} never keeps or shows who asked, and changes no app access.`;

/** Ruling 833 (review M1): the days the read covers, so "the last 30 days" is never read as up to today. */
export function windowText(start: string | null, end: string | null): string | null {
  if (!start || !end) return null;
  return `From ${formatLongDate(start)} to ${formatLongDate(end)}, the day of this scan.`;
}

function span(start: string | null, end: string | null): string {
  return start && end ? `from ${formatLongDate(start)} to ${formatLongDate(end)}` : "in the 30 days before this scan";
}

// ---- whole-read states (spec §3) ----

export const TOKEN_WAITING = "The scan is still running. App requests appear when it finishes.";
export const TOKEN_UNREAD =
  "Google's token log could not be read on this scan, so nothing is shown here. That does not mean nobody asked for an app.";
export const TOKEN_LOAD_FAILED = "Could not load app requests right now. That does not mean nobody asked for an app.";

export function tokenRefused(reason: string | null): string {
  const answer = reason && reason.trim() ? ` (Google's answer: ${reason.trim()})` : "";
  return (
    `Google did not return its token log for your domain${answer}. The connected admin may not be allowed to see it, or your ` +
    `edition may not include it. ${NAME} cannot say whether anyone asked for an app.`
  );
}

// ---- requests ----

export const REQUESTS_HEADING = "Apps people asked for";
export function requestsNone(start: string | null, end: string | null): string {
  return `Nobody asked for an app ${span(start, end)}, as far as Google's token log shows.`;
}

/** Ruling 830 (review I1): requests Google logged without naming an app. Never "Nobody asked" while any exist. */
export function requestsUnattributed(n: number, rows: boolean): string {
  const what = `${number.format(n)} ${plural(n, "request", "requests")}`;
  return rows
    ? `Google's token log also has ${what} that named no app.`
    : `Google's token log has ${what} that named no app, so ${NAME} cannot say which apps were asked for.`;
}
export const REQUESTS_NONE_SEEN =
  `${NAME} read only part of Google's log of requests and found none in it. There may be requests it could not read.`;
export const REQUESTS_UNREAD = "Requests could not be read from Google's token log on this scan. That does not mean nobody asked.";
export const REQUESTS_PARTIAL =
  `Google's token log had more requests than ${NAME} reads in one scan. The numbers are what ${NAME} read: there may be more.`;
export const REQUESTS_HOW_TO_ANSWER =
  `${NAME} cannot see whether a request was answered. To answer one, open Security, then Access and data control, then API ` +
  "controls in the Admin console, and look under Apps pending review.";
export const COL_APP = "App";
export const COL_ASKED = "How many asked";
export const COL_LAST_ASKED = "Last asked";

// ---- access given or removed ----

export const CHANGES_HEADING = "Access given or removed";
export function changesNone(start: string | null, end: string | null): string {
  return `Nobody gave or removed access to an app ${span(start, end)}, as far as Google's token log shows.`;
}

/** Ruling 830: grants or removals Google logged without naming an app. Never "Nobody gave or removed" while any exist. */
export function changesUnattributed(n: number, rows: boolean): string {
  const what = `${number.format(n)} ${plural(n, "change", "changes")} of access`;
  return rows
    ? `Google's token log also has ${what} that named no app.`
    : `Google's token log has ${what} that named no app, so ${NAME} cannot say which apps they were.`;
}
/** Re-review N1: dated by the read's window, as every other sentence. */
export function changesNoneSeen(start: string | null, end: string | null): string {
  return `Google's token log, as far as ${NAME} could read it, shows no app given or removed access ${span(start, end)}.`;
}
export const GIVEN_UNREAD = "Access given could not be read from Google's token log on this scan. That does not mean there was none.";
export const REMOVED_UNREAD = "Access removed could not be read from Google's token log on this scan. That does not mean there was none.";
export const CHANGES_PARTIAL =
  `Google's token log had more changes than ${NAME} reads in one scan. The numbers are what ${NAME} read: there may be more.`;
export const CHANGES_NOTE =
  "This shows changes, not which apps are in use: Google's log of each app's calls exists only on some Enterprise and " +
  `Education editions, and ${NAME} does not read it.`;
export const COL_GIVEN = "Gave access";
export const COL_REMOVED = "Access removed";

export const UNNAMED_APP = "An app Google gives no name for";
export const TABLE_REQUESTS = "Apps people asked for, from Google's token log";
export const TABLE_CHANGES = "Apps given or removed access, from Google's token log";

const plural = (n: number, one: string, many: string) => (n === 1 ? one : many);
const number = new Intl.NumberFormat("en-GB");

export function isRead(state: TokenNameRead | null | undefined): boolean {
  return state === "READ" || state === "PARTIAL";
}

export function clientIdText(clientId: string | null): string | null {
  return clientId ? `Client ID: ${clientId}` : null;
}

/**
 * "3 people (4 requests)", "1 person", "2 requests" when Google named nobody; "at least" on a cut-short read, or when some requests
 * named nobody (ruling 831).
 */
export function askedText(r: Pick<TokenRequestDto, "people" | "requests" | "peopleAtLeast">, atLeast: boolean): string {
  const pre = atLeast ? "at least " : "";
  if (r.people <= 0) return `${pre}${number.format(r.requests)} ${plural(r.requests, "request", "requests")}`;
  const people = `${atLeast || r.peopleAtLeast ? "at least " : ""}${number.format(r.people)} ${plural(r.people, "person", "people")}`;
  return r.requests > r.people ? `${people} (${number.format(r.requests)} requests)` : people;
}

/** "2 people, last on 12 November 2026"; "Once, on …" when Google named nobody; empty when nothing was given. */
export function givenText(r: Pick<TokenChangeDto, "people" | "grants" | "lastGivenOn" | "peopleAtLeast">, atLeast: boolean): string {
  if (r.grants <= 0 || !r.lastGivenOn) return "";
  const pre = atLeast ? "at least " : "";
  const who = r.people > 0
    ? `${atLeast || r.peopleAtLeast ? "at least " : ""}${number.format(r.people)} ${plural(r.people, "person", "people")}`
    : `${pre}${number.format(r.grants)} ${plural(r.grants, "time", "times")}`;
  return `${who}, last on ${formatLongDate(r.lastGivenOn)}`;
}

/** "On 15 November 2026", "3 times, last on …"; empty when nothing was removed. No people count (ruling 810). */
export function removedText(r: Pick<TokenChangeDto, "removals" | "lastRemovedOn">, atLeast: boolean): string {
  if (r.removals <= 0 || !r.lastRemovedOn) return "";
  if (r.removals === 1 && !atLeast) return `On ${formatLongDate(r.lastRemovedOn)}`;
  return `${atLeast ? "at least " : ""}${number.format(r.removals)} ${plural(r.removals, "time", "times")}, last on ${formatLongDate(r.lastRemovedOn)}`;
}

export function moreAppsText(n: number): string {
  return `${number.format(n)} more ${plural(n, "app is", "apps are")} not shown.`;
}

export function lastAskedText(day: string): string {
  return formatLongDate(day);
}
