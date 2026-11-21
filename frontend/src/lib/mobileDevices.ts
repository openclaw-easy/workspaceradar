/**
 * Mobile devices spec 2026-11-21 §6: the words of Security's "Phones and tablets" and People's count, in one place. Plain
 * sentences; unknown is said as unknown, and an empty list is never "no phones" (ruling 1008): Google lists a device only while
 * mobile management is on.
 */
import type {
  DeviceAccountState,
  DeviceCompromised,
  DeviceEncryption,
  DeviceStatus,
  DeviceType,
  MobileDeviceCountsDto,
  MobileDeviceDto,
} from "../api/types";
import { formatLongDate } from "../format/date";

export const PHONES_SECTION_ID = "phones";
export const PHONES_HEADING = "Phones and tablets";
export const PHONES_INTRO =
  "Phones and tablets that Google lists for your people, from the Admin console's mobile device list. Radar only reads the list. It never approves, blocks or wipes a device.";
export const PHONES_OFFER =
  "Radar can show which phones and tablets still hold the work account of someone who has left, which ones Google marks as compromised, and which have not synced for 90 days. Google will ask you to let Radar see your mobile device list. Radar reads each device's type, model, system, status and last sync, never its serial number, IMEI or apps.";
export const PHONES_ALLOW = "Allow Radar to read phones and tablets";
export const PHONES_WAITING = "Radar reads your phones and tablets on your next scan.";
export const PHONES_PENDING = "The scan is still running. Phones and tablets appear when it finishes.";
export const PHONES_FAILED = "Radar could not read your phones and tablets on this scan. That does not mean there are none.";
export const PHONES_LOAD_FAILED = "We couldn't load phones and tablets. Reload to try again.";
export const PHONES_ALLOW_AGAIN = "Allow again";
export const PHONES_EMPTY =
  "Google lists no phones or tablets for your domain. Google lists a device only while mobile management is on in the Admin console (basic management is on by default), so this is not proof that no phone syncs work data.";
export const PHONES_PARTIAL = "Google's list was longer than Radar reads in one scan, so these are some of your devices, not all.";
/** Review M-2: a partial read for any other reason (a later page failed, the time ran out). */
export const PHONES_PARTIAL_OTHER = "Radar could not read all of Google's list on this scan, so these are some of your devices, not all.";

export function partialText(reason: string | null): string {
  return reason === "PAGE_CAP" ? PHONES_PARTIAL : PHONES_PARTIAL_OTHER;
}

/**
 * Review I-1: Google listed devices, but none belongs to an address in the directory (a contractor, a deleted account, or a list
 * without addresses). Never "Google lists none".
 */
export function noneMatchedText(seen: number, atLeast: boolean): string {
  const n = `${atLeast ? "at least " : ""}${seen} ${seen === 1 ? "phone or tablet" : "phones or tablets"}`;
  return `Google lists ${n}. None belongs to an address in your directory, so Radar cannot say whose ${seen === 1 ? "it is" : "they are"}.`;
}
export const PHONES_TABLE = "Phones and tablets";
export const COL_PERSON = "Person";
export const COL_DEVICE = "Device";
export const COL_STATUS = "Status";
export const COL_LAST_SYNC = "Last synced";
export const REVIEW_LINK = "See the review";
export const SHOW_ALL = (n: number) => `Show all ${n}`;
export const SHOW_FEWER = (n: number) => `Show the first ${n}`;

export type PhoneFilter = "attention" | "leavers" | "stale" | "pending" | "all";

export const FILTERS: Array<{ value: PhoneFilter; label: string }> = [
  { value: "attention", label: "Needs a look" },
  { value: "leavers", label: "Suspended or archived people" },
  { value: "stale", label: "Not synced for 90 days" },
  { value: "pending", label: "Waiting for approval" },
  { value: "all", label: "All devices" },
];

/** Leavers' devices, compromised ones and those waiting for approval: what the admin should look at first. */
export function needsLook(d: MobileDeviceDto): boolean {
  return d.onLeaver || d.compromised === "COMPROMISED" || d.status === "PENDING";
}

export function filtered(devices: MobileDeviceDto[], filter: PhoneFilter): MobileDeviceDto[] {
  switch (filter) {
    case "attention":
      return devices.filter(needsLook);
    case "leavers":
      return devices.filter((d) => d.accountState !== "ACTIVE");
    case "stale":
      return devices.filter((d) => d.stale);
    case "pending":
      return devices.filter((d) => d.status === "PENDING");
    default:
      return devices;
  }
}

/** The filter a screen opens on: "Needs a look" when something does, otherwise every device. */
export function initialFilter(devices: MobileDeviceDto[]): PhoneFilter {
  return devices.some(needsLook) ? "attention" : "all";
}

export function filterEmpty(filter: PhoneFilter): string {
  switch (filter) {
    case "attention":
      return "Nothing here needs a look: no suspended account's phone left unwiped, none marked compromised, none waiting.";
    case "leavers":
      return "No phone or tablet is listed for a suspended or archived person.";
    case "stale":
      return "Every device with a known last sync synced in the last 90 days.";
    case "pending":
      return "No device is waiting for approval.";
    default:
      return PHONES_EMPTY;
  }
}

const plural = (n: number, one: string, many: string) => `${n} ${n === 1 ? one : many}`;

/** The summary line: "4 phones or tablets for 3 people, read on 21 November 2026." With "at least" for a partial read. */
export function summaryText(c: MobileDeviceCountsDto, readOn: string | null): string {
  const least = c.atLeast ? "At least " : "";
  const devices = plural(c.devices, "phone or tablet", "phones or tablets");
  const people = plural(c.people, "person", "people");
  const day = readOn ? `, read on ${formatLongDate(readOn)}` : "";
  return `${least}${devices} for ${people}${day}.`;
}

/** The facts under the summary that the admin acts on, each only when above zero. */
export function factLines(c: MobileDeviceCountsDto): string[] {
  const least = c.atLeast ? "at least " : "";
  const lines: string[] = [];
  if (c.onLeavers > 0)
    lines.push(`${least}${plural(c.onLeavers, "device is", "devices are")} still listed for suspended or archived people and not wiped.`);
  if (c.compromised > 0) lines.push(`${least}${plural(c.compromised, "device is", "devices are")} marked compromised by Google (rooted or jailbroken).`);
  if (c.pending > 0) lines.push(`${least}${plural(c.pending, "device is", "devices are")} waiting for your approval in the Admin console.`);
  if (c.stale > 0) lines.push(`${least}${plural(c.stale, "device has", "devices have")} not synced for 90 days or more.`);
  if (c.notEncrypted > 0) lines.push(`${least}${plural(c.notEncrypted, "device is", "devices are")} not encrypted.`);
  if (c.unmatched > 0)
    lines.push(`${plural(c.unmatched, "device belongs", "devices belong")} to an address Radar does not find in your directory, so ${c.unmatched === 1 ? "it is" : "they are"} not listed here.`);
  return lines.map((l) => l.charAt(0).toUpperCase() + l.slice(1));
}

const TYPE: Record<DeviceType, string> = {
  ANDROID: "Android",
  IOS: "iPhone or iPad",
  GOOGLE_SYNC: "Google Sync",
  WINDOWS: "Windows",
  OTHER: "Other device",
};

/** "Pixel 8, Android 15": the model and system as the device reports them, else its kind. */
export function deviceText(d: MobileDeviceDto): string {
  const parts = [d.model, d.os].filter((p): p is string => typeof p === "string" && p.length > 0);
  return parts.length > 0 ? parts.join(", ") : TYPE[d.type] ?? TYPE.OTHER;
}

const STATUS: Record<DeviceStatus, string> = {
  APPROVED: "Approved",
  PENDING: "Waiting for approval",
  BLOCKED: "Blocked",
  WIPING: "Being wiped",
  WIPED: "Wiped",
  UNPROVISIONED: "No longer managed",
  UNKNOWN: "Status not known",
};

export function statusText(s: DeviceStatus): string {
  return STATUS[s] ?? STATUS.UNKNOWN;
}

/** The notes beside a device, worst first; unknown flags say nothing (never "fine"). */
export function deviceNotes(d: MobileDeviceDto): string[] {
  const notes: string[] = [];
  if (d.onLeaver) notes.push(d.accountState === "ARCHIVED" ? "Archived account, not wiped" : "Suspended account, not wiped");
  else if (d.accountState !== "ACTIVE") notes.push(accountText(d.accountState));
  if (d.compromised === "COMPROMISED") notes.push(compromisedText(d.compromised));
  if (d.encryption === "NOT_ENCRYPTED") notes.push(encryptionText(d.encryption));
  if (d.stale) notes.push("Not synced for 90 days");
  return notes;
}

export function accountText(s: DeviceAccountState): string {
  return s === "SUSPENDED" ? "Suspended account" : s === "ARCHIVED" ? "Archived account" : "Active account";
}

export function compromisedText(c: DeviceCompromised): string {
  return c === "COMPROMISED" ? "Marked compromised" : c === "NOT_COMPROMISED" ? "Not compromised" : "Not known";
}

export function encryptionText(e: DeviceEncryption): string {
  return e === "ENCRYPTED" ? "Encrypted" : e === "NOT_ENCRYPTED" ? "Not encrypted" : e === "UNSUPPORTED" ? "Encryption not supported" : "Not known";
}

export function lastSyncText(day: string | null): string {
  return day ? formatLongDate(day) : "Not known";
}

/** Google's refusal, by code: who can fix it. Never Google's message. */
export function refusedText(reason: string | null): string {
  if (reason === "PERMISSION_DENIED")
    return "Google refused to show Radar your phones and tablets: the permission is missing or was removed. Nothing is shown as fine.";
  if (reason?.includes("SERVICE_DISABLED") || reason?.includes("accessNotConfigured"))
    return "Google refused to show Radar your phones and tablets: the Admin SDK is turned off for Radar's project. That is ours to fix; nothing is shown as fine.";
  return "Google refused to show Radar your phones and tablets. Only an administrator with the mobile device privilege can see them. Nothing is shown as fine.";
}

/** People's line beside a seat (ruling 1018): only for a count above zero. */
export function seatDevicesText(n: number, atLeast: boolean): string {
  return `${atLeast ? "At least " : ""}${plural(n, "phone or tablet", "phones or tablets")}`;
}

export const reviewHref = (id: string) => `/home?proposal=${encodeURIComponent(id)}`;
