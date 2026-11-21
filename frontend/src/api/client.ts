/**
 * `fetchJson` maps an HTTP response to a typed, discriminated result. A caller cannot read
 * `.value` without first narrowing on `.kind` -- the compiler rejects `result.value` on a
 * `FetchResult<T>` until the branch is checked, which is what stops a `ScanFailedDto`'s 409 or
 * an empty 401 body from ever being mistaken for a successful payload.
 *
 * Status mapping (Review Focus 4):
 *   - 401 -> `{ kind: "unauthenticated" }` (session expired or never existed)
 *   - 404 -> `{ kind: "notFound" }`
 *   - 409 -> `{ kind: "scanFailed", errorCode, jobId }` (a `FAILED` job's savings/status read --
 *     see `ApiExceptionHandler.handleScanFailed`, body is `ScanFailedDto` -- or, with
 *     `errorCode: "SCAN_IN_PROGRESS"`, a scan refused because `jobId` is already running);
 *     but a 409 whose body carries billing's `reason` (`BillingReasonDto`) ->
 *     `{ kind: "error", status: 409, reason }`, so Settings can tell its refusals apart
 *   - 2xx -> `{ kind: "ok", value }`
 *   - 429 -> `{ kind: "error", status: 429, retryAfterSeconds }`, the server's `Retry-After` in
 *     seconds, or null when it sent none it could be read from (`ScanController`'s rate limit)
 *   - 402 -> `{ kind: "error", status: 402, payment }`: billing's reason (a paid feature, or a used
 *     free scan naming the scan to show); `payment` is undefined when the body can't be read
 *   - 400 -> `{ kind: "error", status: 400, error }`: the validation code a handler names in its
 *     `{ error }` body (the agent API's `REASON_TOO_LONG`, `SNOOZE_DAYS_OUT_OF_RANGE`, ...), so a
 *     screen can say what was wrong; `error` is absent when the body carries none
 *   - anything else, OR a 2xx/409 whose body is not valid JSON -> `{ kind: "error", status }`
 *   - no response at all (offline, DNS failure, a CORS refusal) -> `{ kind: "error", status: 0 }`
 *
 * `fetchJson` never throws for a malformed body. A discriminated union only protects callers
 * that receive a *settled* promise -- an unhandled `SyntaxError` from `JSON.parse` on an HTML
 * error page or a truncated response would bypass the whole design, and every caller in Tasks
 * 21-25 is written assuming this promise always resolves to one of `FetchResult<T>`'s members.
 * `readJsonBody` below returns a result type of its own rather than throwing; a parse failure on
 * any status that reads a body -- 2xx or 409 -- resolves as `{ kind: "error", status }`, the
 * same shape an unmapped status yields, never a rejected promise.
 *
 * The same holds when there is no response to read. `fetch` itself rejects on a network failure,
 * and until this was caught here that rejection escaped every caller: the session check left a
 * blank page, scan creation an endless spinner, and each save button stuck disabled on "saving".
 * `status: 0` is what the browser itself reports for a request that never got an HTTP answer, so
 * it cannot collide with a real status. A body read that fails partway (the connection dropping
 * mid-response) resolves as an error carrying the status that did arrive.
 */

import type {
  LeaverTransferDto,
  TransferApprovalDto,
  TransferOptionsDto,
  ApprovalDto,
  ApproveAllRequestDto,
  ApproveAllResponseDto,
  DecisionRequestDto,
  PaymentRequiredDto,
  RescheduleRequestDto,
  ScanCreateRequestDto,
  ScanCreatedDto,
  ScheduleOptionsDto,
} from "./types";

export type FetchResult<T> =
  | { kind: "ok"; value: T }
  | { kind: "unauthenticated" }
  | { kind: "notFound" }
  | { kind: "scanFailed"; errorCode: string | null; jobId: string | null }
  | {
      kind: "error";
      status: number;
      retryAfterSeconds?: number | null;
      payment?: PaymentRequiredDto;
      /** A 409's `reason`: billing's (`ALREADY_PAID`, `NO_SCAN_YET`, `SUBSCRIPTION_NEEDS_ATTENTION`) or the agent's (`ALREADY_DECIDED`, `EXPIRED`, ...). */
      reason?: string;
      /** A 400's validation code, from its `{ error }` body. */
      error?: string;
    };

interface ConflictBody {
  errorCode?: string | null;
  jobId?: string | null;
  reason?: unknown;
}

export async function fetchJson<T>(input: string, init?: RequestInit): Promise<FetchResult<T>> {
  let response: Response;
  try {
    response = await fetch(input, init);
  } catch {
    return { kind: "error", status: 0 };
  }

  if (response.status === 401) {
    return { kind: "unauthenticated" };
  }

  if (response.status === 404) {
    return { kind: "notFound" };
  }

  if (response.status === 409) {
    const body = await readJsonBody<ConflictBody>(response);
    if (!body.ok) return { kind: "error", status: response.status };
    if (typeof body.value?.reason === "string") return { kind: "error", status: 409, reason: body.value.reason };
    return { kind: "scanFailed", errorCode: body.value?.errorCode ?? null, jobId: body.value?.jobId ?? null };
  }

  if (response.status === 402) {
    const body = await readJsonBody<PaymentRequiredDto>(response);
    return { kind: "error", status: 402, payment: body.ok && body.value ? body.value : undefined };
  }

  if (response.status === 400) {
    const body = await readJsonBody<{ error?: unknown }>(response);
    const error = body.ok ? body.value?.error : undefined;
    return typeof error === "string" ? { kind: "error", status: 400, error } : { kind: "error", status: 400 };
  }

  if (response.ok) {
    const body = await readJsonBody<T>(response);
    if (!body.ok) return { kind: "error", status: response.status };
    return { kind: "ok", value: body.value as T };
  }

  if (response.status === 429) {
    return { kind: "error", status: 429, retryAfterSeconds: retryAfterSecondsOf(response.headers.get("Retry-After")) };
  }

  return { kind: "error", status: response.status };
}

/** `Retry-After` as whole seconds. The backend only ever sends seconds; an HTTP date, or
 *  anything else, reads as unknown rather than as a guess. */
function retryAfterSecondsOf(header: string | null): number | null {
  if (header === null || !/^\d+$/.test(header.trim())) return null;
  return Number.parseInt(header.trim(), 10);
}

type BodyReadResult<T> = { ok: true; value: T | null } | { ok: false };

/**
 * Reads a response body as JSON. An empty body (e.g. a 401 with nothing behind it) resolves as
 * `{ ok: true, value: null }`; a body that fails to parse as JSON, or cannot be read at all,
 * resolves as `{ ok: false }` rather than letting the error escape -- see the module doc comment.
 */
async function readJsonBody<T>(response: Response): Promise<BodyReadResult<T>> {
  let text: string;
  try {
    text = await response.text();
  } catch {
    return { ok: false };
  }
  if (text.length === 0) return { ok: true, value: null };
  try {
    return { ok: true, value: JSON.parse(text) as T };
  } catch {
    return { ok: false };
  }
}

/**
 * The job a `POST /api/v1/scans` result leaves the caller watching: the one it started, or --
 * decision D2, one scan at a time -- the one already running that it was refused in favour of.
 * Null when no scan could be started or found.
 */
export function scanJobFrom(result: FetchResult<{ jobId: string }>): string | null {
  if (result.kind === "ok") return result.value?.jobId ?? null;
  if (result.kind === "scanFailed" && result.errorCode === "SCAN_IN_PROGRESS") return result.jobId;
  return null;
}

/** What asking for a scan came to, as the screen that asked has to explain it. */
export type StartScanOutcome =
  | { kind: "started"; jobId: string }
  | { kind: "rateLimited"; retryAfterSeconds: number | null }
  /** Another admin has connected the domain since this session began: only signing in helps. */
  | { kind: "signInAgain" }
  | { kind: "freeScanUsed"; nextFreeScanAt: string | null; latestJobId: string | null }
  | { kind: "failed" };

/**
 * `POST /api/v1/scans`, for `App`'s first scan and `Dashboard`'s "Start a new scan". A 429 is
 * kept apart from every other failure: reloading or clicking again cannot get past a rate limit,
 * so the admin must be told when they can, not invited to retry now.
 */
export async function startScan(request: ScanCreateRequestDto): Promise<StartScanOutcome> {
  const result = await fetchJson<ScanCreatedDto>("/api/v1/scans", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(request),
  });
  const jobId = scanJobFrom(result);
  if (jobId) return { kind: "started", jobId };
  if (result.kind === "error" && result.status === 402 && result.payment?.reason === "FREE_SCAN_USED") {
    return {
      kind: "freeScanUsed",
      nextFreeScanAt: result.payment.nextFreeScanAt ?? null,
      latestJobId: result.payment.latestJobId ?? null,
    };
  }
  if (result.kind === "error" && result.status === 429) {
    return { kind: "rateLimited", retryAfterSeconds: result.retryAfterSeconds ?? null };
  }
  if (result.kind === "error" && result.reason === "SIGN_IN_AGAIN") return { kind: "signInAgain" };
  return { kind: "failed" };
}

// ---- approvals (agent spec §4.7; scheduled actions spec 2026-11-21 §8) ----

const AGENT = "/api/v1/agent";

function postJson<T>(url: string, body: unknown, method = "POST"): Promise<FetchResult<T>> {
  return fetchJson<T>(url, { method, headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) });
}

/**
 * `POST /proposals/{id}/decision` with APPROVE. Without [scheduledFor] the body is exactly `{"decision":"APPROVE"}`, as it was
 * before dates existed: Run now is the approval it always was. With one, it is scheduled for that date (spec §1).
 */
export function approve(id: string, scheduledFor?: string): Promise<FetchResult<ApprovalDto>> {
  const body: DecisionRequestDto = scheduledFor === undefined ? { decision: "APPROVE" } : { decision: "APPROVE", scheduledFor };
  return postJson<ApprovalDto>(`${AGENT}/proposals/${encodeURIComponent(id)}/decision`, body);
}

/** `POST /proposals/approve-all`: exactly [ids]; with [scheduledFor], one date for all of them (spec §6), else `{"ids":[…]}` as before. */
export function approveAll(ids: string[], scheduledFor?: string): Promise<FetchResult<ApproveAllResponseDto>> {
  const body: ApproveAllRequestDto = scheduledFor === undefined ? { ids } : { ids, scheduledFor };
  return postJson<ApproveAllResponseDto>(`${AGENT}/proposals/approve-all`, body);
}

/** Data transfer spec §7.2: one leaver's transfer as the checklist shows it, to follow it after an approval or a grant. */
export function leaverTransfer(seatId: string): Promise<FetchResult<LeaverTransferDto>> {
  return fetchJson<LeaverTransferDto>(`${AGENT}/transfers?seatId=${encodeURIComponent(seatId)}`);
}

/** Data transfer spec §3.1: whether a transfer can be approved for the leaver [seatId] now, and to whom. */
export function transferOptions(seatId: string): Promise<FetchResult<TransferOptionsDto>> {
  return fetchJson<TransferOptionsDto>(`${AGENT}/transfers/options?seatId=${encodeURIComponent(seatId)}`);
}

/**
 * Data transfer spec §3.2: the approval of one transfer. [confirmed] is the "cannot be undone" box; the server stores nothing
 * without it.
 */
export function requestTransfer(seatId: string, recipientSeatId: string, includeCalendar: boolean): Promise<FetchResult<TransferApprovalDto>> {
  return postJson<TransferApprovalDto>(`${AGENT}/transfers`, { seatId, recipientSeatId, includeCalendar, confirmed: true });
}

/**
 * `PUT /proposals/{id}/schedule` (spec §4.1): a new date, or `null` to run it now. The key is always sent (ruling 632), so an
 * explicit null is the only way to ask for Run now. 204 carries no proposal: the caller reads it back.
 */
export function reschedule(id: string, scheduledFor: string | null): Promise<FetchResult<void>> {
  const body: RescheduleRequestDto = { scheduledFor };
  return postJson<void>(`${AGENT}/proposals/${encodeURIComponent(id)}/schedule`, body, "PUT");
}

/** What `GET /schedule-options` came to: the dates to offer, no date left before an annual renewal (ruling 643), or nothing to offer. */
export type ScheduleOptions =
  | { kind: "ok"; options: ScheduleOptionsDto }
  | { kind: "renewalPassed" }
  /** Not readable (actions off: 404; signed out; offline; a body this app cannot read): only Now is offered. */
  | { kind: "unavailable" };

const ISO_DATE = /^\d{4}-\d{2}-\d{2}$/;

function isOptions(v: unknown): v is ScheduleOptionsDto {
  if (typeof v !== "object" || v === null) return false;
  const o = v as Record<string, unknown>;
  const date = (x: unknown) => typeof x === "string" && ISO_DATE.test(x);
  return date(o.today) && date(o.earliest) && date(o.latest) && (o.beforeRenewal === null || date(o.beforeRenewal)) && typeof o.zone === "string" && typeof o.dueTime === "string" && typeof o.latestReason === "string" && String(o.earliest) <= String(o.latest);
}

/** `GET /schedule-options`, read once per dialog. Anything but a well-formed window offers no date: never a guessed one. */
export async function scheduleOptions(): Promise<ScheduleOptions> {
  const result = await fetchJson<ScheduleOptionsDto>(`${AGENT}/schedule-options`);
  if (result.kind === "ok") return isOptions(result.value) ? { kind: "ok", options: result.value } : { kind: "unavailable" };
  if (result.kind === "error" && result.status === 409 && result.reason === "RENEWAL_DATE_PASSED") return { kind: "renewalPassed" };
  return { kind: "unavailable" };
}
