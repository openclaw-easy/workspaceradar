/**
 * One proposal on Home (agent spec §5.2): who it is about, what the agent proposes, why, the
 * figure it is worth, and every answer the admin can give. The figure is read from the DTO's
 * `monthlyMinor`, never from the explanation text (Rule 9), and says when the plan lets the admin
 * have it (CLAUDE.md §6 risk 1).
 *
 * Only Approve changes the domain (Rule 8), and only after the admin confirms in a dialog that
 * states the effect. Then the card waits for Google's confirmation and says plainly what came of
 * it: done, refused, skipped, unconfirmed, or held (for the permission, the rate limit, a stale
 * scan). Approve stays disabled while `actionsEnabled` is off; Not this one, Snooze and I did this
 * only record the admin's answer. A review is done by the admin in Google's Admin console, which
 * opens in a new tab.
 */
import OpenInNewRoundedIcon from "@mui/icons-material/OpenInNewRounded";
import {
  Alert,
  Box,
  Button,
  Card,
  Checkbox,
  FormControlLabel,
  LinearProgress,
  Link,
  Stack,
  TextField,
  Tooltip,
  Typography,
} from "@mui/material";
import { useEffect, useId, useRef, useState } from "react";
import { fetchJson, type FetchResult } from "../api/client";
import type { ApprovalDto, DecisionRequestDto, PlanType, ProposalDecision, ProposalDto } from "../api/types";
import { useBilling } from "../hooks/useBilling";
import {
  APPROVAL_UNCONFIRMED,
  type ApproveResult,
  approvedResult,
  approveResultLink,
  approveResultText,
  approveSeverity,
  CHECKING_APPROVAL,
  grantUrlFor,
  NOT_APPROVED_AFTER_CHECK,
  outcomeUnknown,
  pollProposal,
  proposalResult,
  settled,
  settledOnReturn,
  SIGNED_OUT_NOT_APPROVED,
  SIGNED_OUT_NOT_SAVED,
  STILL_RUNNING,
  WITHDRAW_TOO_LATE,
  withdrawApproval,
  WITHDRAWN,
} from "../lib/actions";
import { ACTIONS_OFF, decisionErrorText, figureParts, leadSentence, leaverSummaryText, planRealisable, proposalTitle, realisableOn } from "../lib/agent";
import { ESTIMATE_SOURCE } from "../lib/copy";
import { PASSKEY_REVIEW_NOTE, reviewLinkLabel } from "../lib/hygieneCopy";
import ApproveDialog from "./ApproveDialog";
import EvidenceDrawer from "./EvidenceDrawer";
import { PaidButton } from "./PaidFeature";
import { SignInAgainLink } from "./SignInAgain";

export interface ProposalCardProps {
  proposal: ProposalDto;
  /** The scan Home speaks from, for the evidence drawer; omitted, the drawer reads the latest. */
  jobId?: string;
  /** The deployment can execute approvals (`HomeDto.actionsEnabled`); false throughout step 1. */
  actionsEnabled: boolean;
  /** A free domain: Approve is part of the paid plan. */
  locked: boolean;
  /** The plan the admin declared: the confirm dialog says what Approve does to the bill on it. */
  planType: PlanType;
  renewalDate: string | null;
  /** The directory write scope is granted; false means a first suspension goes through Google's consent screen. */
  canSuspend: boolean;
  /** The admin came back to this approval (from Google's permission screen, or a link): wait for how it ends. */
  resume?: boolean;
  /** How often to ask whether Google has answered, in ms. */
  pollMs?: number;
  /**
   * The server took the answer; the caller drops the card and says what happened. For APPROVE,
   * `result` is how it ended (or that it is held, or still running). A withdrawn approval is
   * DECLINE with `WITHDRAWN`.
   */
  onDecided: (id: string, decision: ProposalDecision, result?: ApproveResult) => void;
  /**
   * An approval went out (`true`), or the server refused it and the card is back where it was
   * (`false`). Between the two the proposal is no longer open, so a refresh of the caller's list
   * drops it: the caller keeps the card rendered from its own copy until `onDecided` says how it
   * ended, or this says it never started.
   */
  onApproving?: (id: string, active: boolean) => void;
}

const SNOOZE_DAYS = 7;
/** How long to wait for Google's confirmation before saying the outcome will show under Activity. */
const POLL_TIMEOUT_MS = 90_000;
const MAX_REASON = 200;

/** Answers a closed proposal no longer takes: decided elsewhere, expired, or gone. */
const CLOSED = new Set(["ALREADY_DECIDED", "EXPIRED", "NOT_FOUND"]);

type Failure = { code: string; text: string; severity?: "warning" | "error" | "info" } | null;

type Approving =
  | "idle"
  | "confirm"
  | "sending"
  /** The answer to the approval was unclear; the proposal is being read to find out what happened. */
  | "checking"
  | "polling"
  | { kind: "settled"; result: ApproveResult; grantUrl: string | null; withdrawable: boolean };

/** A proposal already approved opens on what it stands at, or (`resume`) on waiting for it. */
function approvingFrom(p: ProposalDto, canSuspend: boolean, resume: boolean): Approving {
  if (p.state !== "APPROVED") return "idle";
  if (resume && !settledOnReturn(p, canSuspend)) return "polling";
  return { kind: "settled", result: approvedResult(p, canSuspend), grantUrl: grantUrlFor(p.id), withdrawable: p.withdrawable === true };
}

/** Why a write was refused, for the words under the card. */
function failureOf(result: FetchResult<unknown>, signedOut: string): Failure {
  if (result.kind === "notFound") return { code: "NOT_FOUND", text: "This proposal is no longer open." };
  if (result.kind === "unauthenticated") return { code: "SIGNED_OUT", text: signedOut, severity: "warning" };
  const code = result.kind === "error" ? (result.status === 402 ? "PAID_FEATURE" : (result.reason ?? result.error ?? "")) : "";
  const severity = code === "SIGN_IN_AGAIN" ? "warning" : code === "PAID_FEATURE" ? "info" : undefined;
  return { code, text: decisionErrorText(code), ...(severity ? { severity } : {}) };
}

export default function ProposalCard({
  proposal: p,
  jobId,
  actionsEnabled,
  locked,
  planType,
  renewalDate,
  canSuspend,
  resume = false,
  pollMs = 2000,
  onDecided,
  onApproving,
}: ProposalCardProps) {
  const titleId = useId();
  const { refresh, openPlan } = useBilling();
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState<Failure>(null);
  const [declining, setDeclining] = useState(false);
  const [reason, setReason] = useState("");
  const [never, setNever] = useState(false);
  const [evidenceOpen, setEvidenceOpen] = useState(false);
  const [detailsOpen, setDetailsOpen] = useState(false);
  const [approving, setApproving] = useState<Approving>(() => approvingFrom(p, canSuspend, resume));
  const [withdrawing, setWithdrawing] = useState(false);
  // A withdrawal found the row no longer approved: what the card said about its hold is over.
  const [gone, setGone] = useState(false);
  const card = useRef<HTMLDivElement>(null);
  const mounted = useRef(true);
  // The poll for Google's answer, ended when the card goes so it stops asking.
  const poll = useRef<AbortController | null>(null);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
      poll.current?.abort();
    };
  }, []);

  // The admin came back to an approval that may be running: wait for it as if they had just approved it.
  useEffect(() => {
    if (approvingFrom(p, canSuspend, resume) !== "polling") return;
    const controller = new AbortController();
    void waitForOutcome(p, grantUrlFor(p.id), (q) => settledOnReturn(q, canSuspend), controller);
    return () => controller.abort();
    // Only ever once per mount: a parent gives a card a new key when what it stands at changes.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // The confirm dialog held focus and its opener is now disabled or gone: focus moves to the card, not to <body>.
  const wasSending = useRef(false);
  useEffect(() => {
    if (wasSending.current && approving !== "sending") card.current?.focus({ preventScroll: true });
    wasSending.current = approving === "sending";
  }, [approving]);

  const title = proposalTitle(p.kind, p.skuName);
  const explanationId = `${titleId}-why`;
  const figure = figureParts({ ...p, realisable: realisableOn(p, planType) });
  const { lead, rest } = leadSentence(p.explanation);
  const isReview = p.kind === "REVIEW";
  const closed = failure !== null && CLOSED.has(failure.code);
  const waiting = approving === "sending" || approving === "checking" || approving === "polling";
  const done = typeof approving === "object";
  // The buttons a card answers with are for an open proposal; an approved one only ever offers Withdraw.
  const pending = done || p.state === "APPROVED";
  const disabled = busy || closed || waiting;
  const canWithdraw = !gone && !withdrawing && (typeof approving === "object" ? approving.withdrawable : approving === "polling" && p.withdrawable === true);
  // An approved row keeps the sentence it was approved on, and the plan may have changed since. The chip reads the plan declared
  // now, so a sentence promising another plan's timing goes (CLAUDE.md §6 risk 1). An open row is rewritten by the server.
  // An add-on release's sentence names no plan's timing, so no change of the Workspace plan outdates it (ruling 197).
  const wordsOutdated = p.state === "APPROVED" && !p.addOn && p.realisable !== "NONE" && p.realisable !== planRealisable(planType);

  async function decide(body: DecisionRequestDto) {
    setBusy(true);
    setFailure(null);
    const result = await fetchJson<void>(`/api/v1/agent/proposals/${encodeURIComponent(p.id)}/decision`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
    });
    setBusy(false);
    if (result.kind === "ok") {
      onDecided(p.id, body.decision);
      return;
    }
    setFailure(failureOf(result, SIGNED_OUT_NOT_SAVED));
  }

  /** Waits until `from` has nothing more to wait for, then says how it ended. */
  async function waitForOutcome(from: ProposalDto, grantUrl: string | null, isDone: (q: ProposalDto) => boolean, controller = new AbortController()) {
    let ended = from;
    if (!isDone(from)) {
      setApproving("polling");
      poll.current = controller;
      const polled = await pollProposal(p.id, { intervalMs: pollMs, timeoutMs: POLL_TIMEOUT_MS, signal: controller.signal, done: isDone });
      if (!mounted.current || controller.signal.aborted) return;
      if (polled) ended = polled;
    }
    const outcome = isDone(ended) ? proposalResult(ended) : STILL_RUNNING;
    setApproving({ kind: "settled", result: outcome, grantUrl, withdrawable: ended.withdrawable === true });
    onDecided(p.id, "APPROVE", outcome);
  }

  async function sendApproval() {
    setApproving("sending");
    setFailure(null);
    onApproving?.(p.id, true);
    const result = await fetchJson<ApprovalDto>(`/api/v1/agent/proposals/${encodeURIComponent(p.id)}/decision`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ decision: "APPROVE" } satisfies DecisionRequestDto),
    });
    if (!mounted.current) return;
    if (result.kind === "ok" && result.value) {
      await waitForOutcome(result.value.proposal, result.value.grantUrl, settled);
      return;
    }
    if (outcomeUnknown(result)) {
      await checkUnclearApproval();
      return;
    }
    setApproving("idle");
    const refusal = failureOf(result, SIGNED_OUT_NOT_APPROVED);
    // No longer open: Home may have stopped listing it, so the kept copy stays to say why, or the refusal would never be read.
    if (!CLOSED.has(refusal?.code ?? "")) onApproving?.(p.id, false);
    if (result.kind === "error" && result.status === 402) void refresh();
    setFailure(refusal);
  }

  /**
   * The approval may have landed (a 5xx or no answer can follow a commit), so what the admin is
   * told comes from reading the proposal, never from the failure. Unreadable, the card stays with
   * a warning: pressing Approve again is safe, since the server refuses a second answer.
   */
  async function checkUnclearApproval() {
    setApproving("checking");
    const fresh = await fetchJson<ProposalDto>(`/api/v1/agent/proposals/${encodeURIComponent(p.id)}`);
    if (!mounted.current) return;
    if (fresh.kind !== "ok" || !fresh.value) {
      setApproving("idle");
      setFailure({ code: "UNCONFIRMED", text: APPROVAL_UNCONFIRMED, severity: "warning" });
      return;
    }
    if (fresh.value.state === "PROPOSED") {
      setApproving("idle");
      onApproving?.(p.id, false);
      setFailure({ code: "NOT_APPROVED", text: NOT_APPROVED_AFTER_CHECK });
      return;
    }
    await waitForOutcome(fresh.value, grantUrlFor(p.id), settled);
  }

  async function withdraw() {
    poll.current?.abort();
    setWithdrawing(true);
    setFailure(null);
    card.current?.focus({ preventScroll: true });
    const outcome = await withdrawApproval(p.id);
    if (!mounted.current) return;
    setWithdrawing(false);
    if (outcome.kind === "withdrawn") {
      onDecided(p.id, "DECLINE", WITHDRAWN);
      return;
    }
    if (outcome.kind === "tooLate") {
      setFailure({ code: "TOO_LATE", text: WITHDRAW_TOO_LATE, severity: "info" });
      await waitForOutcome(outcome.proposal, typeof approving === "object" ? approving.grantUrl : grantUrlFor(p.id), settled);
      return;
    }
    // Refused and nothing moved. A poll this interrupted has no answer to wait for now, so the card says where it stands.
    setApproving((a) => (a === "polling" ? approvingFrom(p, canSuspend, false) : a));
    if (outcome.gone) setGone(true);
    setFailure({ code: outcome.signIn ? "SIGN_IN_AGAIN" : "WITHDRAW_FAILED", text: outcome.text, severity: outcome.severity });
  }

  function submitDecline() {
    const trimmed = reason.trim();
    void decide({ decision: "DECLINE", ...(trimmed ? { reason: trimmed } : {}), never });
  }

  const approve = !actionsEnabled ? (
    // A disabled button fires no pointer events, so the tooltip sits on a focusable wrapper.
    <Tooltip title={ACTIONS_OFF} describeChild>
      <span tabIndex={0} aria-label="Approve">
        <Button variant="contained" size="small" disabled>
          Approve
        </Button>
      </span>
    </Tooltip>
  ) : locked ? (
    <PaidButton label="Approve" variant="contained" size="small" disabled={disabled} />
  ) : (
    <Button variant="contained" size="small" disabled={disabled} onClick={() => setApproving("confirm")}>
      Approve
    </Button>
  );

  const resultLink = typeof approving === "object" ? approveResultLink(approving.result, approving.grantUrl) : null;

  return (
    <Card
      ref={card}
      component="article"
      id={`proposal-${p.id}`}
      aria-labelledby={titleId}
      tabIndex={-1}
      variant="outlined"
      sx={{
        p: { xs: 2, md: 2.5 },
        outline: "none",
        transition: "box-shadow 200ms",
        "&:focus-visible, &:focus": { boxShadow: (t) => `0 0 0 3px ${t.palette.primary.main}` },
      }}
    >
      <Stack direction={{ xs: "column", sm: "row" }} spacing={1} sx={{ justifyContent: "space-between", alignItems: { sm: "flex-start" } }}>
        <Box sx={{ minWidth: 0 }}>
          <Typography id={titleId} component="h3" variant="subtitle1" sx={{ fontWeight: 600 }}>
            {title}
          </Typography>
          {p.primaryEmail && (
            <Typography component="p" variant="body2" sx={{ fontWeight: 500, overflowWrap: "anywhere" }}>
              {p.primaryEmail}
            </Typography>
          )}
        </Box>
        {figure && (
          // The amount large, in the serif the app sets money in; what it depends on small beneath.
          // One space joins them, so the block reads as the whole figure ("14.40 EUR a month, if ...").
          <Box
            data-figure
            sx={{ flexShrink: 0, maxWidth: { sm: 300 }, textAlign: { sm: "right" } }}
            {...(p.provenance === "LIST_PRICE_ESTIMATE" ? { title: ESTIMATE_SOURCE } : {})}
          >
            <Typography component="span" variant="figure" sx={{ display: "block", fontSize: "1.5rem", lineHeight: 1.15, color: "text.primary" }}>
              {figure.amount}
            </Typography>{" "}
            <Typography component="span" variant="caption" sx={{ display: "block", color: "text.secondary", lineHeight: 1.4, mt: 0.25 }}>
              {figure.qualifier}
            </Typography>
          </Box>
        )}
      </Stack>
      {/* An open proposal says why in its first sentence; the rest (the plan's timing, storage, what to do
          first) is one click away. An approved or held one keeps all of it: that is when it matters. */}
      {!wordsOutdated && (
        <Typography id={explanationId} component="p" variant="body2" sx={{ color: "text.secondary", mt: 1, maxWidth: "75ch" }}>
          {rest === null || pending || detailsOpen ? p.explanation : lead}
          {rest !== null && !pending && (
            <>
              {" "}
              <Link
                component="button"
                type="button"
                variant="body2"
                underline="hover"
                aria-expanded={detailsOpen}
                aria-controls={explanationId}
                onClick={() => setDetailsOpen((open) => !open)}
                sx={{ verticalAlign: "baseline", fontWeight: 500 }}
              >
                {detailsOpen ? "Less" : "Details"}
              </Link>
            </>
          )}
        </Typography>
      )}

      {isReview && p.reviewOf === "ADMIN_NO_PASSKEY" && (
        <Typography component="p" variant="body2" sx={{ mt: 0.75, color: "text.secondary" }}>
          {PASSKEY_REVIEW_NOTE}
        </Typography>
      )}

      {p.leaver && (
        <Typography component="p" variant="body2" sx={{ mt: 0.75 }}>
          <span>{leaverSummaryText(p.leaver)}</span>
          {p.seatId && (
            <>
              {" · "}
              <Link href={`/people#leaver-${p.seatId}`}>Open the leaver checklist</Link>
            </>
          )}
        </Typography>
      )}

      {waiting && <LinearProgress aria-label="Asking Google" sx={{ mt: 1.75 }} />}

      {approving === "checking" && (
        <Typography component="p" variant="body2" role="status" sx={{ mt: 1 }}>
          {CHECKING_APPROVAL}
        </Typography>
      )}

      {!declining && !pending && (
        <Stack direction="row" spacing={1} useFlexGap sx={{ mt: 1.75, flexWrap: "wrap", alignItems: "center" }}>
          {isReview ? (
            <>
              {p.reviewUrl && (
                <Button
                  variant="contained"
                  size="small"
                  href={p.reviewUrl}
                  target="_blank"
                  rel="noopener noreferrer"
                  endIcon={<OpenInNewRoundedIcon fontSize="small" aria-hidden />}
                >
                  {reviewLinkLabel(p.reviewUrl)}
                </Button>
              )}
              <Button variant="outlined" size="small" disabled={disabled} onClick={() => void decide({ decision: "DONE" })}>
                I did this
              </Button>
            </>
          ) : (
            approve
          )}
          <Button size="small" disabled={disabled} onClick={() => setDeclining(true)}>
            Not this one
          </Button>
          <Button size="small" disabled={disabled} onClick={() => void decide({ decision: "SNOOZE", snoozeDays: SNOOZE_DAYS })}>
            Snooze {SNOOZE_DAYS} days
          </Button>
          {p.subjectType === "SEAT" && p.seatId && !isReview && (
            <Button size="small" onClick={() => setEvidenceOpen(true)}>
              Show evidence
            </Button>
          )}
        </Stack>
      )}

      {declining && (
        <Box
          component="form"
          onSubmit={(e) => {
            e.preventDefault();
            submitDecline();
          }}
          sx={{ mt: 1.75 }}
        >
          <TextField
            label="Why not? (optional)"
            size="small"
            fullWidth
            autoFocus
            value={reason}
            onChange={(e) => setReason(e.target.value)}
            slotProps={{ htmlInput: { maxLength: MAX_REASON } }}
            helperText="I'll keep it with the decision."
          />
          <FormControlLabel
            sx={{ mt: 0.5 }}
            control={<Checkbox size="small" checked={never} onChange={(e) => setNever(e.target.checked)} />}
            // Says what it does: on a release or suspension it is an IGNORE_SEAT preference (nothing
            // is proposed for that seat again); on a review its findings are ignored.
            label={
              isReview
                ? "Don't raise this again"
                : p.primaryEmail
                  ? `Stop proposing anything for ${p.primaryEmail}`
                  : "Stop proposing anything for this seat"
            }
          />
          <Stack direction="row" spacing={1} sx={{ mt: 0.5 }}>
            <Button type="submit" variant="contained" size="small" disabled={disabled}>
              Decline
            </Button>
            <Button
              size="small"
              disabled={busy}
              onClick={() => {
                // The form and its Cancel go: focus stays on the card, not <body>.
                card.current?.focus({ preventScroll: true });
                setDeclining(false);
              }}
            >
              Cancel
            </Button>
          </Stack>
        </Box>
      )}

      {typeof approving === "object" && !gone && (
        <Alert
          severity={approveSeverity(approving.result)}
          variant="outlined"
          sx={{ mt: 1.5 }}
          // Read back on opening the page, it isn't news; just answered, it is.
          role={p.state === "APPROVED" ? "status" : "alert"}
          action={
            resultLink ? (
              <Button color="inherit" size="small" href={resultLink.href}>
                {resultLink.label}
              </Button>
            ) : undefined
          }
        >
          {approveResultText(approving.result, p.kind)}
        </Alert>
      )}

      {canWithdraw && (
        <Button
          variant="outlined"
          size="small"
          sx={{ mt: 1 }}
          aria-label={`Withdraw approval${p.primaryEmail ? `, ${p.primaryEmail}` : ""}`}
          onClick={() => void withdraw()}
        >
          Withdraw approval
        </Button>
      )}

      {failure && (
        <Alert
          severity={failure.severity ?? (closed ? "info" : "error")}
          variant="outlined"
          sx={{ mt: 1.5 }}
          role="alert"
          action={
            failure.code === "SIGN_IN_AGAIN" ? (
              <SignInAgainLink />
            ) : failure.code === "PAID_FEATURE" ? (
              <Button color="inherit" size="small" onClick={openPlan}>
                Upgrade
              </Button>
            ) : undefined
          }
        >
          {failure.text}
        </Alert>
      )}

      {(approving === "confirm" || approving === "sending") && (
        <ApproveDialog
          proposal={p}
          planType={planType}
          renewalDate={renewalDate}
          canSuspend={canSuspend}
          busy={approving === "sending"}
          onConfirm={() => void sendApproval()}
          onCancel={() => setApproving("idle")}
        />
      )}

      {evidenceOpen && p.seatId && <EvidenceDrawer seatId={p.seatId} jobId={jobId} onClose={() => setEvidenceOpen(false)} />}
    </Card>
  );
}
