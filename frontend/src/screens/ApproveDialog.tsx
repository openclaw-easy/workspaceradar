/**
 * The confirmation before an approved change reaches Google (Rule 8): what exactly will happen to
 * this seat, what it does to the bill on the admin's declared plan, and how to undo it. Nothing is
 * sent until the admin presses the one button that names the action.
 */
import { Button, Dialog, DialogActions, DialogContent, DialogTitle, Typography } from "@mui/material";
import { useId } from "react";
import type { PlanType, ProposalDto, ProposalKind } from "../api/types";
import { approveEffectText } from "../lib/actions";
import { proposalTitle } from "../lib/agent";

export interface ApproveDialogProps {
  proposal: ProposalDto;
  planType: PlanType;
  renewalDate: string | null;
  /** The directory write scope is already granted: a suspension needs no trip to Google first. */
  canSuspend: boolean;
  /** The approval is on its way: nothing can be pressed. */
  busy: boolean;
  onConfirm: () => void;
  onCancel: () => void;
}

const CONFIRM_LABEL: Record<ProposalKind, string> = {
  RELEASE_LICENCE: "Release licence",
  SUSPEND_USER: "Suspend account",
  UNSUSPEND_USER: "Unsuspend account",
  REASSIGN_LICENCE: "Re-assign licence",
  REVIEW: "Approve",
};

const SCOPE_NOTE =
  "The first time, Google will ask you to allow WorkspaceRadar to suspend users; you come straight back here.";

export default function ApproveDialog({ proposal: p, planType, renewalDate, canSuspend, busy, onConfirm, onCancel }: ApproveDialogProps) {
  const titleId = useId();
  const contentId = useId();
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
        <Button variant="contained" onClick={onConfirm} disabled={busy}>
          {CONFIRM_LABEL[p.kind]}
        </Button>
      </DialogActions>
    </Dialog>
  );
}
