/**
 * Copy of "Files shared outside your domain" on Security, its Home line and its finding chip (Drive sharing spec 2026-11-21
 * §3.5, §5, §6.4). One file, so a wording ruling changes one place. The spec's sentences are verbatim; the few the spec leaves
 * open (waiting, a failed load, "none" from a read that was not complete) follow its one rule: what Radar could not read is
 * never "none". No sentence here names a file: the endpoint carries no title and no id, and nothing here invents one.
 */
import type { DriveOwnerDto } from "../api/types";
import { formatLongDate } from "../format/date";

const NAME = "Radar";

/** The section's anchor, for Home's line, the chip and Ask Radar's step. */
export const DRIVE_SECTION_ID = "drive-sharing";
export const DRIVE_HREF = `/security#${DRIVE_SECTION_ID}`;

export const DRIVE_HEADING = "Files shared outside your domain";
export const DRIVE_INTRO =
  "From Google's Drive log: whose files were made public on the web, published to the web, made shareable with anyone who " +
  `has the link, or shared with people outside your domain in the last 30 days. ${NAME} never sees file names or contents, ` +
  "and changes no sharing.";

// ---- states (spec §3.5) ----

export const DRIVE_NOTHING =
  "No files were made public, published or shared outside your domain in the last 30 days, as far as Google's Drive log shows.";
/** No rows from a read that was cut short or did not cover every account: never "No files" (ruling in the Batch C report). */
export const DRIVE_NONE_SEEN =
  `Google's Drive log, as far as ${NAME} could read it, shows no file made public, published or shared outside your domain ` +
  "in the last 30 days.";

export function drivePartial(kinds: readonly string[]): string {
  const which = kinds.length > 0 ? ` (${kinds.join(", ")})` : "";
  return (
    `Google's Drive log had more sharing events than ${NAME} reads in one scan, or part of it could not be read${which}. ` +
    `The counts below are what ${NAME} read: there may be more.`
  );
}

export function driveRefused(reason: string | null): string {
  const answer = reason && reason.trim() ? ` (Google's answer: ${reason.trim()})` : "";
  return (
    `Google did not return its Drive log for your domain${answer}. Your edition may not include it, or the connected admin may ` +
    `not be allowed to see Drive reports. ${NAME} cannot say whether files were shared.`
  );
}

export const DRIVE_UNREAD = "Google's Drive log could not be read on this scan, so no sharing is shown. That does not mean there was none.";
export const DRIVE_WAITING = "The scan is still running. Drive sharing appears when it finishes.";
export const DRIVE_LOAD_FAILED = "Could not load Drive sharing right now. That does not mean no files were shared.";

/** "A, B and C". */
export function andList(items: readonly string[]): string {
  if (items.length <= 1) return items.join("");
  return `${items.slice(0, -1).join(", ")} and ${items[items.length - 1]}`;
}

export function driveNotCovered(skus: readonly string[]): string {
  return (
    `Accounts on ${andList(skus)} are not covered: Google's Drive log shows none of their own files' activity, though they ` +
    `used Drive. Files they own may have been shared without ${NAME} seeing it.`
  );
}

export function driveUnchecked(skus: readonly string[]): string {
  return `Accounts on ${andList(skus)} could not be checked on this scan: files they own may have been shared without ${NAME} seeing it.`;
}

/** Ruling 753: accounts on no licence Radar could check against the log, the backend's words (`AskText.driveUncoveredAccounts`). */
export function driveUncoveredAccounts(n: number): string {
  return n === 1
    ? `1 account could not be checked on this scan, since it holds no licence ${NAME} could check: files it owns may have been shared without ${NAME} seeing it.`
    : `${n} accounts could not be checked on this scan, since they hold no licence ${NAME} could check: files they own may have been shared without ${NAME} seeing it.`;
}

/** Spec §3.4, ruling 725: "none seen" with its reason, the backend's words (`AskText.driveNoSignal`). */
export function driveNoSignal(skus: readonly string[]): string {
  return `None seen for accounts on ${andList(skus)}: nobody on them used Drive in the last 30 days.`;
}

/** Under the list, always (spec §5), with the window's first day. */
export function driveHowToFind(windowStart: string | null): string {
  const before = windowStart ? formatLongDate(windowStart) : "the last 30 days";
  return (
    "To find a file, open Reporting, then Audit and investigation, then Drive log events in the Admin console, and filter by " +
    "the owner and the dates above: the file's name is there. The log shows sharing changes, not everything that is shared: a " +
    `file shared before ${before} is not counted, files owned outside your domain are not counted, and sharing with one of ` +
    "your groups that has outside members counts only when Google marks the file as shared outside. Google keeps this log for " +
    `6 months; ${NAME} reads the last 30 days.`
  );
}

export const DRIVE_SETTINGS_TEXT = "Your Drive settings allow sharing with anyone who has the link in some organisational units: ";
export const DRIVE_SETTINGS_LINK = "see Settings above";
export const DRIVE_SETTINGS_HREF = "#settings-audit";

// ---- the list (spec §5) ----

export const COL_OWNER = "Owner";
export const COL_PUBLIC = "Public on the web";
export const COL_LINK = "Anyone with the link";
export const COL_OUTSIDE = "Shared outside";
export const COL_WHEN = "When";
export const TABLE_LABEL = "Files shared outside your domain, by owner";

export const OWNER_UNMATCHED = `Accounts ${NAME} has no record of`;
export const SHARED_BY_NOBODY_NAMED = "Files in shared drives, changed by someone outside your domain or not named";
export const sharedDriveBy = (actor: string) => `Files in shared drives, changed by ${actor}`;

/** Who a row is about, in spec §5's words. A seat row without an address (the seat is gone) reads as unmatched. */
export function ownerLabel(r: Pick<DriveOwnerDto, "kind" | "email">): string {
  switch (r.kind) {
    case "SEAT":
      return r.email ?? OWNER_UNMATCHED;
    case "SHARED_DRIVE":
      return r.email ? sharedDriveBy(r.email) : SHARED_BY_NOBODY_NAMED;
    case "UNMATCHED":
      return OWNER_UNMATCHED;
  }
}

const plural = (n: number, one: string, many: string) => (n === 1 ? one : many);

/** A count, "at least {n}" on a PARTIAL read: a bare 0 there would read as none. */
export const count = (n: number, atLeast: boolean) => (atLeast ? `at least ${n}` : `${n}`);
export const publishedText = (p: number, atLeast: boolean) => `+${count(p, atLeast)} published`;

/** `gmail.com` and `googlemail.com` are people's own Google accounts, not a company. */
const PERSONAL = new Set(["gmail.com", "googlemail.com"]);
export const domainName = (d: string) => (PERSONAL.has(d.toLowerCase()) ? `${d} (personal Google accounts)` : d);

/** "acme.com, gmail.com (personal Google accounts) and 2 more"; empty with no domain. */
export function domainsText(domains: readonly string[], more: number): string {
  if (domains.length === 0) return "";
  return domains.map(domainName).join(", ") + (more > 0 ? ` and ${more} more` : "");
}

export const withDomains = (domains: readonly string[], more: number) => (domains.length > 0 ? `with ${domainsText(domains, more)}` : "");

/**
 * The notes under a row, each only above zero (spec §5). The folder notes speak of every file the row counts, whatever its kind,
 * so they use `viaFolder` and `folders` (ruling 722 keeps the open-only counts for the review). The members' note names the
 * members' own domains, never the ones files were shared with (ruling 726).
 */
export function rowNotes(r: DriveOwnerDto, atLeast: boolean): string[] {
  const notes: string[] = [];
  if (r.viaFolder > 0) notes.push(`${r.viaFolder} of them through a folder`);
  if (r.folders > 0) notes.push(`including ${r.folders} ${plural(r.folders, "folder", "folders")}: what is inside ${plural(r.folders, "it", "them")} is shared too`);
  if (r.restrictedAgain > 0) notes.push(`${r.restrictedAgain} since restricted again`);
  if (r.outsideMembers > 0) {
    const domains = r.memberDomains.length > 0 ? ` (${domainsText(r.memberDomains, r.moreMemberDomains)})` : "";
    notes.push(`Added ${count(r.outsideMembers, atLeast)} outside ${plural(r.outsideMembers, "person", "people")} to shared drives${domains}`);
  }
  return notes;
}

/** "with {domains}" beside the files count: the domains files were shared with only (ruling 726). */
export const fileDomainsText = (r: DriveOwnerDto) => (r.outsideFiles > 0 ? withDomains(r.outsideFileDomains, r.moreFileDomains) : "");

/** Files still open to anyone (ruling 738): a file restricted again, or counted under two kinds, is not "open" twice or at all. */
export const hasOpenFiles = (r: DriveOwnerDto) => r.openFiles > 0;

/**
 * "Changes from {first} to {last}" in the tenant's zone, "Changes on {day}" when they are one day (ruling 749): the row's dates
 * span every change it counts, restrictions included, so they are not called exposures.
 */
export function whenText(r: Pick<DriveOwnerDto, "firstOn" | "lastOn">): string {
  return r.firstOn === r.lastOn
    ? `Changes on ${formatLongDate(r.firstOn)}`
    : `Changes from ${formatLongDate(r.firstOn)} to ${formatLongDate(r.lastOn)}`;
}

export const SEE_REVIEW = "See the suggestion";
export const reviewHref = (id: string) => `/home?proposal=${encodeURIComponent(id)}`;

/** Ruling 387: the console's home, never a guessed deep link (live check 10 has not confirmed the Drive log's path). */
export const CONSOLE_HOME = "https://admin.google.com/";
export const OPEN_CONSOLE = "Open the Admin console";
export const NEW_TAB = " (opens in a new tab)";

// ---- Home ----

export const SEE_DRIVE = "See Drive sharing";
/** The `DRIVE_FILES_PUBLIC` chip (spec §6.4): "{n} {person/people} with files open to anyone". */
export const CHIP_ONE = "person with files open to anyone";
export const CHIP_MANY = "people with files open to anyone";
