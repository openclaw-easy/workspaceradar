/**
 * Undo for one finished action (agent spec §4.7). An undo is its own approval: the button opens a
 * dialog that says what will happen, and only the dialog's button sends it. Then it waits for
 * Google to answer, as the proposal card does, and hands the words for the outcome to the caller,
 * which shows them where it has room (a table cell has none).
 */
import { Button, Dialog, DialogActions, DialogContent, DialogTitle, Typography } from "@mui/material";
import { useEffect, useId, useRef, useState } from "react";
import { fetchJson } from "../api/client";
import type { ActionDto, ApprovalDto } from "../api/types";
import {
  type ApproveResult,
  actionTitle,
  approveResultLink,
  approveResultText,
  approveSeverity,
  pollProposal,
  proposalResult,
  settled,
  STILL_RUNNING,
  undoPrompt,
} from "../lib/actions";
import { decisionErrorText } from "../lib/agent";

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
  /** The undo ended, or was refused: say so. Called once per press of the dialog's button. */
  onSettled: (outcome: UndoSettled) => void;
}

/** How long to wait for Google's confirmation before saying the outcome will show under Activity. */
const POLL_TIMEOUT_MS = 90_000;

export default function UndoButton({ action: a, pollMs = 2000, onSettled }: UndoButtonProps) {
  const titleId = useId();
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

  const prompt = undoPrompt(a);
  const busy = step === "sending" || step === "polling";

  async function send() {
    setStep("sending");
    const result = await fetchJson<ApprovalDto>(`/api/v1/agent/actions/${encodeURIComponent(a.id)}/undo`, { method: "POST" });
    if (!mounted.current) return;
    if (result.kind !== "ok" || !result.value) {
      setStep("idle");
      // Undo is never a paid feature (`AgentController.undo`), so there is no 402 to read.
      const code = result.kind === "error" ? (result.reason ?? "") : "";
      onSettled({
        severity: "error",
        text: result.kind === "notFound" ? "That action could not be found." : decisionErrorText(code),
      });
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
      <Button size="small" disabled={busy} aria-label={`Undo: ${actionTitle(a)}${a.primaryEmail ? `, ${a.primaryEmail}` : ""}`} onClick={() => setStep("confirm")}>
        {step === "polling" ? "Undoing…" : "Undo"}
      </Button>
      {(step === "confirm" || step === "sending") && (
        <Dialog open onClose={busy ? undefined : () => setStep("idle")} aria-labelledby={titleId} fullWidth maxWidth="sm">
          <DialogTitle id={titleId} sx={{ overflowWrap: "anywhere" }}>
            {prompt.question}
          </DialogTitle>
          <DialogContent>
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
