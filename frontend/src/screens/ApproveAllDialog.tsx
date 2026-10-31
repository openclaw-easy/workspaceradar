/**
 * The confirmation before many releases are approved at once (Rule 8): it lists exactly the
 * releases it covers, with the figure each is worth, and passes exactly those ids on. Nothing is
 * sent until the admin presses the one button that names the count. The total adds only the lines
 * priced in the domain's currency: a figure in another currency is never converted (Rule 3).
 */
import { Button, Dialog, DialogActions, DialogContent, DialogTitle, Typography } from "@mui/material";
import { useId } from "react";
import type { Currency, ProposalDto, Realisable } from "../api/types";
import { figureText } from "../lib/agent";

export interface ApproveAllDialogProps {
  releases: ProposalDto[];
  /** The domain's billing currency: the total counts the lines priced in it. */
  currency: Currency;
  busy: boolean;
  onConfirm: (ids: string[]) => void;
  onCancel: () => void;
}

const FRESH_CHECK =
  "Each one is released only after a fresh check that the licence is still assigned. Anything that changed since the scan is skipped, not released.";

const WHEN: Realisable[] = ["NOW", "AT_RENEWAL", "UNKNOWN_PLAN"];

/**
 * The total, qualified like each line (CLAUDE.md §6 risk 1): lines that differ in when the plan
 * lets the admin have the saving get a total each, so a figure realisable only at renewal is never
 * added into one that reads as money saved now. "now" is said only when there is more than one.
 */
function totalsOf(priced: ProposalDto[], currency: Currency): string {
  const groups = WHEN.map((realisable) => priced.filter((p) => p.realisable === realisable)).filter((g) => g.length > 0);
  return groups
    .map((group) => {
      const text = figureText({
        monthlyMinor: group.reduce((sum, p) => sum + (p.monthlyMinor ?? 0), 0),
        currency,
        realisable: group[0].realisable,
        provenance: group.some((p) => p.provenance === "LIST_PRICE_ESTIMATE") ? "LIST_PRICE_ESTIMATE" : "ADMIN_DECLARED",
      }) as string;
      return groups.length > 1 && group[0].realisable === "NOW" ? text.replace(" a month", " a month now") : text;
    })
    .join("; ");
}

const releasesOf = (n: number) => `${n} ${n === 1 ? "release" : "releases"}`;

export default function ApproveAllDialog({ releases, currency, busy, onConfirm, onCancel }: ApproveAllDialogProps) {
  const titleId = useId();
  const n = releases.length;
  const priced = releases.filter((p) => figureText(p) !== null && p.currency === currency);
  const totals = totalsOf(priced, currency);

  return (
    <Dialog open onClose={busy ? undefined : onCancel} aria-labelledby={titleId} fullWidth maxWidth="sm">
      <DialogTitle id={titleId}>{n === 1 ? "Approve 1 release?" : `Approve all ${releasesOf(n)}?`}</DialogTitle>
      <DialogContent>
        <Typography component="ul" sx={{ pl: 2.5, m: 0, "& li + li": { mt: 1 } }}>
          {releases.map((p) => (
            <li key={p.id}>
              <Typography component="span" sx={{ fontWeight: 600, overflowWrap: "anywhere" }}>
                {p.primaryEmail ?? "An account"}
              </Typography>
              {" — "}
              {p.skuName ?? "the licence"}
              {" — "}
              {figureText(p) ?? "No price known"}
            </li>
          ))}
        </Typography>
        {priced.length > 0 && (
          <Typography component="p" sx={{ mt: 2, fontWeight: 500 }}>
            Together: {totals}, for the {releasesOf(priced.length)} priced in {currency}.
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
