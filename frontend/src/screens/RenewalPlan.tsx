/**
 * Renewal planner (docs/FEATURES.md, Batch 4 feature 3). Shown on the Dashboard, under the
 * reconciliation, for annual-commitment tenants only: on an annual plan, licences usually can't be
 * reduced until renewal (CLAUDE.md §6, risk 1), so this is the list to take into that conversation.
 *
 * - It is never shown for another plan. `Dashboard` only renders it for `ANNUAL_COMMITMENT`, and
 *   the endpoint answers `NOT_ANNUAL` anyway.
 * - Without a renewal date, or with one in the past, it asks for the date instead of guessing.
 * - Its total is the savings envelope's own at-renewal figure. No number appears here that the
 *   reconciliation above does not already show.
 * - Rule 8: it ranks and exports. Nothing on it releases a licence. Scheduled actions spec §5.5: a seat whose release is
 *   scheduled says so, and "Schedule these releases for {renewal − 7}" only opens the approve-all dialog over the open releases
 *   among these seats, with the week before renewal chosen; the admin confirms the list and the date there (ruling 619).
 * - Rule 3: a seat priced from the list price is marked estimated, and so is the total whenever
 *   any such seat feeds it -- through `ProvenanceFigure`, the treatment every money screen shares.
 */
import { useEffect, useRef, useState } from "react";
import { fetchJson, scheduleOptions } from "../api/client";
import type { AtRiskGroupDto, Currency, Money, ProposalDto, RenewalPlanDto, RenewalSeatDto } from "../api/types";
import { useBilling } from "../hooks/useBilling";
import { useHashScroll } from "../hooks/useHashScroll";
import { formatLongDate, formatShortDate } from "../format/date";
import { formatMoney } from "../format/money";
import { isLocked } from "../lib/billing";
import { realisableOn } from "../lib/agent";
import { releaseScheduledFor, SCHEDULE_THESE_NOTE, scheduleTheseFor } from "../lib/scheduleCopy";
import { useApproveAll } from "./ApproveAll";
import { PaidButton } from "./PaidFeature";
import ProvenanceFigure from "./ProvenanceFigure";
import { listPriceNote } from "../lib/copy";
import DownloadRoundedIcon from "@mui/icons-material/DownloadRounded";
import {
  Alert,
  Box,
  Button,
  Chip,
  LinearProgress,
  Paper,
  Stack,
  Table,
  TableBody,
  TableCell,
  TableContainer,
  TableHead,
  TableRow,
  Typography,
} from "@mui/material";

export interface RenewalPlanProps {
  jobId: string;
  /** Opens Settings, where the renewal date is declared. Optional, like `Reconciliation`'s. */
  onDeclarePlan?: () => void;
  /** The domain's billing currency: the approve-all dialog's total counts the lines priced in it (never converted). */
  currency?: Currency;
  /** How often the approve-all flow asks whether the runner has finished, in ms. */
  pollMs?: number;
}

/** Spec §5.5: what the schedule button needs, read only for a READY plan with seats; null until read, or when it is not offered. */
type ScheduleOffer = { date: string; ids: string[] } | null;

/** Shown under a list-price total. This screen is annual-only, and an annual tenant is priced at
 *  Google's annual-commitment rates, so the note says they match the plan rather than warning. */
const LIST_PRICE_ON_ANNUAL_NOTE = `${listPriceNote("ANNUAL_COMMITMENT")} Enter what you pay in Settings for an exact figure.`;

/** How many seats show before "Show all". The CSV always has every one. */
const RENEWAL_PREVIEW_ROWS = 10;

type Load = { kind: "loading" } | { kind: "ok"; value: RenewalPlanDto } | { kind: "error" };

function RenewalPlan({ jobId, onDeclarePlan, currency, pollMs = 2000 }: RenewalPlanProps) {
  const { billing } = useBilling();
  const [load, setLoad] = useState<Load>({ kind: "loading" });
  const [showAll, setShowAll] = useState(false);
  // Read again after a scheduling: the rows say "Release scheduled for", and the button counts what is still open.
  const [reread, setReread] = useState(0);
  const [offer, setOffer] = useState<ScheduleOffer>(null);
  const scheduleButton = useRef<HTMLButtonElement>(null);
  const locked = isLocked(billing);
  const approveAll = useApproveAll({
    available: true,
    currency: currency ?? (load.kind === "ok" ? load.value.atRenewalTotal?.currency : undefined) ?? "EUR",
    planType: "ANNUAL_COMMITMENT",
    locked,
    pollMs,
    onFinished: () => setReread((n) => n + 1),
    renewalDate: load.kind === "ok" ? load.value.renewalDate : null,
  });

  useEffect(() => {
    let cancelled = false;
    fetchJson<RenewalPlanDto>(`/api/v1/scans/${jobId}/renewal-plan`).then((result) => {
      if (cancelled) return;
      setLoad((previous) => {
        if (result.kind === "ok" && result.value) return { kind: "ok", value: result.value };
        // A read again after a scheduling that fails keeps the plan on screen.
        return reread > 0 && previous.kind === "ok" ? previous : { kind: "error" };
      });
    });
    return () => {
      cancelled = true;
    };
    // `reread` is read inside on purpose: only a read again keeps the plan through a failure.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [jobId, reread]);

  // Spec §5.5 (ruling 619): offered only when the week before renewal can be chosen today (the server's options say so) and at
  // least one open release among these seats is realisable at renewal. Either read failing (actions off: 404) offers nothing.
  const seatIds = load.kind === "ok" && load.value.state === "READY" ? load.value.seats.map((seat) => seat.seatId).join(",") : "";
  useEffect(() => {
    if (seatIds === "") return;
    let cancelled = false;
    const seats = new Set(seatIds.split(","));
    Promise.all([scheduleOptions(), fetchJson<ProposalDto[]>("/api/v1/agent/proposals?state=PROPOSED&size=200")])
      .then(([options, open]) => {
        if (cancelled) return;
        const date = options.kind === "ok" ? options.options.beforeRenewal : null;
        const ids =
          open.kind === "ok" && Array.isArray(open.value)
            ? open.value
                .filter(
                  (p) =>
                    p.state === "PROPOSED" &&
                    p.kind === "RELEASE_LICENCE" &&
                    p.undoOfActionId === null &&
                    p.seatId !== null &&
                    seats.has(p.seatId) &&
                    realisableOn(p, "ANNUAL_COMMITMENT") === "AT_RENEWAL",
                )
                .map((p) => p.id)
            : [];
        setOffer(date && ids.length > 0 ? { date, ids } : null);
      })
      .catch(() => {
        if (!cancelled) setOffer(null);
      });
    return () => {
      cancelled = true;
    };
  }, [seatIds, reread]);
  // Spec 2026-11-20 §2.4: before the early returns (Rules of Hooks); the anchor exists only on a READY plan.
  useHashScroll(["renewal-plan"], load.kind === "ok" && load.value.state === "READY");

  if (load.kind === "loading") return <LinearProgress aria-label="Loading renewal plan" sx={{ mt: 3 }} />;
  if (load.kind === "error") {
    return (
      <Alert severity="error" variant="outlined" sx={{ mt: 3 }}>
        We couldn't load the renewal plan. Reload to try again.
      </Alert>
    );
  }

  const plan = load.value;
  const declare = onDeclarePlan && (
    <Button size="small" onClick={onDeclarePlan}>
      Add renewal date
    </Button>
  );
  if (plan.state === "NEEDS_RENEWAL_DATE") {
    return (
      <Alert severity="info" variant="outlined" action={declare} sx={{ mt: 3 }}>
        Add your renewal date to see which seats to release when your annual commitment renews.
      </Alert>
    );
  }
  if (plan.state === "RENEWAL_PASSED") {
    return (
      <Alert severity="warning" variant="outlined" action={declare} sx={{ mt: 3 }}>
        The renewal date you gave ({formatLongDate(plan.renewalDate!)}) has passed. Add the next one to plan for it.
      </Alert>
    );
  }
  if (plan.state !== "READY") return null;

  const shown = showAll ? plan.seats : plan.seats.slice(0, RENEWAL_PREVIEW_ROWS);
  const totalEstimated = plan.seats.some(isEstimated);
  return (
    <Paper component="section" id="renewal-plan" aria-labelledby="renewal-plan-title" variant="outlined" sx={{ mt: 3, p: { xs: 2, md: 3 } }}>
      <Stack direction={{ xs: "column", sm: "row" }} spacing={1.5} sx={{ justifyContent: "space-between", mb: 2 }}>
        <Box>
          <Typography id="renewal-plan-title" variant="h5" component="h2">
            Renewal plan
          </Typography>
          <Typography component="p" variant="body2" sx={{ color: "text.secondary" }}>
            Renews on {formatLongDate(plan.renewalDate!)}, {daysPhrase(plan.daysToRenewal!)}.
          </Typography>
        </Box>
        {plan.seats.length > 0 && (
          <Box>
            {isLocked(billing) ? (
              <PaidButton label="Download plan (CSV)" variant="outlined" size="small" />
            ) : (
              <Button
                href={`/api/v1/scans/${jobId}/renewal-plan.csv`}
                variant="outlined"
                size="small"
                startIcon={<DownloadRoundedIcon />}
              >
                Download plan (CSV)
              </Button>
            )}
          </Box>
        )}
      </Stack>

      {plan.seats.length === 0 ? (
        <Typography component="p">No dormant seat holds a licence, so there is nothing to release at renewal.</Typography>
      ) : (
        <>
          <Typography component="p" sx={{ mb: 1 }}>
            {plan.atRenewalTotal ? (
              <>
                <ProvenanceFigure component="strong" estimated={totalEstimated}>
                  {withCode(plan.atRenewalTotal)} a month
                </ProvenanceFigure>{" "}
                releasable at renewal if you renew for fewer licences, across{" "}
                {plan.seats.length} dormant {plan.seats.length === 1 ? "seat" : "seats"}, biggest saving first.
              </>
            ) : (
              <>
                {plan.seats.length} dormant {plan.seats.length === 1 ? "seat" : "seats"}, but{" "}
                {noPriceYet(plan.seats.length)}
              </>
            )}
          </Typography>
          {plan.listPriceOnAnnualPlan && (
            <Typography component="p" variant="body2" sx={{ color: "text.secondary", mb: 2 }}>
              {LIST_PRICE_ON_ANNUAL_NOTE}
            </Typography>
          )}
          <TableContainer component={Paper} variant="outlined">
            <Table size="small" aria-label="Renewal plan" sx={{ minWidth: 640 }}>
              <TableHead>
                <TableRow>
                  <TableCell align="right">#</TableCell>
                  <TableCell>Person</TableCell>
                  <TableCell>Licences</TableCell>
                  <TableCell align="right">Saves if you renew for fewer</TableCell>
                  <TableCell>Evidence</TableCell>
                  <TableCell align="right">Days inactive</TableCell>
                </TableRow>
              </TableHead>
              <TableBody>
                {shown.map((seat, i) => (
                  <SeatRow key={seat.seatId} rank={i + 1} seat={seat} />
                ))}
              </TableBody>
            </Table>
          </TableContainer>
          {plan.seats.length > RENEWAL_PREVIEW_ROWS && (
            <Button size="small" sx={{ mt: 1.5 }} onClick={() => setShowAll((v) => !v)}>
              {showAll ? "Show the top 10" : `Show all ${plan.seats.length}`}
            </Button>
          )}
          {offer && (
            <Box sx={{ mt: 2 }}>
              {locked ? (
                <PaidButton label={scheduleTheseFor(offer.date)} variant="outlined" size="small" />
              ) : (
                <Button
                  ref={scheduleButton}
                  variant="outlined"
                  size="small"
                  disabled={approveAll.phase !== "idle"}
                  onClick={() => void approveAll.openWith(offer.ids, scheduleButton.current, "beforeRenewal")}
                >
                  {scheduleTheseFor(offer.date)}
                </Button>
              )}
              <Typography component="p" variant="caption" sx={{ display: "block", color: "text.secondary", mt: 0.5 }}>
                {SCHEDULE_THESE_NOTE}
              </Typography>
            </Box>
          )}
          {approveAll.notices}
        </>
      )}

      {plan.atRiskBeforeRenewal && (
        <AtRiskGroup group={plan.atRiskBeforeRenewal} annualNoteShown={plan.listPriceOnAnnualPlan && plan.seats.length > 0} />
      )}
    </Paper>
  );
}

/** "none of its licences has" for one seat, "none of their licences have" for several. */
function noPriceYet(seatCount: number): string {
  return seatCount === 1 ? "none of its licences has a price yet." : "none of their licences have a price yet.";
}

/**
 * Seats projected to go unused by renewal. A projection, never a verdict (CLAUDE.md §6 risk 1): its
 * own group, kept out of `atRenewalTotal` above so the releasable total never counts a seat that
 * isn't dormant yet. Its total carries its provenance like every other money figure (Rule 3), and
 * the list-price note, unless the dormant section above already showed it.
 */
function AtRiskGroup({ group, annualNoteShown }: { group: AtRiskGroupDto; annualNoteShown: boolean }) {
  const estimated = group.monthlyTotal !== null && group.provenance === "LIST_PRICE_ESTIMATE";
  const n = group.seatCount;
  const unpriced = group.unpricedLicenceCount;
  return (
    <Box sx={{ mt: 3, pt: 3, borderTop: 1, borderColor: "divider" }}>
      <Typography variant="h3" component="h3" sx={{ mb: 1 }}>
        Likely unused by renewal
      </Typography>
      <Typography component="p" sx={{ mb: 1.5 }}>
        {n} {n === 1 ? "seat is" : "seats are"} projected to go unused before your renewal
        {group.monthlyTotal ? (
          <>
            {" ("}
            <ProvenanceFigure estimated={estimated}>{withCode(group.monthlyTotal)}</ProvenanceFigure>
            {" a month)."}
          </>
        ) : (
          `, and ${noPriceYet(n)}`
        )}
        {group.monthlyTotal && unpriced > 0 && ` ${unpriced} more ${unpriced === 1 ? "licence has" : "licences have"} no price.`}{" "}
        This is a projection. Not included in the releasable total.
      </Typography>
      {estimated && !annualNoteShown && (
        <Typography component="p" variant="body2" sx={{ color: "text.secondary", mb: 1.5 }}>
          {LIST_PRICE_ON_ANNUAL_NOTE}
        </Typography>
      )}
      <Box component="ul" sx={{ listStyle: "none", m: 0, p: 0, display: "grid", gap: 0.5 }}>
        {group.seats.map((s) => (
          <Box component="li" key={s.seatId} sx={{ typography: "body2" }}>
            {s.primaryEmail} — projected {formatShortDate(s.projectedDormantOn)}
          </Box>
        ))}
      </Box>
    </Box>
  );
}

function SeatRow({ rank, seat }: { rank: number; seat: RenewalSeatDto }) {
  return (
    <TableRow>
      <TableCell align="right">{rank}</TableCell>
      <TableCell component="th" scope="row" sx={{ overflowWrap: "anywhere", minWidth: 200 }}>
        {seat.primaryEmail}
        {seat.suspended && <Chip size="small" label="Suspended" variant="outlined" sx={{ ml: 1 }} />}
        {seat.scheduledFor && (
          <Typography component="span" variant="caption" sx={{ display: "block", color: "text.secondary" }}>
            {releaseScheduledFor(seat.scheduledFor)}
          </Typography>
        )}
      </TableCell>
      <TableCell>{seat.skuIds.join(", ")}</TableCell>
      <TableCell align="right">
        {seat.monthlyAtRenewal ? (
          <ProvenanceFigure estimated={isEstimated(seat)}>{withCode(seat.monthlyAtRenewal)}</ProvenanceFigure>
        ) : (
          "No price"
        )}
        {seat.monthlyAtRenewal && seat.unpricedLicenceCount > 0 && (
          <Typography component="span" variant="caption" sx={{ display: "block", color: "text.secondary" }}>
            + {seat.unpricedLicenceCount} unpriced
          </Typography>
        )}
      </TableCell>
      <TableCell>{seat.confidence === "HIGH" ? "Complete" : "Some reports missing"}</TableCell>
      <TableCell align="right">{seat.daysInactive ?? "–"}</TableCell>
    </TableRow>
  );
}

/** A priced seat whose price came from the list-price table, not from the admin. */
function isEstimated(seat: RenewalSeatDto): boolean {
  return seat.monthlyAtRenewal !== null && seat.provenance === "LIST_PRICE_ESTIMATE";
}

function daysPhrase(days: number): string {
  if (days === 0) return "today";
  if (days === 1) return "tomorrow";
  return `in ${days} days`;
}

function withCode(money: Money): string {
  return `${formatMoney(money)} ${money.currency}`;
}

export default RenewalPlan;
