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
  ProposalDto,
  ProposalKind,
  ProposalState,
} from "../api/types";
import { formatLongDate } from "../format/date";
import { formatMoney } from "../format/money";
import { proposalStateText } from "./agent";

/** What an approval came to: the proposal's state, its hold, and the newest action's outcome. */
export type ApproveResult = {
  state: ProposalState;
  holdReason: HoldReason | null;
  outcome: ActionDto["outcome"] | null;
  reason: string | null;
};

const HOLD: Record<HoldReason, string> = {
  SCOPE_REQUIRED: "Waiting for Google's permission to suspend users.",
  RATE_LIMITED: "Waiting: I make at most 50 changes a day in one domain, so this one waits its turn.",
  SCAN_STALE: "Waiting for a fresh scan: the last one is more than 8 days old. Run a scan and I'll carry on.",
  UNKNOWN_OUTCOME: "Google didn't confirm. I'm not retrying; the next scan will tell whether it happened.",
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
export function actionOutcomeText(a: Pick<ActionDto, "outcome" | "reason">): {
  label: string;
  tone: "success" | "warning" | "error" | "default";
  detail: string | null;
} {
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
  }
}

/** What the admin reads under a card once they approved: the outcome in a sentence. */
export function approveResultText(r: ApproveResult, kind: ProposalKind): string {
  if (r.holdReason !== null) return holdText(r.holdReason);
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
  return { state: p.state, holdReason: p.holdReason, outcome: p.latestAction?.outcome ?? null, reason: p.latestAction?.reason ?? null };
}

/** How an approval's outcome is flagged: only a confirmed change is green. */
export function approveSeverity(r: ApproveResult): "success" | "warning" | "error" | "info" {
  if (r.holdReason !== null || r.outcome === "UNKNOWN_OUTCOME") return "warning";
  if (r.outcome === "DONE") return r.reason === "SETTLED_BY_SCAN_SEAT_GONE" ? "info" : "success";
  if (r.outcome === "FAILED" || r.state === "FAILED") return "error";
  return "info";
}

/** An approved proposal has nothing more to wait for here: it ran, or it is held. */
export function settled(p: Pick<ProposalDto, "state" | "holdReason">): boolean {
  return p.state !== "APPROVED" || p.holdReason !== null;
}

function perMonth(p: ProposalDto): string | null {
  if (p.monthlyMinor === null || p.currency === null || p.realisable === "NONE") return null;
  const estimate = p.provenance === "LIST_PRICE_ESTIMATE" ? " (estimate)" : "";
  return `${formatMoney({ minorUnits: p.monthlyMinor, currency: p.currency })} ${p.currency} a month${estimate}`;
}

/** The sentence about the bill, in the terms of the plan the admin declared (CLAUDE.md §6 risk 1). */
function billSentence(p: ProposalDto, planType: PlanType, renewalDate: string | null): string {
  const amount = perMonth(p);
  switch (planType) {
    case "FLEXIBLE":
      return `On the Flexible plan the charge stops from the next billing cycle${amount ? `: ${amount}` : ""}.`;
    case "ANNUAL_COMMITMENT": {
      const until = renewalDate ? `until renewal on ${formatLongDate(renewalDate)}` : "until renewal";
      return `On your annual plan the seat stays paid ${until}; it is free for the next hire now${amount ? `, and ${amount} comes off the bill at renewal` : ""}.`;
    }
    case "UNKNOWN":
      return `I don't know which plan you're on, so I can't say when the charge stops: from the next billing cycle on the Flexible plan, at renewal on an annual plan. The licence is free for the next hire now.${amount ? ` List value: ${amount}.` : ""}`;
  }
}

/** The sentences the confirm dialog shows: what changes, what it does to the bill, and how to undo it. */
export function approveEffectText(p: ProposalDto, planType: PlanType, renewalDate: string | null): string[] {
  const who = p.primaryEmail ?? "this account";
  const licence = p.skuName ? `The ${p.skuName} licence` : "The licence";
  switch (p.kind) {
    case "RELEASE_LICENCE":
      return [
        `${licence} is removed from ${who}. The account and its data stay.`,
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
  }
}

export interface PollOptions {
  intervalMs: number;
  timeoutMs: number;
  fetch?: typeof fetch;
  /** Aborted when whoever asked is gone (the card unmounted): the poll ends at once, with null. */
  signal?: AbortSignal;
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
    if (settled(proposal)) return proposal;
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
  failed: GRANT_FAILED,
  partial: "Google stored the permission without the one to suspend users. Grant it again and leave every box ticked.",
};

/** What the permission screen's return trip (`?granted=1` / `?grant_error=`) tells the admin, or null when it says nothing. */
export function grantNoticeOf(granted: string | null, error: string | null): { severity: "success" | "error"; text: string } | null {
  if (error !== null) return { severity: "error", text: GRANT_ERROR[error] ?? GRANT_FAILED };
  if (granted === "1") return { severity: "success", text: "Permission granted. Waiting approvals are running now." };
  return null;
}
