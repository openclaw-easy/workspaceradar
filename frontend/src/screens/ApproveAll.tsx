/**
 * Approve all releases at once (agent spec §4.7), the flow behind the button on Home: load every
 * open release, show exactly that list in a dialog, post exactly those ids, then wait while the
 * runner works through them and say what came of each: released, skipped, failed. The count is
 * read from the actions Google answered for, never from the number the admin was shown.
 *
 * The hook returns the pieces separately because the button sits beside "See all" in the header
 * while the progress and the result belong below it.
 *
 * With a date (scheduled actions spec §6) nothing runs until that day, so there is nothing to wait for: the result says how many
 * were scheduled and for when, and Home lists them under Scheduled.
 */
import { Alert, Button, LinearProgress } from "@mui/material";
import { type ReactNode, useEffect, useRef, useState } from "react";
import { approveAll as postApproveAll, type FetchResult, fetchJson } from "../api/client";
import type { ActionDto, ApproveAllResponseDto, Currency, PlanType, ProposalDto } from "../api/types";
import { useBilling } from "../hooks/useBilling";
import { approveAllSummary, CHECKING_APPROVAL, NOT_APPROVED_AFTER_CHECK, outcomeUnknown, SIGNED_OUT_NOT_APPROVED } from "../lib/actions";
import { ACTIONS_OFF_REFUSED, decisionErrorText, isSignInAgain, SIGN_IN_AGAIN_TEXT } from "../lib/agent";
import { SCHEDULE_REFUSED, scheduledAllText, scheduleRefusalText } from "../lib/scheduleCopy";
import ApproveAllDialog from "./ApproveAllDialog";
import { PaidButton } from "./PaidFeature";
import { SignInAgainLink } from "./SignInAgain";

const API = "/api/v1/agent";
/** As many rows as the endpoints serve in one page. */
const PAGE = 200;
/** Ask Radar's ids are read one proposal each, at most this many at once. */
const READ_CONCURRENCY = 8;
/** How long to wait for the runner before saying how many are still running. */
const WAIT_MS = 180_000;

type Phase =
  | { kind: "idle" }
  | { kind: "loading" }
  | { kind: "confirm" | "sending"; releases: ProposalDto[]; more: boolean; when: "now" | "beforeRenewal" }
  /** The answer was unclear; the proposals are being read to find out what happened. */
  | { kind: "checking" }
  | { kind: "working"; count: number };

type Notice = { severity: "success" | "warning" | "error" | "info"; text: string; action?: "signIn" | "upgrade" };

/** Unknown whether any of them landed: the one thing it can't say is that nothing was approved. */
const APPROVE_ALL_UNCONFIRMED = "I couldn't confirm whether these were approved. Check under Activity before you approve them again.";

export interface ApproveAllOptions {
  /** Actions are on in this deployment and there are at least two open releases. */
  available: boolean;
  currency: Currency;
  /** The plan declared now: what the dialog's figures say about when the money comes back. */
  planType: PlanType;
  /** A free domain: approving is part of the paid plan. */
  locked: boolean;
  /** How often to ask whether the runner has finished, in ms. */
  pollMs: number;
  /** Something changed: the caller asks for Home again. Called when the server took the approvals, and again when they have ended. */
  onFinished: () => void;
  /** The renewal date declared now: the week-before-renewal choice says the seats are paid until then. */
  renewalDate?: string | null;
}

const REFUSED: Record<string, string> = {
  ALREADY_DECIDED: "already decided",
  EXPIRED: "expired",
  NOT_FOUND: "no longer open",
  NOT_APPROVABLE: "not something to approve",
  ACTIONS_UNAVAILABLE: "approved actions are switched off",
  SIGN_IN_AGAIN: "another admin has connected this domain; sign in again",
  ...SCHEDULE_REFUSED,
};

const sleep = (ms: number) => new Promise<void>((resolve) => setTimeout(resolve, ms));

function refusedText(refused: ApproveAllResponseDto["refused"]): string {
  const reasons = [...new Set(refused.map((r) => REFUSED[r.reason] ?? "refused"))].join(", ");
  return `${refused.length} not approved: ${reasons}.`;
}

export function useApproveAll({ available, currency, planType, locked, pollMs, onFinished, renewalDate = null }: ApproveAllOptions): {
  button: ReactNode;
  notices: ReactNode;
  /**
   * Spec 2026-11-20 §2.3 (ruling 301): the dialog over exactly these ids, read one by one; nothing is approved here.
   * [opener] gets focus back when the dialog is cancelled (it was disabled while the list loaded). [when] is the choice the
   * dialog opens on (the renewal planner's "the week before renewal", spec §5.5); the admin still confirms the list and the date.
   */
  openWith: (ids: string[], opener?: HTMLElement | null, when?: "now" | "beforeRenewal") => Promise<void>;
  /** Where the flow is: anything but "idle" means a press of an opener starts nothing, so openers show it. */
  phase: Phase["kind"];
} {
  const [phase, setPhase] = useState<Phase>({ kind: "idle" });
  const [notice, setNotice] = useState<Notice | null>(null);
  const { refresh, openPlan } = useBilling();
  // Where focus goes once the dialog and the button that opened it are out of reach.
  const live = useRef<HTMLDivElement>(null);
  const showing = phase.kind === "working" || phase.kind === "checking";
  useEffect(() => {
    if (showing || notice) live.current?.focus();
  }, [showing, notice]);
  // The button went disabled while the list loaded, so the dialog found focus on <body> and would give it back there.
  const opener = useRef<HTMLButtonElement>(null);
  // Ask Radar's button, when openWith was pressed from there instead of Home's own.
  const otherOpener = useRef<HTMLElement | null>(null);
  const backToOpener = useRef(false);
  useEffect(() => {
    if (phase.kind === "idle" && backToOpener.current) {
      backToOpener.current = false;
      (otherOpener.current ?? opener.current)?.focus();
    }
  }, [phase.kind]);
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  async function open() {
    otherOpener.current = null;
    setNotice(null);
    setPhase({ kind: "loading" });
    const result = await fetchJson<ProposalDto[]>(`${API}/proposals?state=PROPOSED&size=${PAGE}`);
    if (!mounted.current) return;
    if (result.kind !== "ok" || !result.value) {
      setPhase({ kind: "idle" });
      if (result.kind === "unauthenticated") setNotice({ severity: "warning", text: SIGNED_OUT_NOT_APPROVED });
      else setNotice({ severity: "error", text: "The releases didn't load. Nothing was approved. Try again in a minute." });
      return;
    }
    const releases = result.value.filter((p) => p.kind === "RELEASE_LICENCE");
    if (releases.length === 0) {
      setPhase({ kind: "idle" });
      setNotice({ severity: "info", text: "There is nothing to release any more." });
      return;
    }
    // A full page may have more behind it; the dialog says so rather than "all".
    setPhase({ kind: "confirm", releases, more: result.value.length === PAGE, when: "now" });
  }

  /**
   * Ask Radar's "Review the {n} releases": the same dialog, over exactly the answer's ids, each read again so only those still
   * open are offered. The server sends one id past [PAGE] when there are more (ruling 305): the first [PAGE] are read, and the
   * dialog says "these", not "all".
   */
  async function openWith(ids: string[], from: HTMLElement | null = null, when: "now" | "beforeRenewal" = "now") {
    // The opener is disabled until the flow is idle again (`phase`); this guards a press that lands in between.
    if (phase.kind !== "idle") return;
    otherOpener.current = from;
    setNotice(null);
    setPhase({ kind: "loading" });
    const unique = [...new Set(ids)];
    const wanted = unique.slice(0, PAGE);
    const results = await readEach(wanted);
    if (!mounted.current) return;
    if (results.some((r) => r.kind === "unauthenticated")) {
      setPhase({ kind: "idle" });
      setNotice({ severity: "warning", text: SIGNED_OUT_NOT_APPROVED });
      return;
    }
    if (results.some((r) => r.kind === "error" || r.kind === "scanFailed")) {
      setPhase({ kind: "idle" });
      setNotice({ severity: "error", text: "The releases didn't load. Nothing was approved. Try again in a minute." });
      return;
    }
    // A release decided, expired or gone since the answer (a 404) is not offered.
    const releases = results.flatMap((r) => (r.kind === "ok" && r.value && r.value.state === "PROPOSED" && r.value.kind === "RELEASE_LICENCE" ? [r.value] : []));
    if (releases.length === 0) {
      setPhase({ kind: "idle" });
      setNotice({ severity: "info", text: "There is nothing to release any more." });
      return;
    }
    setPhase({ kind: "confirm", releases, more: unique.length > PAGE, when });
  }

  /** Each proposal read on its own, at most [READ_CONCURRENCY] at once, the results in the ids' order. */
  async function readEach(ids: string[]): Promise<Array<FetchResult<ProposalDto>>> {
    const out = new Array<FetchResult<ProposalDto>>(ids.length);
    let next = 0;
    const worker = async () => {
      while (next < ids.length) {
        const i = next++;
        out[i] = await fetchJson<ProposalDto>(`${API}/proposals/${encodeURIComponent(ids[i])}`);
      }
    };
    await Promise.all(Array.from({ length: Math.min(READ_CONCURRENCY, ids.length) }, worker));
    return out;
  }

  /** Waits until none of `ids` is still running (held ones count as stopped), or time is up. */
  async function waitForRuns(ids: Set<string>): Promise<{ running: number; waiting: number }> {
    let last = { running: ids.size, waiting: 0 };
    const deadline = Date.now() + WAIT_MS;
    while (mounted.current && Date.now() < deadline) {
      await sleep(pollMs);
      if (!mounted.current) break;
      const result = await fetchJson<ProposalDto[]>(`${API}/proposals?state=APPROVED&size=${PAGE}`);
      if (result.kind !== "ok" || !result.value) continue;
      const still = result.value.filter((p) => ids.has(p.id));
      // A release Google never confirmed is held as UNKNOWN_OUTCOME but never runs again: the next
      // scan settles it, and the actions list counts it as unconfirmed. It is not "waiting".
      last = {
        running: still.filter((p) => p.holdReason === null).length,
        waiting: still.filter((p) => p.holdReason !== null && p.holdReason !== "UNKNOWN_OUTCOME").length,
      };
      if (last.running === 0) break;
    }
    return last;
  }

  async function confirm(ids: string[], scheduledFor?: string) {
    setPhase((p) => (p.kind === "confirm" ? { ...p, kind: "sending" } : p));
    const result: FetchResult<ApproveAllResponseDto> = await postApproveAll(ids, scheduledFor);
    if (!mounted.current) return;
    if (result.kind !== "ok" || !result.value) {
      if (outcomeUnknown(result)) {
        await settleUnclear(ids, scheduledFor);
        return;
      }
      setPhase({ kind: "idle" });
      // Spec §6: the whole call refused for its date (outside the window, or no date left before the renewal): nothing approved.
      const dateRefusal = result.kind === "error" ? scheduleRefusalText(result.error ?? result.reason) : null;
      if (result.kind === "unauthenticated") setNotice({ severity: "warning", text: SIGNED_OUT_NOT_APPROVED });
      else if (dateRefusal) setNotice({ severity: "warning", text: `Nothing was approved. ${dateRefusal}` });
      else if (result.kind === "error" && isSignInAgain(result)) setNotice({ severity: "warning", text: SIGN_IN_AGAIN_TEXT, action: "signIn" });
      else if (result.kind === "error" && result.status === 402) {
        void refresh();
        setNotice({ severity: "info", text: decisionErrorText("PAID_FEATURE"), action: "upgrade" });
      } else if (result.kind === "notFound") setNotice({ severity: "error", text: decisionErrorText("ACTIONS_UNAVAILABLE") });
      else setNotice({ severity: "error", text: "Nothing was approved. Try again in a minute." });
      return;
    }
    // `grantUrl` is ignored: only releases are sent, and a release never needs the suspend permission.
    const { approved, refused } = result.value;
    if (approved.length === 0) {
      setPhase({ kind: "idle" });
      const unavailable = refused.length > 0 && refused.every((r) => r.reason === "ACTIONS_UNAVAILABLE");
      // The guard outside the lock passed and the check inside it did not: the same refusal, and the same way out.
      if (refused.some((r) => r.reason === "SIGN_IN_AGAIN")) setNotice({ severity: "warning", text: SIGN_IN_AGAIN_TEXT, action: "signIn" });
      else setNotice({ severity: "warning", text: unavailable ? ACTIONS_OFF_REFUSED : `Nothing was approved. ${refusedText(refused)}` });
      onFinished();
      return;
    }

    await follow(approved, refused.length > 0 ? ` ${refusedText(refused)}` : "", scheduledFor);
  }

  /**
   * The request failed in a way that says nothing (a 5xx, or no answer), and it may have landed. What
   * is still open was not approved; what is not, was. Unreadable, it says it doesn't know.
   */
  async function settleUnclear(ids: string[], scheduledFor?: string) {
    setPhase({ kind: "checking" });
    const fresh = await fetchJson<ProposalDto[]>(`${API}/proposals?state=PROPOSED&size=${PAGE}`);
    if (!mounted.current) return;
    if (fresh.kind !== "ok" || !fresh.value) {
      setPhase({ kind: "idle" });
      setNotice({ severity: "warning", text: APPROVE_ALL_UNCONFIRMED });
      onFinished();
      return;
    }
    const open = new Set(fresh.value.map((p) => p.id));
    const approved = ids.filter((id) => !open.has(id));
    if (approved.length === 0) {
      setPhase({ kind: "idle" });
      setNotice({ severity: "error", text: NOT_APPROVED_AFTER_CHECK });
      onFinished();
      return;
    }
    const left = ids.length - approved.length;
    await follow(approved, left > 0 ? ` ${left} not approved.` : "", scheduledFor);
  }

  /** The approvals are in: Home drops their cards now, and hears again when the runner has worked through them. */
  async function follow(approved: string[], rest: string, scheduledFor?: string) {
    if (scheduledFor !== undefined) {
      // Nothing is due before the date (spec §3.1): no runner to wait for, and no outcome to count yet.
      setPhase({ kind: "idle" });
      setNotice({ severity: "info", text: `${scheduledAllText(approved.length, scheduledFor)}${rest}` });
      onFinished();
      return;
    }
    setPhase({ kind: "working", count: approved.length });
    onFinished();
    const left = await waitForRuns(new Set(approved));
    if (!mounted.current) return;
    const actions = await fetchJson<ActionDto[]>(`${API}/actions?page=0&size=${PAGE}`);
    if (!mounted.current) return;
    setPhase({ kind: "idle" });
    if (actions.kind !== "ok" || !actions.value) {
      setNotice({ severity: "info", text: `Approved ${approved.length} releases. What came of each will show under Activity.${rest}` });
    } else {
      const ids = new Set(approved);
      // Newest first: the first row seen for a proposal is the one that counts.
      const latest = new Map<string, ActionDto>();
      for (const a of actions.value) if (ids.has(a.proposalId) && !latest.has(a.proposalId)) latest.set(a.proposalId, a);
      const outcomes = [...latest.values()].map((a) => a.outcome);
      const count = (o: ActionDto["outcome"]) => outcomes.filter((x) => x === o).length;
      const counts = {
        released: count("DONE"),
        skipped: count("SKIPPED_CHANGED"),
        failed: count("FAILED"),
        unconfirmed: count("UNKNOWN_OUTCOME"),
        waiting: left.waiting,
        running: left.running,
      };
      const clean = counts.failed + counts.unconfirmed + counts.waiting + counts.running === 0;
      // Green only for a change Google confirmed: nothing released, however cleanly, is not a success.
      setNotice({ severity: !clean ? "warning" : counts.released > 0 ? "success" : "info", text: `${approveAllSummary(counts)}.${rest}` });
    }
    onFinished();
  }

  // No count: Home's `releaseCount` covers the priced releases only, while the dialog lists every
  // open release, unpriced ones too, and says how many it covers.
  const label = "Approve all releases";
  const busy = phase.kind !== "idle" && phase.kind !== "confirm";
  const button = !available ? null : locked ? (
    <PaidButton label={label} variant="outlined" size="small" />
  ) : (
    <Button ref={opener} variant="outlined" size="small" disabled={busy} onClick={() => void open()}>
      {label}
    </Button>
  );

  const notices = (
    <>
      {phase.kind === "checking" && (
        <Alert ref={live} tabIndex={-1} severity="info" variant="outlined" role="status" sx={{ mt: 1.5, outline: "none" }}>
          {CHECKING_APPROVAL}
          <LinearProgress aria-label="Asking Google" sx={{ mt: 1 }} />
        </Alert>
      )}
      {phase.kind === "working" && (
        <Alert ref={live} tabIndex={-1} severity="info" variant="outlined" role="status" sx={{ mt: 1.5, outline: "none" }}>
          Working through {phase.count} {phase.count === 1 ? "release" : "releases"}…
          <LinearProgress aria-label="Asking Google" sx={{ mt: 1 }} />
        </Alert>
      )}
      {notice && (
        <Alert
          ref={showing ? undefined : live}
          tabIndex={-1}
          severity={notice.severity}
          variant="outlined"
          role="status"
          sx={{ mt: 1.5, outline: "none" }}
          action={
            notice.action === "signIn" ? (
              <SignInAgainLink />
            ) : notice.action === "upgrade" ? (
              <Button color="inherit" size="small" onClick={openPlan}>
                Upgrade
              </Button>
            ) : undefined
          }
        >
          {notice.text}
        </Alert>
      )}
      {(phase.kind === "confirm" || phase.kind === "sending") && (
        <ApproveAllDialog
          releases={phase.releases}
          more={phase.more}
          currency={currency}
          planType={planType}
          busy={phase.kind === "sending"}
          scheduling
          initialWhen={phase.when}
          renewalDate={renewalDate}
          onConfirm={(ids, scheduledFor) => void confirm(ids, scheduledFor)}
          onCancel={() => {
            backToOpener.current = true;
            setPhase({ kind: "idle" });
          }}
        />
      )}
    </>
  );

  return { button, notices, openWith, phase: phase.kind };
}
