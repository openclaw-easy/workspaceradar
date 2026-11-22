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
  "Google moves every file this person owns in My Drive, private and shared, to the colleague you choose. They arrive in a new folder in the colleague's My Drive.";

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

/** Ruling 1093: on a release of a seat whose transfer is not over, before it is approved. */
export const RELEASE_WAIT_FOR_TRANSFER =
  "A transfer of this person's files has not finished yet. If you approve, Radar waits until Google says the transfer is over before releasing the licence: Google's documents do not say whether a transfer still works once the licence is gone.";

/** Ruling 1093: an approved release held for its seat's transfer. */
export const RELEASE_HELD_FOR_TRANSFER =
  "Waiting for the transfer of this person's files to finish. The licence is released as soon as Google says the transfer is over, and at the latest 14 days after the transfer was requested, even without word from Google.";

/** Ruling 1100: on a release of a seat whose transfer closed with no word from Google. */
export const RELEASE_AFTER_UNRESOLVED =
  "Google never said whether the transfer of this person's files finished. Check Data transfers in the Admin console before you release the licence.";

/** Review I-3: an unconfirmed transfer action. No scan settles it; the transfer list does. */
export const TRANSFER_DIDNT_CONFIRM =
  "Google didn't confirm the request. Radar is not sending it again; it reads Google's list of transfers within minutes to tell whether it happened.";

/** Review I-3: an unconfirmed request that Google's list of transfers does not show. */
export const TRANSFER_NOT_LISTED_DETAIL =
  "Google didn't confirm the request, and its list of transfers does not show it. You can transfer again from the leaver checklist.";

/** Review I-3: Google no longer accepts the app's connection. */
export const TRANSFER_CREDENTIAL_REJECTED =
  "Google no longer accepts the app's connection, so nothing was sent. Reconnect Google Workspace, then transfer again from the leaver checklist.";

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
  REFUSED: "Refused",
  NOT_LISTED: "Not listed",
  UNCONFIRMED: "Not confirmed",
  UNRECOGNISED: "Unknown",
  UNRESOLVED: "No answer",
};

/** The status chip's words. */
export function transferStatusLabel(s: TransferStatus): string {
  return LABEL[s];
}

/** The chip's colour: green only for Google's own "completed". */
export function transferStatusTone(s: TransferStatus): "success" | "error" | "warning" | "default" {
  if (s === "COMPLETED") return "success";
  if (s === "FAILED" || s === "REFUSED" || s === "NOT_LISTED") return "error";
  if (s === "UNCONFIRMED" || s === "UNRECOGNISED" || s === "UNRESOLVED") return "warning";
  return "default";
}

/** One sentence on where a transfer stands, and who it goes to. */
export function transferStatusText(t: TransferDto): string {
  const to = t.recipientEmail ? ` to ${t.recipientEmail}` : "";
  const checked = t.checkedAt ? ` Last checked ${formatShortDateTime(t.checkedAt)}.` : "";
  const what = t.includeCalendar ? "Files and future calendar events" : "Files";
  switch (t.status) {
    case "WAITING": {
      // Ruling 1095: an approval that has not reached Google lapses; the row says when.
      const lapses = t.expiresAt ? ` If it has not started by ${formatShortDateTime(t.expiresAt)}, it lapses and nothing is sent.` : "";
      return t.holdReason === "SCOPE_REQUIRED"
        ? `${what}${to}: waiting for Google's permission to transfer data.${lapses}`
        : `${what}${to}: approved, waiting to start.${lapses}`;
    }
    case "REQUESTED":
      return `${what}${to}: Google accepted the request and has not started it yet.${checked}`;
    case "IN_PROGRESS":
      return `${what}${to}: Google is moving them. A large Drive can take a day or more.${checked}`;
    case "COMPLETED":
      return `${what}${to}: Google says the transfer is complete${t.finishedAt ? ` (${formatShortDateTime(t.finishedAt)})` : ""}.`;
    case "FAILED":
      return `${what}${to}: Google says the transfer failed. Check Data transfers in the Admin console.`;
    case "NOT_SENT":
      return `${what}${to}: nothing was asked of Google.${notSentWhy(t.reason)}`;
    case "REFUSED": {
      // Review I-2: Google was asked, and said no.
      const code = /^HTTP_(\d{3})$/.exec(t.reason ?? "")?.[1];
      return `${what}${to}: Google refused the request${code ? ` (${code})` : ""}. Nothing was transferred. The details are under Activity.`;
    }
    case "NOT_LISTED":
      return `${what}${to}: Google didn't confirm the request, and its list of transfers does not show it.`;
    case "UNRESOLVED":
      // Ruling 1100: no word from Google in 14 days. It no longer holds the licence; the admin checks and may transfer again.
      return `${what}${to}: Google did not say within 14 days whether the transfer finished. Check Data transfers in the Admin console; you can transfer again.`;
    case "UNCONFIRMED":
      return `${what}${to}: Google didn't confirm the request. Radar is not sending it again; it checks Google's list of transfers shortly.`;
    case "UNRECOGNISED":
      // Ruling 1090: Google's overall "completed" beside an application that says otherwise is not done.
      if (t.googleStatus?.toLowerCase() === "completed") {
        const other = [t.driveStatus && `Drive "${t.driveStatus}"`, t.calendarStatus && `Calendar "${t.calendarStatus}"`].filter(Boolean).join(", ");
        return `${what}${to}: Google says the transfer is complete, but not for every part (${other}). Check Data transfers in the Admin console.${checked}`;
      }
      return t.googleStatus
        ? `${what}${to}: Google's answer does not say whether it finished ("${t.googleStatus}"). Check Data transfers in the Admin console.${checked}`
        : `${what}${to}: Google no longer lists this transfer, so Radar cannot tell whether it finished. Check Data transfers in the Admin console.${checked}`;
  }
}

/** Why nothing was asked of Google, when the action says (a skip's reason), as a sentence after the status. */
function notSentWhy(reason: string | null | undefined): string {
  switch (reason) {
    case "SOURCE_NOT_SUSPENDED":
      return " The account was no longer suspended when Radar looked.";
    case "SOURCE_ARCHIVED":
      return " The account had been archived when Radar looked.";
    case "RECIPIENT_NOT_ACTIVE":
      return " The colleague's account was suspended or archived when Radar looked.";
    case "RECIPIENT_GONE":
    case "USER_GONE":
    case "SEAT_GONE":
      return " One of the two accounts no longer exists.";
    case "TRANSFER_IN_PROGRESS":
      return " Google already had a transfer of these files under way.";
    case "DATA_TRANSFER_OFF":
      return " Transfers were switched off.";
    case "LAPSED":
      return " The approval lapsed before it could run.";
    default:
      return "";
  }
}
