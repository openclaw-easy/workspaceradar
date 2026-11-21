/**
 * The two answers a scheduled card adds (scheduled actions spec §4.1, §5.2), each confirmed in a dialog before anything is sent:
 *
 * - **Change date**: the When group without Now. It opens on the row's own date while that date can still be chosen, so a
 *   `PLAN_CHANGED` row is confirmed by saving its own date again (spec §4.1), and the button then says "Confirm date"; otherwise
 *   the admin picks another. A date on Flexible or Unknown says what waiting costs, as the Approve dialog does.
 * - **Run now**: the change reaches Google within a minute, so it says what it does to the seat and the bill on the plan declared
 *   now (the sentences the Approve dialog shows), not on the plan it was scheduled under (Rule 8).
 */
import { Button, Dialog, DialogActions, DialogContent, DialogTitle, Typography } from "@mui/material";
import { useId, useState } from "react";
import type { PlanType, ProposalDto, ScheduleDto } from "../api/types";
import { approveEffectText } from "../lib/actions";
import { proposalTitle, realisableOn } from "../lib/agent";
import {
  CHANGE_DATE,
  CHANGE_DATE_TITLE,
  CONFIRM_DATE,
  costOfWaitingText,
  renewalSuggestionText,
  runNowConfirm,
  runNowTitle,
  runNowWasScheduled,
  scheduledExplanation,
  suspendedOnText,
} from "../lib/scheduleCopy";
import { useScheduleOptions } from "../hooks/useScheduleOptions";
import { chosenDate, inWindow, monthlyFigure, type OptionsState, type When } from "../lib/schedule";
import WhenChoice from "./WhenChoice";

/** The choice Change date opens on: the row's own date when it can still be chosen (as the renewal choice, if it is that one). */
function initialChoice(schedule: ScheduleDto, options: OptionsState, offerBeforeRenewal: boolean): When {
  if (options.kind !== "ok") return null;
  const o = options.options;
  if (!inWindow(schedule.scheduledFor, o)) return { kind: "date", date: "" };
  if (offerBeforeRenewal && o.beforeRenewal === schedule.scheduledFor) return { kind: "beforeRenewal" };
  return { kind: "date", date: schedule.scheduledFor };
}

export interface ChangeDateDialogProps {
  proposal: ProposalDto;
  schedule: ScheduleDto;
  planType: PlanType;
  renewalDate: string | null;
  busy: boolean;
  onConfirm: (scheduledFor: string) => void;
  onCancel: () => void;
}

export function ChangeDateDialog({ proposal: p, schedule, planType, renewalDate, busy, onConfirm, onCancel }: ChangeDateDialogProps) {
  const titleId = useId();
  const contentId = useId();
  const options = useScheduleOptions(true);
  const offerBeforeRenewal = realisableOn(p, planType) === "AT_RENEWAL";
  // Null until the admin chooses; until then the choice the options suggest (they arrive after the first render).
  const [picked, setPicked] = useState<When>(null);
  const when = picked ?? initialChoice(schedule, options, offerBeforeRenewal);
  const date = chosenDate(when, options, offerBeforeRenewal);
  const o = options.kind === "ok" ? options.options : null;
  // Ruling 659: a plan-changed row is confirmed on the plan now, so waiting is priced on its figure under it.
  const waiting = p.kind === "RELEASE_LICENCE" ? costOfWaitingText(planType, p.addOn === true, monthlyFigure(p.currentFigure ?? p)) : null;
  // Spec §4.1: saving a plan-changed row's own date again is confirming it, and the button says so.
  const confirming = p.holdReason === "PLAN_CHANGED" && date === schedule.scheduledFor;

  return (
    <Dialog open onClose={busy ? undefined : onCancel} aria-labelledby={titleId} aria-describedby={contentId} fullWidth maxWidth="sm">
      <DialogTitle id={titleId}>{CHANGE_DATE_TITLE}</DialogTitle>
      <DialogContent id={contentId}>
        <Typography component="p" sx={{ fontWeight: 600, overflowWrap: "anywhere" }}>
          {proposalTitle(p.kind, p.skuName)}
          {p.primaryEmail ? `: ${p.primaryEmail}` : ""}
        </Typography>
        <WhenChoice
          options={options}
          value={when}
          onChange={setPicked}
          offerNow={false}
          offerBeforeRenewal={offerBeforeRenewal}
          disabled={busy}
          context={p.suspendedOn ? suspendedOnText(p.suspendedOn) : undefined}
        />
        {typeof date === "string" && o && (
          <Typography component="div" role="status" sx={{ mt: 1.5, "& p + p": { mt: 1 } }}>
            <Typography component="p">{scheduledExplanation(p.kind, date, o.dueTime, o.zone)}</Typography>
            {when?.kind === "beforeRenewal" && renewalDate && <Typography component="p">{renewalSuggestionText(renewalDate)}</Typography>}
            {waiting && <Typography component="p">{waiting}</Typography>}
          </Typography>
        )}
      </DialogContent>
      <DialogActions sx={{ px: 3, pb: 2 }}>
        <Button onClick={onCancel} disabled={busy}>
          Cancel
        </Button>
        <Button variant="contained" disabled={busy || typeof date !== "string"} onClick={() => typeof date === "string" && onConfirm(date)}>
          {confirming ? CONFIRM_DATE : CHANGE_DATE}
        </Button>
      </DialogActions>
    </Dialog>
  );
}

export interface RunNowDialogProps {
  proposal: ProposalDto;
  schedule: ScheduleDto;
  planType: PlanType;
  renewalDate: string | null;
  busy: boolean;
  onConfirm: () => void;
  onCancel: () => void;
}

export function RunNowDialog({ proposal: p, schedule, planType, renewalDate, busy, onConfirm, onCancel }: RunNowDialogProps) {
  const titleId = useId();
  const contentId = useId();
  return (
    <Dialog open onClose={busy ? undefined : onCancel} aria-labelledby={titleId} aria-describedby={contentId} fullWidth maxWidth="sm">
      <DialogTitle id={titleId}>{runNowTitle(proposalTitle(p.kind, p.skuName))}</DialogTitle>
      <DialogContent id={contentId}>
        {p.primaryEmail && (
          <Typography component="p" sx={{ fontWeight: 600, overflowWrap: "anywhere", mb: 1 }}>
            {p.primaryEmail}
          </Typography>
        )}
        <Typography component="p" sx={{ mb: 1 }}>
          {runNowWasScheduled(schedule.scheduledFor)}
        </Typography>
        <Typography component="ul" sx={{ pl: 2.5, m: 0, "& li + li": { mt: 1 } }}>
          {approveEffectText(p.currentFigure ? { ...p, ...p.currentFigure } : p, planType, renewalDate).map((sentence) => (
            <li key={sentence}>{sentence}</li>
          ))}
        </Typography>
      </DialogContent>
      <DialogActions sx={{ px: 3, pb: 2 }}>
        <Button onClick={onCancel} disabled={busy}>
          Cancel
        </Button>
        <Button variant="contained" onClick={onConfirm} disabled={busy}>
          {runNowConfirm(p.kind)}
        </Button>
      </DialogActions>
    </Dialog>
  );
}
