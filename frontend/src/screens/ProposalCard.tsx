/**
 * One proposal on Home (agent spec §5.2): who it is about, what the agent proposes, why, the
 * figure it is worth, and every answer the admin can give. The figure is read from the DTO's
 * `monthlyMinor`, never from the explanation text (Rule 9), and says when the plan lets the admin
 * have it (CLAUDE.md §6 risk 1).
 *
 * Nothing here changes the domain (Rule 8). Approve stays disabled until execution ships
 * (`actionsEnabled`); Not this one, Snooze and I did this only record the admin's answer. A review
 * is done by the admin in Google's Admin console, which opens in a new tab.
 */
import OpenInNewRoundedIcon from "@mui/icons-material/OpenInNewRounded";
import {
  Alert,
  Box,
  Button,
  Card,
  Checkbox,
  Chip,
  FormControlLabel,
  Stack,
  TextField,
  Tooltip,
  Typography,
} from "@mui/material";
import { useId, useState } from "react";
import { fetchJson } from "../api/client";
import type { DecisionRequestDto, ProposalDecision, ProposalDto } from "../api/types";
import { APPROVALS_LATER, decisionErrorText, figureText, proposalTitle } from "../lib/agent";
import { ESTIMATE_SOURCE } from "../lib/copy";
import EvidenceDrawer from "./EvidenceDrawer";
import { PaidButton } from "./PaidFeature";

export interface ProposalCardProps {
  proposal: ProposalDto;
  /** The scan Home speaks from, for the evidence drawer; omitted, the drawer reads the latest. */
  jobId?: string;
  /** The deployment can execute approvals (`HomeDto.actionsEnabled`); false throughout step 1. */
  actionsEnabled: boolean;
  /** A free domain: Approve is part of the paid plan. */
  locked: boolean;
  /** The server took the answer; the caller drops the card and says what happened. */
  onDecided: (id: string, decision: ProposalDecision) => void;
}

const SNOOZE_DAYS = 7;
const MAX_REASON = 200;

/** Answers a closed proposal no longer takes: decided elsewhere, expired, or gone. */
const CLOSED = new Set(["ALREADY_DECIDED", "EXPIRED", "NOT_FOUND"]);

type Failure = { code: string; text: string } | null;

export default function ProposalCard({ proposal: p, jobId, actionsEnabled, locked, onDecided }: ProposalCardProps) {
  const titleId = useId();
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState<Failure>(null);
  const [declining, setDeclining] = useState(false);
  const [reason, setReason] = useState("");
  const [never, setNever] = useState(false);
  const [evidenceOpen, setEvidenceOpen] = useState(false);

  const title = proposalTitle(p.kind, p.skuName);
  const figure = figureText(p);
  const isReview = p.kind === "REVIEW";
  const closed = failure !== null && CLOSED.has(failure.code);
  const disabled = busy || closed;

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
    if (result.kind === "notFound") {
      setFailure({ code: "NOT_FOUND", text: "This proposal is no longer open." });
      return;
    }
    const code = result.kind === "error" ? (result.reason ?? result.error ?? "") : "";
    setFailure({ code, text: decisionErrorText(code) });
  }

  function submitDecline() {
    const trimmed = reason.trim();
    void decide({ decision: "DECLINE", ...(trimmed ? { reason: trimmed } : {}), never });
  }

  const approve = !actionsEnabled ? (
    // A disabled button fires no pointer events, so the tooltip sits on a focusable wrapper.
    <Tooltip title={APPROVALS_LATER} describeChild>
      <span tabIndex={0} aria-label="Approve">
        <Button variant="contained" size="small" disabled>
          Approve
        </Button>
      </span>
    </Tooltip>
  ) : locked ? (
    <PaidButton label="Approve" variant="contained" size="small" disabled={disabled} />
  ) : (
    <Button variant="contained" size="small" disabled={disabled} onClick={() => void decide({ decision: "APPROVE" })}>
      Approve
    </Button>
  );

  return (
    <Card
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
          <Chip
            label={figure}
            color="primary"
            variant="outlined"
            sx={{ alignSelf: { xs: "flex-start", sm: "auto" }, fontWeight: 600 }}
            {...(p.provenance === "LIST_PRICE_ESTIMATE" ? { title: ESTIMATE_SOURCE } : {})}
          />
        )}
      </Stack>
      <Typography component="p" variant="body2" sx={{ color: "text.secondary", mt: 1, maxWidth: "75ch" }}>
        {p.explanation}
      </Typography>

      {!declining && (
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
                  Open Admin console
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
            helperText="It helps me propose better next time."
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
            <Button size="small" disabled={busy} onClick={() => setDeclining(false)}>
              Cancel
            </Button>
          </Stack>
        </Box>
      )}

      {failure && (
        <Alert severity={closed ? "info" : "error"} variant="outlined" sx={{ mt: 1.5 }} role="alert">
          {failure.text}
        </Alert>
      )}

      {evidenceOpen && p.seatId && <EvidenceDrawer seatId={p.seatId} jobId={jobId} onClose={() => setEvidenceOpen(false)} />}
    </Card>
  );
}
