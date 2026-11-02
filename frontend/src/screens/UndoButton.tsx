/**
 * Undo for one finished action (agent spec §4.7). An undo is its own approval: the button opens a
 * dialog that says what will happen, and only the dialog's button sends it. Then it waits for
 * Google to answer, as the proposal card does, and hands the words for the outcome to the caller,
 * which shows them where it has room (a table cell has none).
 */
import { Box, Button, Dialog, DialogActions, DialogContent, DialogTitle, Typography } from "@mui/material";
import { useEffect, useId, useRef, useState } from "react";
import { fetchJson, type FetchResult } from "../api/client";
import type { ActionDto, ApprovalDto } from "../api/types";
import {
  type ApproveResult,
  actionTitle,
  approveResultLink,
  approveResultText,
  approveSeverity,
  outcomeUnknown,
  pollProposal,
  proposalResult,
  settled,
  SIGNED_OUT_NOT_SAVED,
  STILL_RUNNING,
  UNDO_UNCONFIRMED,
  undoPrompt,
} from "../lib/actions";
import { decisionErrorText, SIGN_IN_AGAIN_HREF, SIGN_IN_AGAIN_LABEL } from "../lib/agent";

export interface UndoSettled {
  severity: "success" | "warning" | "error" | "info";
  text: string;
  /** What the admin can do about it, shown beside the text: "Allow in Google" for an undo held for the permission. */
  link?: { href: string; label: string } | null;
}

export interface UndoButtonProps {
  action: ActionDto;
  /** How often to ask whether Google has answered, in ms. */
  pollMs?: number;
  /**
   * The undo is on its way. From here until `onSettled` the server may stop calling the action
   * undoable, so the list keeps this button rendered (`useUndoing`), or the wait would be aborted.
   */
  onStarted?: () => void;
  /** The undo ended, or was refused: say so. Called once per press of the dialog's button. */
  onSettled: (outcome: UndoSettled) => void;
}

/** How long to wait for Google's confirmation before saying the outcome will show under Activity. */
const POLL_TIMEOUT_MS = 90_000;

/** Why the undo didn't run, or that it can't be told. Undo is never a paid feature (`AgentController.undo`), so there is no 402 to read. */
function refusalOf(result: FetchResult<ApprovalDto>): UndoSettled {
  if (result.kind === "notFound") return { severity: "error", text: "That action could not be found." };
  if (result.kind === "unauthenticated") return { severity: "warning", text: SIGNED_OUT_NOT_SAVED };
  // It may have landed, so it is never "try again": the server refuses a second undo of the same action anyway.
  if (outcomeUnknown(result)) return { severity: "warning", text: UNDO_UNCONFIRMED };
  const code = result.kind === "error" ? (result.reason ?? "") : "";
  if (code === "SIGN_IN_AGAIN") return { severity: "warning", text: decisionErrorText(code), link: { href: SIGN_IN_AGAIN_HREF, label: SIGN_IN_AGAIN_LABEL } };
  return { severity: "error", text: decisionErrorText(code) };
}

export default function UndoButton({ action: a, pollMs = 2000, onStarted, onSettled }: UndoButtonProps) {
  const titleId = useId();
  const contentId = useId();
  const [step, setStep] = useState<"idle" | "confirm" | "sending" | "polling">("idle");
  const mounted = useRef(true);
  // The poll for Google's answer, ended when the button goes so it stops asking.
  const poll = useRef<AbortController | null>(null);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
      poll.current?.abort();
    };
  }, []);

  // The dialog held focus and this button is disabled while it waits: focus stays here, not on <body>.
  const anchor = useRef<HTMLSpanElement>(null);
  useEffect(() => {
    if (step === "polling") anchor.current?.focus({ preventScroll: true });
  }, [step]);

  const prompt = undoPrompt(a);
  const busy = step === "sending" || step === "polling";

  async function send() {
    setStep("sending");
    onStarted?.();
    const result = await fetchJson<ApprovalDto>(`/api/v1/agent/actions/${encodeURIComponent(a.id)}/undo`, { method: "POST" });
    if (!mounted.current) return;
    if (result.kind !== "ok" || !result.value) {
      setStep("idle");
      onSettled(refusalOf(result));
      return;
    }
    const { proposal: approved, grantUrl } = result.value;
    let ended = approved;
    if (!settled(approved)) {
      setStep("polling");
      poll.current = new AbortController();
      const polled = await pollProposal(approved.id, { intervalMs: pollMs, timeoutMs: POLL_TIMEOUT_MS, signal: poll.current.signal });
      if (!mounted.current) return;
      if (polled) ended = polled;
    }
    const outcome: ApproveResult = settled(ended) ? proposalResult(ended) : STILL_RUNNING;
    setStep("idle");
    onSettled({ severity: approveSeverity(outcome), text: approveResultText(outcome, approved.kind), link: approveResultLink(outcome, grantUrl) });
  }

  return (
    <>
      <Box component="span" ref={anchor} tabIndex={-1} sx={{ outline: "none" }}>
      <Button size="small" disabled={busy} aria-label={`Undo: ${actionTitle(a)}${a.primaryEmail ? `, ${a.primaryEmail}` : ""}`} onClick={() => setStep("confirm")}>
        {step === "polling" ? "Undoing…" : "Undo"}
      </Button>
      </Box>
      {(step === "confirm" || step === "sending") && (
        <Dialog open onClose={busy ? undefined : () => setStep("idle")} aria-labelledby={titleId} aria-describedby={contentId} fullWidth maxWidth="sm">
          <DialogTitle id={titleId} sx={{ overflowWrap: "anywhere" }}>
            {prompt.question}
          </DialogTitle>
          <DialogContent id={contentId}>
            <Typography component="p">This is its own approval and is logged like any other change.</Typography>
          </DialogContent>
          <DialogActions sx={{ px: 3, pb: 2 }}>
            <Button onClick={() => setStep("idle")} disabled={busy}>
              Cancel
            </Button>
            <Button variant="contained" onClick={() => void send()} disabled={busy}>
              {prompt.confirm}
            </Button>
          </DialogActions>
        </Dialog>
      )}
    </>
  );
}
