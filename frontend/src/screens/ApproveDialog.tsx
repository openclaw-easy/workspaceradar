/**
 * The confirmation before an approved change reaches Google (Rule 8): what exactly will happen to
 * this seat, what it does to the bill on the admin's declared plan, and how to undo it. Nothing is
 * sent until the admin presses the one button that names the action.
 *
 * With `scheduling` (scheduled actions spec §5.1) a When group sits under the plan-effect sentences: Now, the default, is the
 * approval it always was; a date makes the approval one for that date, says what that means, and the button says "Schedule".
 */
import { Alert, Button, Dialog, DialogActions, DialogContent, DialogTitle, Typography } from "@mui/material";
import { RELEASE_AFTER_UNRESOLVED, RELEASE_WAIT_FOR_TRANSFER } from "../lib/transferCopy";
import { useId, useState } from "react";
import type { PlanType, ProposalDto, ProposalKind } from "../api/types";
import { approveEffectText } from "../lib/actions";
import { proposalTitle, realisableOn } from "../lib/agent";
import { costOfWaitingText, renewalSuggestionText, scheduleButton, scheduledExplanation, suspendedOnText } from "../lib/scheduleCopy";
import { useScheduleOptions } from "../hooks/useScheduleOptions";
import { chosenDate, monthlyFigure, type When } from "../lib/schedule";
import WhenChoice from "./WhenChoice";

export interface ApproveDialogProps {
  proposal: ProposalDto;
  planType: PlanType;
  renewalDate: string | null;
  /** The directory write scope is already granted: a suspension needs no trip to Google first. */
  canSuspend: boolean;
  /** The approval is on its way: nothing can be pressed. */
  busy: boolean;
  /** Offer a date (actions are on and the kind can be scheduled, spec §1.1); the options are read once when the dialog opens. */
  scheduling?: boolean;
  /** No date: run now, as before dates existed. A date: approve it for that date (spec §1). */
  onConfirm: (scheduledFor?: string) => void;
  onCancel: () => void;
}

const CONFIRM_LABEL: Record<ProposalKind, string> = {
  RELEASE_LICENCE: "Release licence",
  SUSPEND_USER: "Suspend account",
  UNSUSPEND_USER: "Unsuspend account",
  REASSIGN_LICENCE: "Re-assign licence",
  REVIEW: "Approve",
  TRANSFER_DATA: "Transfer files",
};

const SCOPE_NOTE =
  "The first time, Google will ask you to allow WorkspaceRadar to suspend users; you come straight back here.";

export default function ApproveDialog({ proposal: p, planType, renewalDate, canSuspend, busy, scheduling = false, onConfirm, onCancel }: ApproveDialogProps) {
  const titleId = useId();
  const contentId = useId();
  const options = useScheduleOptions(scheduling);
  const [when, setWhen] = useState<When>({ kind: "now" });
  // Spec §2, ruling 633: the week before renewal only for a figure realisable at renewal under the plan declared now.
  const offerBeforeRenewal = realisableOn(p, planType) === "AT_RENEWAL";
  const date = scheduling ? chosenDate(when, options, offerBeforeRenewal) : undefined;
  const o = options.kind === "ok" ? options.options : null;
  const dated = typeof date === "string" && o !== null ? { date, o } : null;
  const waiting = p.kind === "RELEASE_LICENCE" ? costOfWaitingText(planType, p.addOn === true, monthlyFigure(p)) : null;
  return (
    <Dialog open onClose={busy ? undefined : onCancel} aria-labelledby={titleId} aria-describedby={contentId} fullWidth maxWidth="sm">
      <DialogTitle id={titleId}>{proposalTitle(p.kind, p.skuName)}?</DialogTitle>
      <DialogContent id={contentId}>
        {p.primaryEmail && (
          <Typography component="p" sx={{ fontWeight: 600, overflowWrap: "anywhere", mb: 1 }}>
            {p.primaryEmail}
          </Typography>
        )}
        <Typography component="ul" sx={{ pl: 2.5, m: 0, "& li + li": { mt: 1 } }}>
          {approveEffectText(p, planType, renewalDate).map((sentence) => (
            <li key={sentence}>{sentence}</li>
          ))}
        </Typography>
        {scheduling && (
          <WhenChoice
            options={options}
            value={when}
            onChange={setWhen}
            offerNow
            offerBeforeRenewal={offerBeforeRenewal}
            disabled={busy}
            context={p.suspendedOn ? suspendedOnText(p.suspendedOn) : undefined}
          />
        )}
        {dated && (
          <Typography component="div" role="status" sx={{ mt: 1.5, "& p + p": { mt: 1 } }}>
            <Typography component="p">{scheduledExplanation(p.kind, dated.date, dated.o.dueTime, dated.o.zone)}</Typography>
            {when?.kind === "beforeRenewal" && renewalDate && <Typography component="p">{renewalSuggestionText(renewalDate)}</Typography>}
            {waiting && <Typography component="p">{waiting}</Typography>}
          </Typography>
        )}
        {p.transferUnresolved === true && (
          <Alert severity="warning" variant="outlined" sx={{ mt: 2 }}>
            {RELEASE_AFTER_UNRESOLVED}
          </Alert>
        )}
        {p.transferUnfinished === true && (
          <Alert severity="warning" variant="outlined" sx={{ mt: 2 }}>
            {RELEASE_WAIT_FOR_TRANSFER}
          </Alert>
        )}
        {p.kind === "SUSPEND_USER" && !canSuspend && (
          <Typography component="p" variant="body2" sx={{ color: "text.secondary", mt: 2 }}>
            {SCOPE_NOTE}
          </Typography>
        )}
      </DialogContent>
      <DialogActions sx={{ px: 3, pb: 2 }}>
        <Button onClick={onCancel} disabled={busy}>
          Cancel
        </Button>
        <Button variant="contained" onClick={() => (dated ? onConfirm(dated.date) : onConfirm())} disabled={busy || date === null}>
          {dated ? scheduleButton(p.kind) : CONFIRM_LABEL[p.kind]}
        </Button>
      </DialogActions>
    </Dialog>
  );
}
