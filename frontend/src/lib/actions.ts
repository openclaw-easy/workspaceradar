/**
 * The words for an approved action (agent spec §4.7): what the admin is told before they confirm,
 * while Google answers, and after. Rule 8 shapes every line: a change happened only if Google
 * confirmed it or a later scan showed it (and then the line says which), and a failure or an
 * unclear outcome never reads as success.
 *
 * Figures come from the DTO's minor units through the one formatter, never from text (Rule 9).
 * Every string here reaches the screen, so every dash is a real one.
 */
import type {
  ActionDto,
  HoldReason,
  PlanType,
  ProposalDecision,
  ProposalDto,
  ProposalKind,
  ProposalState,
  ScheduleDto,
  TransferDto,
} from "../api/types";
import { fetchJson, type FetchResult } from "../api/client";
import { formatLongDate } from "../format/date";
import {
  RELEASE_HELD_FOR_TRANSFER,
  TRANSFER_CREDENTIAL_REJECTED,
  TRANSFER_DIDNT_CONFIRM,
  TRANSFER_NOT_LISTED_DETAIL,
  transferStatusLabel,
  transferStatusText,
  transferStatusTone,
} from "./transferCopy";
import { SECURITY_GRANT_PARTIAL, SECURITY_GRANT_PARTIAL_FROM_SETTINGS } from "./securityCopy";
import { GROUPS_GRANT_PARTIAL } from "./groupsCopy";
import { formatMoney } from "../format/money";
import { DECIDED_TEXT, proposalStateText, SIGN_IN_AGAIN_TEXT } from "./agent";
import { NOT_PAID_TEXT, PLAN_CHANGED_TEXT, SCHEDULE_MISSED_TEXT, scheduledHoldText, scheduledText } from "./scheduleCopy";

/** What an approval came to: the proposal's state, its hold, and the newest action's outcome. */
export type ApproveResult = {
  state: ProposalState;
  holdReason: HoldReason | null;
  outcome: ActionDto["outcome"] | null;
  reason: string | null;
  /** Scheduled actions spec §5.2: the date it waits for, while it is an approval with one; absent or null otherwise. */
  schedule?: ScheduleDto | null;
};

const HOLD: Record<HoldReason, string> = {
  SCOPE_REQUIRED: "Waiting for Google's permission to suspend users.",
  RATE_LIMITED: "Waiting: I make at most 50 changes a day in one domain, so this one waits its turn.",
  SCAN_STALE: "Waiting for a fresh scan: the last one is more than 8 days old. Run a scan and I'll carry on.",
  UNKNOWN_OUTCOME: "Google didn't confirm. I'm not retrying; the next scan will tell whether it happened.",
  NOT_PAID: NOT_PAID_TEXT,
  PLAN_CHANGED: PLAN_CHANGED_TEXT,
  SCHEDULE_MISSED: SCHEDULE_MISSED_TEXT,
  TRANSFER_UNFINISHED: RELEASE_HELD_FOR_TRANSFER,
};

/** Why an approved proposal is waiting, in plain words. */
export function holdText(h: HoldReason): string {
  return HOLD[h];
}

/** An unknown outcome: no answer, a 5xx, or a run that died. Google may have answered, so never "didn't answer". */
const DIDNT_CONFIRM = "Google didn't confirm it. The next scan will tell whether it happened.";

/**
 * A FAILED proposal cannot be approved again: it frees its key, and the agent proposes the same
 * change after a scan while the finding behind it is still open.
 */
const AGAIN = "if it still applies, I'll propose it again after the next scan.";

const capitalise = (s: string) => s.charAt(0).toUpperCase() + s.slice(1);

/** The code of an `HTTP_<n>` reason, or null. */
function httpCode(reason: string | null): string | null {
  const m = reason === null ? null : /^HTTP_(\d{3})$/.exec(reason);
  return m ? m[1] : null;
}

/** The grant is gone (revoked, or expired): only the admin can fix it, and waiting will not. */
const RECONNECT = `Google no longer accepts the app's connection. Reconnect Google Workspace; ${AGAIN}`;

function credentialRejected(reason: string | null): boolean {
  return reason === "CREDENTIAL_REJECTED" || reason === "PRECHECK_CREDENTIAL_REJECTED";
}

function failedDetail(reason: string | null): string {
  if (credentialRejected(reason)) return RECONNECT;
  // Settled by a scan (ruling 24): the write was unconfirmed and the scan showed it had not happened. Any kind, so no "licence".
  if (reason === "UNKNOWN_OUTCOME_UNSETTLED") return `Google didn't confirm it at the time, and the next scan showed it had not happened. ${capitalise(AGAIN)}`;
  if (reason === "UNREACHABLE") return "Google could not be reached. Nothing changed.";
  if (reason === "DRIVE_NOT_TRANSFERABLE") return "Google does not offer Drive for transfer in this domain. Nothing was sent.";
  if (reason === "CALENDAR_NOT_TRANSFERABLE") return "Google does not offer Calendar for transfer in this domain. Nothing was sent; approve it again without the calendar.";
  if (reason === "PRECHECK_TOO_MANY_TRANSFERS") return "Google lists too many earlier transfers of these files to check them all, so I did nothing. Check Data transfers in the Admin console.";
  if (reason === "AUTO_LICENSING_ON") return `Google refused because automatic licensing looks to be on: while it is on, no app can remove one person's licence. Nothing changed. Turn it off in the Admin console under Billing, Licence settings; if that page says you have no access, add the free Cloud Identity edition first, which opens it. Then, ${AGAIN}`;
  if (reason !== null && reason.startsWith("PRECHECK_")) return "I could not check the current state first, so I did nothing.";
  const code = httpCode(reason);
  if (code === "403") return "Google refused: permission denied. Nothing changed.";
  if (code === "404") return "Google answered not found. Nothing changed.";
  if (code !== null) return `Google refused (${code}). Nothing changed.`;
  return "Something went wrong. Nothing changed.";
}

/** Every reason the executor skips with (`ActionExecutor`: the in-lock skips and the precondition read), as a clause. */
const SKIPPED_WHEN_LOOKED: Record<string, string> = {
  LICENCE_NOT_ASSIGNED: "the licence was no longer assigned when I looked",
  LICENCE_ALREADY_ASSIGNED: "the licence was already assigned when I looked",
  ALREADY_SUSPENDED: "the account was already suspended when I looked",
  NOT_SUSPENDED: "the account was not suspended when I looked",
  USER_GONE: "the account no longer exists",
  SEAT_GONE: "the account no longer exists",
  FINDING_RESOLVED: "the situation had already changed",
  PRODUCT_UNKNOWN: "I could not tell which Google product the licence belongs to",
  SEAT_IS_ADMIN: "the account now holds an admin role",
  USER_IS_ADMIN: "the account holds an admin role",
  SEAT_IS_CONNECTED_ADMIN: "this is the account connected to the app",
  SEAT_ACTIVE: "the account has been active since",
  SEAT_NOT_JUDGED: "the latest scan could not judge this account",
  SEAT_NOT_ELIGIBLE: "the account no longer qualifies",
  USER_ADDRESS_CHANGED: "the account's address has changed, so it may not be the same person",
  SUSPENSIONS_OFF: "suspending accounts is switched off for now",
  // Data transfer spec §4: the transfer's own skips.
  SOURCE_NOT_SUSPENDED: "the account was no longer suspended when I looked",
  RECIPIENT_NOT_ACTIVE: "the account chosen for the files was suspended or archived when I looked",
  RECIPIENT_GONE: "the account chosen for the files no longer exists",
  RECIPIENT_ADDRESS_CHANGED: "the address of the account chosen for the files has changed",
  TRANSFER_IN_PROGRESS: "a transfer of these files was already under way at Google",
  TRANSFER_NOT_RECORDED: "the transfer's recipient was not recorded",
  DATA_TRANSFER_OFF: "transferring files is switched off for now",
  SOURCE_ARCHIVED: "the account had been archived when I looked",
};

function skippedClause(reason: string | null): string | null {
  return reason !== null && Object.hasOwn(SKIPPED_WHEN_LOOKED, reason) ? SKIPPED_WHEN_LOOKED[reason] : null;
}

function skippedDetail(reason: string | null): string {
  const clause = skippedClause(reason);
  return clause === null ? "The situation had already changed by the time it ran." : `${capitalise(clause)}.`;
}

/** A DONE row settled because the seat is gone from the domain (ruling 26): whether the change landed cannot be told. */
function seatGone(a: Pick<ActionDto, "outcome" | "reason">): boolean {
  return a.outcome === "DONE" && a.reason === "SETTLED_BY_SCAN_SEAT_GONE";
}

/**
 * A DONE row says how it is known: Google's answer (no reason), a later scan that saw the change (ruling 24),
 * or a later scan that no longer saw the account at all (ruling 26).
 */
function doneDetail(reason: string | null): string | null {
  switch (reason) {
    case "SETTLED_BY_SCAN":
      return "Google didn't confirm it at the time; the next scan showed the change landed.";
    case "SETTLED_BY_SCAN_SEAT_GONE":
      return "The account is no longer in your domain, so there is nothing left to change; whether this change landed cannot be told.";
    default:
      return null;
  }
}

/** An action's outcome as a chip label, a tone and, where there is one, the reason in words. */
export function actionOutcomeText(a: Pick<ActionDto, "outcome" | "reason"> & { kind?: ProposalKind; transfer?: TransferDto }): {
  label: string;
  tone: "success" | "warning" | "error" | "default";
  detail: string | null;
} {
  // Data transfer spec §7.3: an accepted transfer is not a done one. It says where it stands, green only on Google's "completed".
  if (a.kind === "TRANSFER_DATA" && a.outcome === "DONE") {
    if (a.transfer) return { label: transferStatusLabel(a.transfer.status), tone: transferStatusTone(a.transfer.status), detail: transferStatusText(a.transfer) };
    return { label: "Requested", tone: "default", detail: "Google accepted the request. Only Google's own \"completed\" means the files have moved." };
  }
  // Review I-3: no scan settles a transfer and Radar never proposes one, so neither is promised.
  if (a.kind === "TRANSFER_DATA" && a.outcome === "UNKNOWN_OUTCOME") return { label: "Unconfirmed", tone: "warning", detail: TRANSFER_DIDNT_CONFIRM };
  if (a.kind === "TRANSFER_DATA" && a.outcome === "FAILED") {
    if (a.reason === "UNKNOWN_OUTCOME_UNSETTLED") return { label: "Not listed", tone: "error", detail: TRANSFER_NOT_LISTED_DETAIL };
    if (credentialRejected(a.reason)) return { label: "Failed", tone: "error", detail: TRANSFER_CREDENTIAL_REJECTED };
    if (a.reason === "CLAIM_LOST") return { label: "Failed", tone: "error", detail: "The run was interrupted before the request, so nothing was sent. You can transfer again from the leaver checklist." };
    const code = httpCode(a.reason);
    if (code !== null) return { label: "Refused", tone: "error", detail: `Google refused the request (${code}). Nothing was transferred. You can transfer again from the leaver checklist.` };
  }
  switch (a.outcome) {
    case "DONE":
      // Settled only because the account is gone: not a confirmed change, so neither "Done" nor green.
      if (seatGone(a)) return { label: "Account gone", tone: "default", detail: doneDetail(a.reason) };
      return { label: "Done", tone: "success", detail: doneDetail(a.reason) };
    case "FAILED":
      return { label: "Failed", tone: "error", detail: failedDetail(a.reason) };
    case "SKIPPED_CHANGED":
      return { label: "Skipped", tone: "default", detail: skippedDetail(a.reason) };
    case "UNKNOWN_OUTCOME":
      return { label: "Unconfirmed", tone: "warning", detail: DIDNT_CONFIRM };
    case "RUNNING":
      return { label: "Working", tone: "default", detail: null };
  }
}

/**
 * What an action is about; an undo says so. In the past tense only when the change is known to
 * have landed (Rule 8): a failed, skipped, unconfirmed or running action, or one settled only
 * because the account is gone, is named, never described as done.
 */
export function actionTitle(a: Pick<ActionDto, "kind" | "skuName" | "outcome" | "reason">): string {
  const licence = a.skuName ? `the ${a.skuName} licence` : "the licence";
  const landed = a.outcome === "DONE" && !seatGone(a);
  switch (a.kind) {
    case "RELEASE_LICENCE":
      return landed ? `Released ${licence}` : `Release of ${licence}`;
    case "SUSPEND_USER":
      return landed ? "Suspended the account" : "Suspension of the account";
    case "REASSIGN_LICENCE":
      return landed ? `Re-assigned ${licence} (undo)` : `Re-assignment of ${licence} (undo)`;
    case "UNSUSPEND_USER":
      return landed ? "Unsuspended the account (undo)" : "Unsuspension of the account (undo)";
    case "REVIEW":
      return "Review";
    // Data transfer spec §7.3: done means Google accepted the request, never that the files have moved.
    case "TRANSFER_DATA":
      return landed ? "Asked Google to transfer the files" : "Transfer of the files";
  }
}

function doneText(kind: ProposalKind): string {
  switch (kind) {
    case "RELEASE_LICENCE":
      return "Done. The licence is released; Google confirmed it.";
    case "SUSPEND_USER":
      return "Done. The account is suspended; Google confirmed it.";
    case "REASSIGN_LICENCE":
      return "Done. The licence is assigned again; Google confirmed it.";
    case "UNSUSPEND_USER":
      return "Done. The account is unsuspended; Google confirmed it.";
    case "REVIEW":
      return "Done.";
    case "TRANSFER_DATA":
      return "Requested. Google accepted the transfer; the leaver checklist shows when it is complete.";
  }
}

/** What the admin reads under a card once they approved: the outcome in a sentence. */
export function approveResultText(r: ApproveResult, kind: ProposalKind): string {
  // A scheduled approval's hold is worded with its own dates (spec §5.2); waiting for its date is not "still working on it".
  if (r.holdReason !== null) return (r.schedule && scheduledHoldText(r.holdReason, r.schedule)) || holdText(r.holdReason);
  if (r.state === "APPROVED" && r.schedule && r.outcome === null) return scheduledText(kind, r.schedule);
  switch (r.outcome) {
    case "DONE": {
      const settled = doneDetail(r.reason);
      if (settled === null) return doneText(kind);
      // Seat gone: nothing says the change landed, so the sentence does not open with "Done".
      return r.reason === "SETTLED_BY_SCAN_SEAT_GONE" ? settled : `Done. ${settled}`;
    }
    case "FAILED":
      return httpCode(r.reason) === "403"
        ? `Google refused (403). Nothing changed. Check the app's permissions in your Admin console; ${AGAIN}`
        : `Failed. ${failedDetail(r.reason)}`;
    case "SKIPPED_CHANGED":
      return `Skipped: ${skippedClause(r.reason) ?? "the seat changed first"}. Nothing changed.`;
    case "UNKNOWN_OUTCOME":
      return holdText("UNKNOWN_OUTCOME");
    default:
      break;
  }
  if (r.state === "FAILED") return `Failed. ${failedDetail(r.reason)}`;
  if (r.state === "APPROVED") return "Approved. Still working on it; it will show under Activity when done.";
  return `${proposalStateText(r.state)}.`;
}

/**
 * The one thing the admin can do about an outcome, as a link beside it: grant the missing
 * permission on Google's screen, or reconnect when Google rejected the app's connection.
 * Null when there is nothing to do but read.
 */
export function approveResultLink(r: ApproveResult, grantUrl: string | null): { href: string; label: string } | null {
  if (r.holdReason === "SCOPE_REQUIRED") return grantUrl ? { href: grantUrl, label: "Allow in Google" } : null;
  if (r.holdReason === null && (r.outcome === "FAILED" || r.state === "FAILED") && credentialRejected(r.reason)) {
    return { href: "/oauth2/authorize", label: "Reconnect Google Workspace" };
  }
  return null;
}

/** What an approval is while Google has not yet answered. */
export const STILL_RUNNING: ApproveResult = { state: "APPROVED", holdReason: null, outcome: null, reason: null };

/** How a proposal ended (or that it is held), from its state, its hold and its newest action. */
export function proposalResult(p: ProposalDto): ApproveResult {
  const result: ApproveResult = { state: p.state, holdReason: p.holdReason, outcome: p.latestAction?.outcome ?? null, reason: p.latestAction?.reason ?? null };
  // Only an approval still waiting for its date carries it: not a row that ran, nor one whose call has started on the day.
  return waitsForDate(p) ? { ...result, schedule: p.schedule } : result;
}

/** An outcome that means the call to Google has started: the row is under way, not waiting for a date. */
const STARTED: ReadonlyArray<ActionDto["outcome"] | null | undefined> = ["RUNNING", "UNKNOWN_OUTCOME"];

/**
 * An approval that waits for its date (spec §3.1): approved with a schedule, and nothing started on the day yet. A row whose call
 * is running, or whose outcome Google did not confirm, is under way: it shows no date and offers neither Change date nor Run now.
 * The one predicate for the card, Home's split, `settled`, `isScheduled` and Activity (Batch C review item 1).
 */
export function waitsForDate(p: Pick<ProposalDto, "state" | "holdReason" | "schedule" | "latestAction">): boolean {
  return p.state === "APPROVED" && p.schedule != null && p.holdReason !== "UNKNOWN_OUTCOME" && !STARTED.includes(p.latestAction?.outcome);
}

/** An approval that waits for its date: nothing ran, so the card goes and the row is listed under Scheduled instead. */
export function isScheduled(r: ApproveResult | undefined): boolean {
  return r !== undefined && r.state === "APPROVED" && r.schedule != null && r.holdReason !== "UNKNOWN_OUTCOME" && !STARTED.includes(r.outcome);
}

/**
 * A `SCOPE_REQUIRED` hold stays on the row until the runner next looks at it, so just after the
 * permission was granted (`canSuspend`) it no longer says anything true: no one is waiting for
 * Google's permission any more, and "Allow in Google" would send the admin back for nothing.
 */
function scopeHoldIsOver(p: Pick<ProposalDto, "holdReason">, canSuspend: boolean): boolean {
  return p.holdReason === "SCOPE_REQUIRED" && canSuspend;
}

/** What an approval read back from the server stands at, on a screen that knows whether the permission is held. */
export function approvedResult(p: ProposalDto, canSuspend: boolean): ApproveResult {
  return scopeHoldIsOver(p, canSuspend) ? STILL_RUNNING : proposalResult(p);
}

/** Whether there is anything more to wait for on an approval opened again, rather than just approved. */
export function settledOnReturn(p: ProposalDto, canSuspend: boolean): boolean {
  return settled(p) && !scopeHoldIsOver(p, canSuspend);
}

/** Where to grant the missing permission and come back to this proposal: the same address the server gives (`AgentController.grantUrl`). */
export function grantUrlFor(proposalId: string): string {
  return `/oauth2/grant?return=${encodeURIComponent(`/home?proposal=${proposalId}`)}`;
}

/**
 * Settings audit spec §5 (ruling 509): which Google permission `/oauth2/grant` asks for. No `feature` is DIRECTORY_WRITE, so
 * its links keep the shape already sent in emails.
 */
export type GrantFeature = "DIRECTORY_WRITE" | "SECURITY_READ" | "ALERT_CENTER" | "DEVICES_READ" | "GROUPS_READ" | "DATA_TRANSFER";

/** `/oauth2/grant` for [feature], back to [returnPath]. Always built here, never taken from a server answer. */
export function featureGrantUrl(feature: GrantFeature, returnPath: string): string {
  const back = `return=${encodeURIComponent(returnPath)}`;
  return feature === "DIRECTORY_WRITE" ? `/oauth2/grant?${back}` : `/oauth2/grant?feature=${feature}&${back}`;
}

/** Alert center spec §6: Security's "Google's alerts" offer, back to its own section, marked (its return trip is told apart). */
export const ALERT_CENTER_GRANT_URL = featureGrantUrl("ALERT_CENTER", "/security?grant=ALERT_CENTER#google-alerts");

/** Alert center spec §6: the permission screen came back without the alerts box ticked. */
export const ALERT_GRANT_PARTIAL =
  "Google stored the permission without access to your domain's alerts. Allow it again and leave the box ticked.";

/** Spec §4.1: Security's offer, and every "Allow" / "Grant again" in its settings section. */
export const SECURITY_READ_GRANT_URL = featureGrantUrl("SECURITY_READ", "/security#settings-audit");

/** Groups audit spec §5.3: Security's "Groups" offer, and its "Allow" again. Always the app's own address. */
export const GROUPS_READ_GRANT_URL = featureGrantUrl("GROUPS_READ", "/security?grant=GROUPS_READ#groups");

/**
 * The return trip's marker for a grant whose screen does not say which permission it asked for (Settings has both):
 * `?grant=SECURITY_READ` beside `granted` / `grant_error` (ruling 552).
 */
export const GRANT_MARK = "grant";

/** Settings' permission line: back to Settings, marked, so a partial grant is told in the read permission's words. */
export const SECURITY_READ_GRANT_URL_FROM_SETTINGS = featureGrantUrl("SECURITY_READ", `/settings?${GRANT_MARK}=SECURITY_READ`);

/**
 * Mobile devices spec §7: Security's "Phones and tablets" offer. Marked (`?grant=DEVICES_READ`), so only that section takes the
 * return trip's notice, never the settings section on the same screen.
 */
export const DEVICES_READ_GRANT_URL = featureGrantUrl("DEVICES_READ", `/security?${GRANT_MARK}=DEVICES_READ#phones`);

/** The device grant came back without its one scope: nothing about phones is read. */
export const DEVICES_GRANT_PARTIAL =
  "Radar was not allowed to read phones and tablets, so nothing about them is shown. You can allow it again from this section.";

/** Trying the permission again, from a return trip that says it failed: back to the same proposal, or to Home. */
export function grantRetryUrl(proposalId: string | null): string {
  return proposalId === null ? `/oauth2/grant?return=${encodeURIComponent("/home")}` : grantUrlFor(proposalId);
}

/**
 * A write that may have landed though the answer doesn't say so: no answer at all, a 5xx from
 * anywhere on the way, or a 2xx whose body can't be read. The server may have committed it, so
 * saying "nothing was approved" would be a claim this browser can't make (Rule 8).
 */
export function outcomeUnknown(result: FetchResult<unknown>): boolean {
  if (result.kind === "ok") return true;
  return result.kind === "error" && (result.status === 0 || result.status >= 500 || (result.status >= 200 && result.status < 300));
}

export const SIGNED_OUT_NOT_APPROVED = "Your session has ended, so nothing was approved. Reload the page to sign in again.";
export const SIGNED_OUT_NOT_SAVED = "Your session has ended, so nothing was saved. Reload the page to sign in again.";
export const CHECKING_APPROVAL = "I couldn't confirm that. Checking whether it went through.";
export const NOT_APPROVED_AFTER_CHECK = "That didn't go through, so nothing was approved. Try again.";
export const APPROVAL_UNCONFIRMED = "I couldn't confirm whether that was approved. Check under Activity before you approve it again.";
export const UNDO_UNCONFIRMED = "I couldn't confirm whether the undo went through. Check under Activity before you try again.";

const WITHDRAWN_TEXT = "Approval withdrawn. That change won't run.";
const WITHDRAWN_REASON = "Approval withdrawn";
export const WITHDRAW_TOO_LATE = "It's too late to withdraw this: the change has already started.";

/** What withdrawing an approval came to. A refusal or an unclear answer is settled by reading the proposal again. */
export type WithdrawOutcome =
  | { kind: "withdrawn" }
  /** Refused, or unclear, and the proposal has moved on: it ran, it is running, or it can no longer be stopped. */
  | { kind: "tooLate"; proposal: ProposalDto }
  /** `gone`: it is no longer approved, so what the card said about its hold is over, and there is nothing left to withdraw. */
  | { kind: "failed"; text: string; signIn?: boolean; gone?: boolean; severity: "warning" | "error" | "info" };

function withdrawFailed(text: string, severity: "warning" | "error" | "info" = "error", signIn?: boolean): WithdrawOutcome {
  return { kind: "failed", text, severity, ...(signIn ? { signIn } : {}) };
}

/**
 * Takes back an approval that is only waiting (ruling 36): `DECLINE` on the row, under the tenant
 * lock the action's claim also takes, so one of the two wins whole. Never says withdrawn unless the
 * server did, or a read afterwards shows it.
 */
export async function withdrawApproval(id: string): Promise<WithdrawOutcome> {
  const url = `/api/v1/agent/proposals/${encodeURIComponent(id)}`;
  const result = await fetchJson<void>(`${url}/decision`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    // Recorded as the row's reason, so Activity shows this was taken back, not an ordinary decline (Rule 8: traceable).
    body: JSON.stringify({ decision: "DECLINE", reason: WITHDRAWN_REASON }),
  });
  if (result.kind === "ok") return { kind: "withdrawn" };
  if (result.kind === "unauthenticated") return withdrawFailed(SIGNED_OUT_NOT_SAVED, "warning");
  if (result.kind === "notFound") return withdrawFailed("This proposal is no longer there.", "info");
  if (result.kind === "error" && result.reason === "SIGN_IN_AGAIN") return withdrawFailed(SIGN_IN_AGAIN_TEXT, "warning", true);
  const refused = result.kind === "error" && result.status === 409;
  if (!refused && !outcomeUnknown(result)) return withdrawFailed("That didn't save. Try again in a minute.");

  const fresh = await fetchJson<ProposalDto>(url);
  if (fresh.kind !== "ok" || !fresh.value) return withdrawFailed("I couldn't confirm the withdrawal. Check under Activity whether it is still waiting.", "warning");
  if (fresh.value.state === "DECLINED") return { kind: "withdrawn" };
  if (fresh.value.state === "APPROVED" && fresh.value.withdrawable === true) {
    return withdrawFailed("I couldn't confirm the withdrawal, and it is still approved. Try again.", "warning");
  }
  // Not stopped, but not started either: "too late, it has started" would be false of these.
  if (fresh.value.state === "EXPIRED") return { kind: "failed", text: "It expired before it ran, so nothing will change.", severity: "info", gone: true };
  if (fresh.value.state === "PROPOSED") return { kind: "failed", text: "This is no longer approved: it is open again. Reload the page to answer it.", severity: "info", gone: true };
  return { kind: "tooLate", proposal: fresh.value };
}

/** What a screen says after a proposal was answered, and the one thing to do about it. `about` names the seat, since several can stand together. */
export type Said = {
  id: string;
  text: string;
  severity: "success" | "warning" | "error" | "info";
  about: string | null;
  link?: { href: string; label: string } | null;
};

/** The result a withdrawal hands up: not a hold, and not an approval's outcome. */
export const WITHDRAWN: ApproveResult = { state: "DECLINED", holdReason: null, outcome: null, reason: null };

/** An approval that is still pending keeps its card, which says why and carries what can be done about it. */
export function keepsCard(decision: ProposalDecision, result: ApproveResult | undefined): boolean {
  // A scheduled approval is not "under way": the list it belongs to now is Scheduled, read again from the server.
  if (isScheduled(result)) return false;
  return decision === "APPROVE" && result !== undefined && (result.holdReason !== null || result.state === "APPROVED");
}

/** What the admin reads once a card is gone. A result that is not a hold never needs the grant link (that is a hold), so only "Reconnect" can come of it. */
export function saidOf(p: Pick<ProposalDto, "id" | "kind" | "primaryEmail">, decision: ProposalDecision, result?: ApproveResult): Said {
  const about = p.primaryEmail;
  if (decision === "DECLINE" && result === WITHDRAWN) return { id: p.id, text: WITHDRAWN_TEXT, severity: "success", about };
  if (decision === "APPROVE" && result) {
    return { id: p.id, text: approveResultText(result, p.kind), severity: approveSeverity(result), about, link: approveResultLink(result, null) };
  }
  return { id: p.id, text: DECIDED_TEXT[decision], severity: "success", about };
}

/** How an approval's outcome is flagged: only a confirmed change is green. */
export function approveSeverity(r: ApproveResult): "success" | "warning" | "error" | "info" {
  if (r.holdReason !== null || r.outcome === "UNKNOWN_OUTCOME") return "warning";
  if (r.outcome === "DONE") return r.reason === "SETTLED_BY_SCAN_SEAT_GONE" ? "info" : "success";
  if (r.outcome === "FAILED" || r.state === "FAILED") return "error";
  return "info";
}

/** An approved proposal has nothing more to wait for here: it ran, it is held, or it waits for its date (nothing runs before it). */
export function settled(p: Pick<ProposalDto, "state" | "holdReason" | "schedule" | "latestAction">): boolean {
  return p.state !== "APPROVED" || p.holdReason !== null || waitsForDate(p);
}

function perMonth(p: ProposalDto): string | null {
  if (p.monthlyMinor === null || p.currency === null || p.realisable === "NONE") return null;
  const estimate = p.provenance === "LIST_PRICE_ESTIMATE" ? " (estimate)" : "";
  return `${formatMoney({ minorUnits: p.monthlyMinor, currency: p.currency })} ${p.currency} a month${estimate}`;
}

/** Ruling 197: an add-on is billed as its own subscription, whose plan and renewal the app does not know. */
function addOnBillSentence(amount: string | null): string {
  return (
    "This add-on is billed as its own subscription, on terms I can't see, so I can't say when the charge stops: from the next billing cycle " +
    `if it is billed flexibly, at its own renewal on an annual term if you renew for fewer licences.${amount ? ` It is worth ${amount}.` : ""}`
  );
}

/**
 * The sentence about the bill, in the terms of the plan the admin declared (CLAUDE.md §6 risk 1); an add-on release in its own
 * terms, never the Workspace plan's or its renewal date (ruling 197).
 */
function billSentence(p: ProposalDto, planType: PlanType, renewalDate: string | null): string {
  const amount = perMonth(p);
  if (p.addOn) return addOnBillSentence(amount);
  switch (planType) {
    case "FLEXIBLE":
      return `On the Flexible plan the charge stops from the next billing cycle${amount ? `: ${amount}` : ""}.`;
    case "ANNUAL_COMMITMENT": {
      const until = renewalDate ? `until renewal on ${formatLongDate(renewalDate)}` : "until renewal";
      // Google renews for the user accounts held that day, unless the admin chooses otherwise: the same step as `ProposalText.release`.
      return `On your annual plan the seat stays paid ${until}; it is free for the next hire now.${amount ? ` It lowers the bill by up to ${amount} at renewal, and only if you choose "Auto-renew my contract with fewer licenses" under Billing.` : ""}`;
    }
    case "UNKNOWN":
      return `I don't know which plan you're on, so I can't say when the charge stops: from the next billing cycle on the Flexible plan, at renewal on an annual plan if you renew for fewer licences. The licence is free for the next hire now.${amount ? ` List value: ${amount}.` : ""}`;
  }
}

/** The sentences the confirm dialog shows: what changes, what it does to the bill, and how to undo it. */
export function approveEffectText(p: ProposalDto, planType: PlanType, renewalDate: string | null): string[] {
  const who = p.primaryEmail ?? "this account";
  const licence = p.skuName ? `The ${p.skuName} licence` : "The licence";
  switch (p.kind) {
    case "RELEASE_LICENCE":
      return [
        `${licence} is removed from ${who}. The account stays, but Google warns that removing a licence can lose the person's data.`,
        billSentence(p, planType, renewalDate),
        "You can undo this for 14 days from Activity: the licence is re-assigned.",
      ];
    case "SUSPEND_USER":
      return [
        `Sign-in to ${who} is blocked. Nothing is deleted and the licence stays until you release it.`,
        "You can undo this from Activity while nothing else has changed the account.",
      ];
    case "REASSIGN_LICENCE":
      return [`${licence} is assigned to ${who} again.`];
    case "UNSUSPEND_USER":
      return [`Sign-in to ${who} is allowed again.`];
    case "REVIEW":
      return [];
    // A transfer is never approved through this dialog (ruling 1064); said in case one is ever shown here.
    case "TRANSFER_DATA":
      return [`Google moves the files ${who} owns to the colleague chosen in the transfer dialog. This cannot be undone.`];
  }
}

export interface PollOptions {
  intervalMs: number;
  timeoutMs: number;
  fetch?: typeof fetch;
  /** Aborted when whoever asked is gone (the card unmounted): the poll ends at once, with null. */
  signal?: AbortSignal;
  /** When there is nothing more to wait for; `settled` unless the caller knows better. */
  done?: (p: ProposalDto) => boolean;
}

/** Waits `ms`, or less when `signal` aborts first. */
function sleep(ms: number, signal?: AbortSignal): Promise<void> {
  return new Promise<void>((resolve) => {
    if (signal?.aborted) return resolve();
    const done = () => {
      clearTimeout(timer);
      signal?.removeEventListener("abort", done);
      resolve();
    };
    const timer = setTimeout(done, ms);
    signal?.addEventListener("abort", done, { once: true });
  });
}

/**
 * Asks for the proposal until it has settled (see `settled`), for at most `timeoutMs`. Null when
 * time ran out, when the proposal could not be read (gone, signed out, offline), or when
 * `signal` aborted: the caller then says the approval is recorded and the outcome will show
 * under Activity (or, aborted, says nothing, since it is gone).
 */
export async function pollProposal(id: string, opts: PollOptions): Promise<ProposalDto | null> {
  const { signal } = opts;
  const doFetch = opts.fetch ?? ((input: RequestInfo | URL, init?: RequestInit) => fetch(input, init));
  const deadline = Date.now() + opts.timeoutMs;
  while (Date.now() < deadline && !signal?.aborted) {
    await sleep(opts.intervalMs, signal);
    if (signal?.aborted) return null;
    let proposal: ProposalDto;
    try {
      const url = `/api/v1/agent/proposals/${encodeURIComponent(id)}`;
      const response = await (signal ? doFetch(url, { signal }) : doFetch(url));
      if (!response.ok) return null;
      proposal = (await response.json()) as ProposalDto;
    } catch {
      return null;
    }
    if ((opts.done ?? settled)(proposal)) return proposal;
  }
  return null;
}

/** The question the undo dialog asks, and the label of the button that answers it. */
export function undoPrompt(a: Pick<ActionDto, "kind" | "skuName" | "primaryEmail">): { question: string; confirm: string } {
  const who = a.primaryEmail ?? "this account";
  switch (a.kind) {
    case "RELEASE_LICENCE":
      return { question: `Re-assign the ${a.skuName ? `${a.skuName} ` : ""}licence to ${who}?`, confirm: "Re-assign licence" };
    case "SUSPEND_USER":
      return { question: `Unsuspend ${who}?`, confirm: "Unsuspend account" };
    default:
      return { question: "Undo this?", confirm: "Undo" };
  }
}

export interface ApproveAllCounts {
  released: number;
  skipped: number;
  failed: number;
  unconfirmed: number;
  /** Approved but held (rate limit, stale scan): not yet run. */
  waiting: number;
  /** Approved and still being worked on when the wait ended. */
  running: number;
}

/** "3 released, 1 skipped, 0 failed", then whatever else is not accounted for, when there is any. */
export function approveAllSummary(c: ApproveAllCounts): string {
  const parts = [`${c.released} released`, `${c.skipped} skipped`, `${c.failed} failed`];
  if (c.unconfirmed > 0) parts.push(`${c.unconfirmed} unconfirmed`);
  if (c.waiting > 0) parts.push(`${c.waiting} waiting`);
  if (c.running > 0) parts.push(`${c.running} still running`);
  return parts.join(", ");
}

const GRANT_FAILED = "The permission could not be stored. Try again in a minute.";

const GRANT_ERROR: Record<string, string> = {
  wrong_account: "That was a different Google account. Grant the permission from the account that connected this domain.",
  cancelled: "Google's permission screen was closed. Nothing changed.",
  // Final review N-1: Google answered with an error of its own (such as `invalid_scope`), not the admin closing the screen.
  not_offered: "Google did not offer this permission. Nothing changed.",
  failed: GRANT_FAILED,
  partial: "Google stored the permission without the one to suspend users. Grant it again and leave every box ticked.",
};

export const APPROVALS_RUNNING_NOW = "Waiting approvals are running now.";

/**
 * Final review M-1 (ruling 1105): the transfer grant's return to its leaver. The approval is already stored, so "nothing changed" would
 * be false; what is true is that nothing was sent, and that the transfer still waits for the permission.
 */
const TRANSFER_GRANT_ERROR: Record<string, string> = {
  cancelled: "Google's permission screen was closed, so nothing was sent. The transfer waits for the permission: allow it again, or withdraw it.",
  not_offered: "Google did not offer the permission to transfer data, so nothing was sent. The transfer waits for it: try again later, or withdraw it.",
  partial: "Google stored the permission without the one to transfer data, so nothing was sent. Allow it again and leave the box ticked.",
};

/** What the permission screen's return trip (`?granted=1` / `?grant_error=`) tells the admin, or null when it says nothing. */

export function grantNoticeOf(
  granted: string | null,
  error: string | null,
  feature: GrantFeature = "DIRECTORY_WRITE",
  /** The read grant was started from Settings (its `?grant=` marker), so the section meant is Security's (ruling 557). */
  fromSettings = false,
): { severity: "success" | "error"; text: string } | null {
  // The write grant's partial names the permission to suspend; the read grant's names what it reads.
  if (error === "partial" && feature === "ALERT_CENTER") return { severity: "error", text: ALERT_GRANT_PARTIAL };
  if (error === "partial" && feature === "DEVICES_READ") return { severity: "error", text: DEVICES_GRANT_PARTIAL };
  if (error === "partial" && feature === "SECURITY_READ") {
    return { severity: "error", text: fromSettings ? SECURITY_GRANT_PARTIAL_FROM_SETTINGS : SECURITY_GRANT_PARTIAL };
  }
  if (error === "partial" && feature === "GROUPS_READ") return { severity: "error", text: GROUPS_GRANT_PARTIAL };
  if (error !== null && feature === "DATA_TRANSFER" && TRANSFER_GRANT_ERROR[error]) return { severity: "error", text: TRANSFER_GRANT_ERROR[error] };
  if (error !== null) return { severity: "error", text: GRANT_ERROR[error] ?? GRANT_FAILED };
  if (granted === "1") return { severity: "success", text: "Permission granted." };
  return null;
}
