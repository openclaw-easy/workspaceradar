/**
 * The confirmation before many releases are approved at once (Rule 8): it lists exactly the
 * releases it covers, with the figure each is worth, and passes exactly those ids on. Nothing is
 * sent until the admin presses the one button that names the count. The total adds only the lines
 * priced in the domain's currency: a figure in another currency is never converted (Rule 3).
 *
 * With `scheduling` (scheduled actions spec §6) the When group offers one date for the whole list: the week before renewal only
 * when every listed release is realisable at renewal (ruling 633), else Now and On a date. Now is the default, unless the caller
 * opened it for the week before renewal (the renewal planner, spec §5.5); then nothing is sent until that date is offered.
 */
import { Button, Dialog, DialogActions, DialogContent, DialogTitle, Typography } from "@mui/material";
import { useId, useState } from "react";
import type { Currency, PlanType, ProposalDto } from "../api/types";
import { formatMoney } from "../format/money";
import { figureText, realisableOn } from "../lib/agent";
import { costOfWaitingText, renewalSuggestionText, scheduledAllExplanation, scheduleReleasesButton } from "../lib/scheduleCopy";
import { useScheduleOptions } from "../hooks/useScheduleOptions";
import { chosenDate, type When } from "../lib/schedule";
import WhenChoice from "./WhenChoice";

export interface ApproveAllDialogProps {
  releases: ProposalDto[];
  /** More are open than one approval takes: the dialog says these, not "all". */
  more?: boolean;
  /** The domain's billing currency: the total counts the lines priced in it. */
  currency: Currency;
  /** The plan declared now: every figure and the total say when it lets the admin have them (CLAUDE.md §6 risk 1). */
  planType: PlanType;
  busy: boolean;
  /** Offer a date for the whole list; the options are read once when the dialog opens. */
  scheduling?: boolean;
  /** The choice the dialog opens on: Now, or the week before renewal (the renewal planner's button). */
  initialWhen?: "now" | "beforeRenewal";
  /** The renewal date declared now, for the renewal suggestion's sentence. */
  renewalDate?: string | null;
  /** No date: run them now, as before. A date: approve them all for that date. */
  onConfirm: (ids: string[], scheduledFor?: string) => void;
  onCancel: () => void;
}

const FRESH_CHECK =
  "Each one is released only after a fresh check that the licence is still assigned. Anything that changed since the scan is skipped, not released.";

const releasesOf = (n: number) => `${n} ${n === 1 ? "release" : "releases"}`;
const addOnReleasesOf = (n: number) => `${n} add-on ${n === 1 ? "release" : "releases"}`;

export default function ApproveAllDialog({
  releases,
  more = false,
  currency,
  planType,
  busy,
  scheduling = false,
  initialWhen = "now",
  renewalDate = null,
  onConfirm,
  onCancel,
}: ApproveAllDialogProps) {
  const titleId = useId();
  const contentId = useId();
  const n = releases.length;
  const options = useScheduleOptions(scheduling);
  const [when, setWhen] = useState<When>({ kind: initialWhen });
  const offerBeforeRenewal = n > 0 && releases.every((p) => realisableOn(p, planType) === "AT_RENEWAL");
  const date = scheduling ? chosenDate(when, options, offerBeforeRenewal) : undefined;
  const dated = typeof date === "string" && options.kind === "ok" ? { date, o: options.options } : null;
  const figureOf = (p: ProposalDto) => figureText({ ...p, realisable: realisableOn(p, planType) });
  const priced = releases.filter((p) => figureOf(p) !== null && p.currency === currency);
  // Ruling 197: the plan's total adds up Workspace releases; add-on releases, on plans of their own, are summed apart.
  const sumOf = (lines: ProposalDto[], addOn: boolean) =>
    figureText({
      monthlyMinor: lines.reduce((sum, p) => sum + (p.monthlyMinor ?? 0), 0),
      currency,
      realisable: realisableOn({ realisable: "NOW", addOn }, planType),
      provenance: lines.some((p) => p.provenance === "LIST_PRICE_ESTIMATE") ? "LIST_PRICE_ESTIMATE" : "ADMIN_DECLARED",
      addOn,
      addOnCount: lines.length,
    });
  const workspace = priced.filter((p) => !p.addOn);
  const addOns = priced.filter((p) => p.addOn);
  const together = [
    workspace.length > 0 ? `${sumOf(workspace, false)}, for the ${releasesOf(workspace.length)} priced in ${currency}` : null,
    addOns.length > 0 ? `${sumOf(addOns, true)}, for the ${addOnReleasesOf(addOns.length)} priced in ${currency}` : null,
  ]
    .filter(Boolean)
    .join("; plus ");
  // Spec §2: what waiting costs, from the lines priced in the domain's currency (never converted); "may" when any is an add-on.
  // On an annual plan the Workspace seats are paid until renewal either way, so only the add-ons count (review item 2).
  const costly = planType === "ANNUAL_COMMITMENT" ? priced.filter((p) => p.addOn === true) : priced;
  const costlyMinor = costly.reduce((sum, p) => sum + (p.monthlyMinor ?? 0), 0);
  const waiting =
    dated && costly.length > 0
      ? costOfWaitingText(planType, costly.some((p) => p.addOn === true), `${formatMoney({ minorUnits: costlyMinor, currency })} ${currency}`, costly.length > 1)
      : null;

  return (
    <Dialog open onClose={busy ? undefined : onCancel} aria-labelledby={titleId} aria-describedby={contentId} fullWidth maxWidth="sm">
      <DialogTitle id={titleId}>{n === 1 ? "Approve 1 release?" : more ? `Approve these ${releasesOf(n)}?` : `Approve all ${releasesOf(n)}?`}</DialogTitle>
      <DialogContent id={contentId}>
        <Typography component="ul" sx={{ pl: 2.5, m: 0, "& li + li": { mt: 1 } }}>
          {releases.map((p) => (
            <li key={p.id}>
              <Typography component="span" sx={{ fontWeight: 600, overflowWrap: "anywhere" }}>
                {p.primaryEmail ?? "An account"}
              </Typography>
              {" — "}
              {p.skuName ?? "the licence"}
              {" — "}
              {figureOf(p) ?? "No price known"}
            </li>
          ))}
        </Typography>
        {more && (
          <Typography component="p" sx={{ mt: 2 }}>
            More are open than fit in one approval. Approve these, then come back for the rest.
          </Typography>
        )}
        {priced.length > 0 && (
          <Typography component="p" sx={{ mt: 2, fontWeight: 500 }}>
            Together: {together}.
          </Typography>
        )}
        {scheduling && (
          <WhenChoice options={options} value={when} onChange={setWhen} offerNow offerBeforeRenewal={offerBeforeRenewal} disabled={busy} />
        )}
        {dated && (
          <Typography component="div" role="status" sx={{ mt: 1.5, "& p + p": { mt: 1 } }}>
            <Typography component="p">{scheduledAllExplanation(n, dated.date, dated.o.dueTime, dated.o.zone)}</Typography>
            {when?.kind === "beforeRenewal" && renewalDate && <Typography component="p">{renewalSuggestionText(renewalDate, n > 1)}</Typography>}
            {waiting && <Typography component="p">{waiting}</Typography>}
          </Typography>
        )}
        <Typography component="p" variant="body2" sx={{ color: "text.secondary", mt: 2 }}>
          {FRESH_CHECK}
        </Typography>
      </DialogContent>
      <DialogActions sx={{ px: 3, pb: 2 }}>
        <Button onClick={onCancel} disabled={busy}>
          Cancel
        </Button>
        <Button
          variant="contained"
          onClick={() => (dated ? onConfirm(releases.map((p) => p.id), dated.date) : onConfirm(releases.map((p) => p.id)))}
          disabled={busy || date === null}
        >
          {dated ? scheduleReleasesButton(n) : `Release ${n} ${n === 1 ? "licence" : "licences"}`}
        </Button>
      </DialogActions>
    </Dialog>
  );
}
