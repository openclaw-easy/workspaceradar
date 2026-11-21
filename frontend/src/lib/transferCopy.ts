/**
 * Data transfer spec (2026-11-21) §7: every word the app says about moving a leaver's files. Rule 8 shapes them: the dialog says
 * what moves, what does not, and that it cannot be undone, before anything is sent; afterwards a transfer reads as done only
 * when Google said "completed", and an answer Radar does not know is never read as done.
 */
import type { TransferDto, TransferStatus } from "../api/types";
import { formatShortDateTime } from "../format/date";

export const TRANSFER_BUTTON = "Transfer files…";
export const TRANSFER_CONFIRM = "Transfer files";

/** The dialog's title. */
export function transferTitle(email: string): string {
  return `Transfer ${email}'s files?`;
}

export const TRANSFER_WHAT_MOVES =
  "Google moves every file this person owns in My Drive, private and shared, to the colleague you choose. They arrive in a new folder in the colleague's My Drive and keep their sharing.";

export const TRANSFER_NOT_UNDONE = "This cannot be undone. Radar cannot move the files back.";

export const TRANSFER_RECIPIENT_LABEL = "Give the files to";

export const TRANSFER_RECIPIENT_HELP = "An active account in your domain. Radar does not choose one for you.";

export const TRANSFER_CALENDAR_LABEL = "Also transfer their future calendar events";

export const TRANSFER_CALENDAR_HELP =
  "Only future events with a guest or a room move. Google cancels their private events; past events and other calendars stay.";

export const TRANSFER_ACKNOWLEDGE = "I understand this cannot be undone.";

/** Ruling 1071: the order of the leaver steps, said where the admin chooses. */
export const TRANSFER_BEFORE_RELEASE =
  "Transfer before you release their licence: Google's documents do not say whether a transfer still works once the licence is gone.";

export const TRANSFER_SCOPE_NOTE =
  "The first time, Google will ask you to allow WorkspaceRadar to transfer data; you come straight back here.";

export const TRANSFER_NOT_PAID = "Transferring files is part of WorkspaceRadar Paid.";

export const TRANSFER_NO_RECIPIENTS = "No active account to give the files to was found on the latest scan.";

export const TRANSFER_LOAD_FAILED = "The transfer options didn't load. Close and try again.";

/** Ruling 1071: on a release of a seat whose transfer is not over. */
export const RELEASE_WAIT_FOR_TRANSFER =
  "A transfer of this person's files has not finished yet. Wait until it shows Completed: Google's documents do not say whether a transfer still works once the licence is gone.";

/** Why the server refused the dialog's request or options, in plain words. */
export function transferRefusalText(code: string | null | undefined): string {
  switch (code) {
    case "NOT_A_LEAVER":
      return "This account is not suspended on the latest scan, so its files are not offered for transfer.";
    case "IN_PROGRESS":
      return "A transfer of this person's files is already waiting or under way.";
    case "RECIPIENT_NOT_ELIGIBLE":
      return "That account is not active on the latest scan. Choose another.";
    case "NO_SCAN":
      return "Run a scan first: Radar checks both accounts on the latest scan.";
    case "ACTIONS_UNAVAILABLE":
    case "UNAVAILABLE":
      return "Transfers are switched off right now. Nothing was changed.";
    case "SIGN_IN_AGAIN":
      return "Another admin connected the app since you signed in. Sign in again; nothing was changed.";
    case "NOT_FOUND":
      return "This account is no longer on the latest scan.";
    default:
      return "The transfer could not be approved. Nothing was changed.";
  }
}

const LABEL: Record<TransferStatus, string> = {
  WAITING: "Waiting to start",
  REQUESTED: "Requested",
  IN_PROGRESS: "In progress",
  COMPLETED: "Completed",
  FAILED: "Failed",
  NOT_SENT: "Not sent",
  UNCONFIRMED: "Not confirmed",
  UNRECOGNISED: "Unknown",
};

/** The status chip's words. */
export function transferStatusLabel(s: TransferStatus): string {
  return LABEL[s];
}

/** The chip's colour: green only for Google's own "completed". */
export function transferStatusTone(s: TransferStatus): "success" | "error" | "warning" | "default" {
  if (s === "COMPLETED") return "success";
  if (s === "FAILED") return "error";
  if (s === "UNCONFIRMED" || s === "UNRECOGNISED") return "warning";
  return "default";
}

/** One sentence on where a transfer stands, and who it goes to. */
export function transferStatusText(t: TransferDto): string {
  const to = t.recipientEmail ? ` to ${t.recipientEmail}` : "";
  const checked = t.checkedAt ? ` Last checked ${formatShortDateTime(t.checkedAt)}.` : "";
  const what = t.includeCalendar ? "Files and future calendar events" : "Files";
  switch (t.status) {
    case "WAITING":
      return t.holdReason === "SCOPE_REQUIRED"
        ? `${what}${to}: waiting for Google's permission to transfer data.`
        : `${what}${to}: approved, waiting to start.`;
    case "REQUESTED":
      return `${what}${to}: Google accepted the request and has not started it yet.${checked}`;
    case "IN_PROGRESS":
      return `${what}${to}: Google is moving them. A large Drive can take a day or more.${checked}`;
    case "COMPLETED":
      return `${what}${to}: Google says the transfer is complete${t.finishedAt ? ` (${formatShortDateTime(t.finishedAt)})` : ""}.`;
    case "FAILED":
      return `${what}${to}: Google says the transfer failed. Check Data transfers in the Admin console.`;
    case "NOT_SENT":
      return `${what}${to}: nothing was asked of Google.`;
    case "UNCONFIRMED":
      return `${what}${to}: Google didn't confirm the request. Radar is not sending it again; it checks Google's list of transfers shortly.`;
    case "UNRECOGNISED":
      return `${what}${to}: Google's answer does not say whether it finished${t.googleStatus ? ` ("${t.googleStatus}")` : ""}. Check Data transfers in the Admin console.${checked}`;
  }
}
