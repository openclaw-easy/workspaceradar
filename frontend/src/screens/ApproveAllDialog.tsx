/**
 * The confirmation before many releases are approved at once (Rule 8): it lists exactly the
 * releases it covers, with the figure each is worth, and passes exactly those ids on. Nothing is
 * sent until the admin presses the one button that names the count. The total adds only the lines
 * priced in the domain's currency: a figure in another currency is never converted (Rule 3).
 */
import { Button, Dialog, DialogActions, DialogContent, DialogTitle, Typography } from "@mui/material";
import { useId } from "react";
import type { Currency, PlanType, ProposalDto } from "../api/types";
import { figureText, realisableOn } from "../lib/agent";

export interface ApproveAllDialogProps {
  releases: ProposalDto[];
  /** More are open than one approval takes: the dialog says these, not "all". */
  more?: boolean;
  /** The domain's billing currency: the total counts the lines priced in it. */
  currency: Currency;
  /** The plan declared now: every figure and the total say when it lets the admin have them (CLAUDE.md §6 risk 1). */
  planType: PlanType;
  busy: boolean;
  onConfirm: (ids: string[]) => void;
  onCancel: () => void;
}

const FRESH_CHECK =
  "Each one is released only after a fresh check that the licence is still assigned. Anything that changed since the scan is skipped, not released.";

const releasesOf = (n: number) => `${n} ${n === 1 ? "release" : "releases"}`;
const addOnReleasesOf = (n: number) => `${n} add-on ${n === 1 ? "release" : "releases"}`;

export default function ApproveAllDialog({ releases, more = false, currency, planType, busy, onConfirm, onCancel }: ApproveAllDialogProps) {
  const titleId = useId();
  const contentId = useId();
  const n = releases.length;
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
        <Typography component="p" variant="body2" sx={{ color: "text.secondary", mt: 2 }}>
          {FRESH_CHECK}
        </Typography>
      </DialogContent>
      <DialogActions sx={{ px: 3, pb: 2 }}>
        <Button onClick={onCancel} disabled={busy}>
          Cancel
        </Button>
        <Button variant="contained" onClick={() => onConfirm(releases.map((p) => p.id))} disabled={busy}>
          Release {n} {n === 1 ? "licence" : "licences"}
        </Button>
      </DialogActions>
    </Dialog>
  );
}
