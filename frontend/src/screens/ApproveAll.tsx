/**
 * Approve all releases at once (agent spec §4.7), the flow behind the button on Home: load every
 * open release, show exactly that list in a dialog, post exactly those ids, then wait while the
 * runner works through them and say what came of each: released, skipped, failed. The count is
 * read from the actions Google answered for, never from the number the admin was shown.
 *
 * The hook returns the pieces separately because the button sits beside "See all" in the header
 * while the progress and the result belong below it.
 */
import { Alert, Button, LinearProgress } from "@mui/material";
import { type ReactNode, useEffect, useRef, useState } from "react";
import { fetchJson } from "../api/client";
import type { ActionDto, ApproveAllResponseDto, Currency, ProposalDto } from "../api/types";
import { approveAllSummary, holdText } from "../lib/actions";
import { APPROVALS_LATER, decisionErrorText } from "../lib/agent";
import ApproveAllDialog from "./ApproveAllDialog";
import { PaidButton } from "./PaidFeature";

const API = "/api/v1/agent";
/** As many rows as the endpoints serve in one page. */
const PAGE = 200;
/** How long to wait for the runner before saying how many are still running. */
const WAIT_MS = 180_000;

type Phase =
  | { kind: "idle" }
  | { kind: "loading" }
  | { kind: "confirm" | "sending"; releases: ProposalDto[] }
  | { kind: "working"; count: number };

type Notice = { severity: "success" | "warning" | "error" | "info"; text: string };

export interface ApproveAllOptions {
  /** Actions are on in this deployment and there are at least two open releases. */
  available: boolean;
  releaseCount: number;
  currency: Currency;
  /** A free domain: approving is part of the paid plan. */
  locked: boolean;
  /** How often to ask whether the runner has finished, in ms. */
  pollMs: number;
  /** Everything ended: the caller asks for Home again. */
  onFinished: () => void;
}

const REFUSED: Record<string, string> = {
  ALREADY_DECIDED: "already decided",
  EXPIRED: "expired",
  NOT_FOUND: "no longer open",
  NOT_APPROVABLE: "not something to approve",
  ACTIONS_UNAVAILABLE: "approvals are not available yet",
};

const sleep = (ms: number) => new Promise<void>((resolve) => setTimeout(resolve, ms));

function refusedText(refused: ApproveAllResponseDto["refused"]): string {
  const reasons = [...new Set(refused.map((r) => REFUSED[r.reason] ?? "refused"))].join(", ");
  return `${refused.length} not approved: ${reasons}.`;
}

export function useApproveAll({ available, releaseCount, currency, locked, pollMs, onFinished }: ApproveAllOptions): {
  button: ReactNode;
  notices: ReactNode;
} {
  const [phase, setPhase] = useState<Phase>({ kind: "idle" });
  const [notice, setNotice] = useState<Notice | null>(null);
  const [grantUrl, setGrantUrl] = useState<string | null>(null);
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  async function open() {
    setNotice(null);
    setGrantUrl(null);
    setPhase({ kind: "loading" });
    const result = await fetchJson<ProposalDto[]>(`${API}/proposals?state=PROPOSED&size=${PAGE}`);
    if (!mounted.current) return;
    if (result.kind !== "ok" || !result.value) {
      setPhase({ kind: "idle" });
      setNotice({ severity: "error", text: "The releases didn't load. Nothing was approved. Try again in a minute." });
      return;
    }
    const releases = result.value.filter((p) => p.kind === "RELEASE_LICENCE");
    if (releases.length === 0) {
      setPhase({ kind: "idle" });
      setNotice({ severity: "info", text: "There is nothing to release any more." });
      return;
    }
    setPhase({ kind: "confirm", releases });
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

  async function confirm(ids: string[]) {
    setPhase((p) => (p.kind === "confirm" ? { kind: "sending", releases: p.releases } : p));
    const result = await fetchJson<ApproveAllResponseDto>(`${API}/proposals/approve-all`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ ids }),
    });
    if (!mounted.current) return;
    if (result.kind !== "ok" || !result.value) {
      setPhase({ kind: "idle" });
      const code = result.kind === "error" && result.status === 402 ? "PAID_FEATURE" : result.kind === "notFound" ? "ACTIONS_UNAVAILABLE" : "";
      setNotice({ severity: "error", text: code ? decisionErrorText(code) : "Nothing was approved. Try again in a minute." });
      return;
    }
    const { approved, refused, grantUrl: grant } = result.value;
    setGrantUrl(grant);
    if (approved.length === 0) {
      setPhase({ kind: "idle" });
      const unavailable = refused.length > 0 && refused.every((r) => r.reason === "ACTIONS_UNAVAILABLE");
      setNotice({ severity: "warning", text: unavailable ? APPROVALS_LATER : `Nothing was approved. ${refusedText(refused)}` });
      onFinished();
      return;
    }

    setPhase({ kind: "working", count: approved.length });
    const left = await waitForRuns(new Set(approved));
    if (!mounted.current) return;
    const actions = await fetchJson<ActionDto[]>(`${API}/actions?page=0&size=${PAGE}`);
    if (!mounted.current) return;
    setPhase({ kind: "idle" });
    const rest = refused.length > 0 ? ` ${refusedText(refused)}` : "";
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
      setNotice({ severity: clean ? "success" : "warning", text: `${approveAllSummary(counts)}.${rest}` });
    }
    onFinished();
  }

  const label = `Approve all ${releaseCount} releases`;
  const busy = phase.kind !== "idle" && phase.kind !== "confirm";
  const button = !available ? null : locked ? (
    <PaidButton label={label} variant="outlined" size="small" />
  ) : (
    <Button variant="outlined" size="small" disabled={busy} onClick={() => void open()}>
      {label}
    </Button>
  );

  const notices = (
    <>
      {phase.kind === "working" && (
        <Alert severity="info" variant="outlined" role="status" sx={{ mt: 1.5 }}>
          Working through {phase.count} {phase.count === 1 ? "release" : "releases"}…
          <LinearProgress aria-label="Asking Google" sx={{ mt: 1 }} />
        </Alert>
      )}
      {notice && (
        <Alert severity={notice.severity} variant="outlined" role="status" sx={{ mt: 1.5 }}>
          {notice.text}
        </Alert>
      )}
      {grantUrl && (
        <Alert
          severity="warning"
          variant="outlined"
          sx={{ mt: 1.5 }}
          action={
            <Button color="inherit" size="small" href={grantUrl}>
              Allow in Google
            </Button>
          }
        >
          {holdText("SCOPE_REQUIRED")}
        </Alert>
      )}
      {(phase.kind === "confirm" || phase.kind === "sending") && (
        <ApproveAllDialog
          releases={phase.releases}
          currency={currency}
          busy={phase.kind === "sending"}
          onConfirm={(ids) => void confirm(ids)}
          onCancel={() => setPhase({ kind: "idle" })}
        />
      )}
    </>
  );

  return { button, notices };
}
