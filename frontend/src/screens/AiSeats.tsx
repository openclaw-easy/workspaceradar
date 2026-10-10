/**
 * AI seats -- who holds a paid Gemini add-on, and whether they used Gemini inside Workspace apps
 * in the scan window (docs/FEATURES.md, Batch 4 feature 1). Reads `GET /api/v1/scans/{id}/ai-seats`.
 *
 * The word this screen must never use is "unused". Google's Gemini activity log only covers
 * Gemini inside Workspace apps (Gmail, Docs, Meet and so on); the standalone Gemini app is not in
 * it. So "no activity" is stated as exactly that -- "no Gemini activity in Workspace apps" --
 * and the coverage caveat sits next to the figure it qualifies, not in a footnote.
 *
 * Every state that is not a fact about the domain says so: a scan still running, a scan from
 * before this view existed, a listing we could not read, and an activity log we could not read
 * are four different sentences, and none of them renders as "no AI seats" (the same "absence of
 * data is unknown" rule the dormancy verdicts follow).
 *
 * Rule 8: read-only. There is no action on this screen that removes an add-on.
 */
import { useEffect, useState } from "react";
import { fetchJson } from "../api/client";
import type { AiSeatDto, AiSeatsDto, Money, ScanStatus } from "../api/types";
import { useBilling } from "../hooks/useBilling";
import { formatLongDate, formatShortDate } from "../format/date";
import { formatMoney, formatMoneyOrDash } from "../format/money";
import { isLocked } from "../lib/billing";
import { AI_COVERAGE_NOTE } from "../lib/copy";
import { LockedFeatureCard } from "./PaidFeature";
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
import Grid from "@mui/material/Grid";
import type { ReactNode } from "react";

export interface AiSeatsProps {
  jobId: string;
  /** The scan's status from `App`'s poller. The view is refetched when it changes, so a view
   *  opened while the scan is still running fills in once it finishes. */
  scanStatus?: ScanStatus | null;
}

type Load =
  | { kind: "loading" }
  | { kind: "ok"; value: AiSeatsDto }
  | { kind: "unauthenticated" }
  | { kind: "scanFailed" }
  | { kind: "locked" }
  | { kind: "error" };

const VERDICT_LABEL: Record<AiSeatDto["verdict"], string> = {
  IN_USE: "Used Gemini",
  NO_ACTIVITY_IN_APPS: "No Gemini activity in Workspace apps",
  NOT_JUDGED: "Not judged",
};

const NOT_JUDGED_DETAIL: Record<NonNullable<AiSeatDto["notJudgedReason"]>, string> = {
  ACTIVITY_UNAVAILABLE: "the activity log could not be read",
  ACCOUNT_TOO_NEW: "account is newer than the window",
  FIRST_OBSERVATION: "first scan, so when the add-on was assigned is unknown",
  ASSIGNED_RECENTLY: "add-on first seen inside the window",
};

function AiSeats({ jobId, scanStatus }: AiSeatsProps) {
  const { billing, refresh } = useBilling();
  const locked = isLocked(billing);
  const [load, setLoad] = useState<Load>({ kind: "loading" });

  useEffect(() => {
    if (locked) return;
    let cancelled = false;
    fetchJson<AiSeatsDto>(`/api/v1/scans/${jobId}/ai-seats`).then((result) => {
      if (cancelled) return;
      if (result.kind === "ok" && result.value) setLoad({ kind: "ok", value: result.value });
      else if (result.kind === "unauthenticated") setLoad({ kind: "unauthenticated" });
      else if (result.kind === "scanFailed") setLoad({ kind: "scanFailed" });
      else if (result.kind === "error" && result.status === 402 && result.payment?.reason === "PAID_FEATURE") {
        // Stale billing state: the server says free. Show the locked card, and catch the app up.
        setLoad({ kind: "locked" });
        void refresh();
      } else setLoad({ kind: "error" });
    });
    return () => {
      cancelled = true;
    };
  }, [jobId, scanStatus, locked, refresh]);

  return <AiFrame>{locked || load.kind === "locked" ? <LockedFeatureCard title="AI seats view" /> : body(load)}</AiFrame>;
}

function body(load: Load): ReactNode {
  switch (load.kind) {
    case "loading":
      return <LinearProgress aria-label="Loading AI seats" />;
    case "unauthenticated":
      return (
        <Alert severity="warning" variant="outlined" action={<ReconnectButton />}>
          Your session expired. Reconnect to pick up where you left off.
        </Alert>
      );
    case "scanFailed":
      return (
        <Alert severity="error" variant="outlined">
          This scan stopped before it finished, so there is no AI seat view for it.
        </Alert>
      );
    case "error":
      return (
        <Alert severity="error" variant="outlined">
          We couldn't load the AI seat view. Reload to try again.
        </Alert>
      );
    case "ok":
      return ready(load.value);
  }
}

function ready(view: AiSeatsDto): ReactNode {
  if (view.state === "PENDING") {
    return (
      <Stack spacing={1.5} sx={{ maxWidth: 420 }}>
        <Typography component="p">The scan is still running. AI seats appear when it finishes.</Typography>
        <LinearProgress aria-hidden />
      </Stack>
    );
  }
  if (view.state === "NOT_RECORDED") {
    return (
      <Alert severity="info" variant="outlined">
        This scan ran before AI seats were checked. Your next scan will include them.
      </Alert>
    );
  }
  if (view.state === "UNAVAILABLE") {
    return view.unavailableReason === "PERMISSION_DENIED" ? (
      <Alert severity="warning" variant="outlined" action={<ReconnectButton />}>
        We couldn't read which Gemini add-ons your domain holds, because Google refused the request. Reconnect to
        grant access, then scan again. Your licence figures are not affected.
      </Alert>
    ) : (
      <Alert severity="warning" variant="outlined">
        We couldn't check AI seats on this scan, so we can't say whether anyone holds a Gemini add-on. Your
        licence figures are not affected. Try another scan later.
      </Alert>
    );
  }
  if (view.seatCount === 0) {
    return (
      <Alert severity="success" variant="outlined">
        No one in your domain holds a paid Gemini add-on, so there is nothing to check here.
      </Alert>
    );
  }
  return <ReadyView view={view} />;
}

function ReadyView({ view }: { view: AiSeatsDto }) {
  const activityDenied = view.activityFetched === false;
  return (
    <Stack spacing={3}>
      {activityDenied && (
        <Alert
          severity="warning"
          variant="outlined"
          action={view.activityUnavailableReason === "PERMISSION_DENIED" ? <ReconnectButton /> : undefined}
        >
          {view.activityUnavailableReason === "PERMISSION_DENIED"
            ? "We can see who holds a Gemini add-on, but not whether they used it: the Gemini activity permission has not been granted. Reconnect to grant it, then scan again."
            : "We can see who holds a Gemini add-on, but Google's Gemini activity log could not be read on this scan, so no seat has been judged."}
        </Alert>
      )}

      <Grid container spacing={2}>
        <Grid size={{ xs: 6, md: 3 }}>
          <Stat label="Hold a Gemini add-on" value={view.seatCount} />
        </Grid>
        <Grid size={{ xs: 6, md: 3 }}>
          <Stat label="Used Gemini" value={view.inUseCount} />
        </Grid>
        <Grid size={{ xs: 6, md: 3 }}>
          <Stat label="No Gemini activity in Workspace apps" value={view.noActivityCount} />
        </Grid>
        <Grid size={{ xs: 6, md: 3 }}>
          <Stat label="Not judged" value={view.notJudgedCount} />
        </Grid>
      </Grid>

      <CostLine view={view} />

      <Box>
        {view.windowStart && view.windowEnd && (
          <Typography component="p" variant="body2" sx={{ color: "text.secondary" }}>
            Activity checked from {formatLongDate(view.windowStart.slice(0, 10))} to{" "}
            {formatLongDate(lastDayOf(view.windowEnd))}.
            {view.windowDegraded &&
              " That is shorter than your scan threshold: Google keeps Gemini activity for 180 days, and none before 20 June 2025."}
          </Typography>
        )}
        <Typography component="p" variant="body2" sx={{ color: "text.secondary", mt: 0.5 }}>
          {AI_COVERAGE_NOTE}
        </Typography>
      </Box>

      <TableContainer component={Paper} variant="outlined">
        {/* A fixed minimum width, so on a phone the table scrolls inside its own frame instead of
            crushing each address into one-character lines. The page itself never scrolls sideways. */}
        <Table size="small" aria-label="AI seats" sx={{ minWidth: 760 }}>
          <TableHead>
            <TableRow>
              <TableCell>Person</TableCell>
              <TableCell>Add-on</TableCell>
              <TableCell>Gemini activity</TableCell>
              <TableCell align="right">Events</TableCell>
              <TableCell>Last used</TableCell>
              <TableCell align="right">Monthly cost</TableCell>
            </TableRow>
          </TableHead>
          <TableBody>
            {view.seats.map((seat) => (
              <TableRow key={`${seat.seatId}-${seat.skuId}`}>
                <TableCell component="th" scope="row" sx={{ minWidth: 220, overflowWrap: "anywhere" }}>
                  {seat.primaryEmail}
                </TableCell>
                <TableCell sx={{ minWidth: 160 }}>
                  {seat.skuName}
                  <Typography component="span" variant="caption" sx={{ display: "block", color: "text.secondary" }}>
                    SKU {seat.skuId}
                  </Typography>
                </TableCell>
                <TableCell>
                  <VerdictChip seat={seat} />
                </TableCell>
                <TableCell align="right">{seat.geminiEventCount ?? "–"}</TableCell>
                <TableCell>
                  {seat.lastGeminiActivityAt ? formatShortDate(seat.lastGeminiActivityAt.slice(0, 10)) : "–"}
                </TableCell>
                <TableCell align="right">{withCode(seat.monthlyCost)}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </TableContainer>
    </Stack>
  );
}

function CostLine({ view }: { view: AiSeatsDto }) {
  if (view.noActivityCount === 0) return null;
  const unpriced = view.noActivityUnpricedCount;
  const settingsHint =
    "Google publishes no list price for Gemini add-ons. Enter what you pay for the add-on's SKU in Settings to see it here.";
  return (
    <Paper variant="outlined" sx={{ p: { xs: 2, md: 2.5 } }}>
      {view.noActivityMonthlyCost ? (
        <Typography component="p">
          <Box component="strong" sx={{ fontSize: "1.25rem" }}>
            {withCode(view.noActivityMonthlyCost)} a month
          </Box>{" "}
          is spent on Gemini add-ons held by people with no Gemini activity in Workspace apps.
          {unpriced > 0 && ` ${unpriced} more ${unpriced === 1 ? "seat has" : "seats have"} no price yet.`}
        </Typography>
      ) : (
        <Typography component="p">{settingsHint}</Typography>
      )}
      {view.noActivityMonthlyCost && unpriced > 0 && (
        <Typography component="p" variant="body2" sx={{ color: "text.secondary", mt: 0.5 }}>
          {settingsHint}
        </Typography>
      )}
      <Typography component="p" variant="body2" sx={{ color: "text.secondary", mt: 0.5 }}>
        Not added to your licence savings: this is a separate figure, so no seat is counted twice.
      </Typography>
    </Paper>
  );
}

function VerdictChip({ seat }: { seat: AiSeatDto }) {
  const label =
    seat.verdict === "NOT_JUDGED" && seat.notJudgedReason
      ? `${VERDICT_LABEL.NOT_JUDGED}: ${NOT_JUDGED_DETAIL[seat.notJudgedReason]}`
      : VERDICT_LABEL[seat.verdict];
  const color = seat.verdict === "IN_USE" ? "success" : seat.verdict === "NO_ACTIVITY_IN_APPS" ? "warning" : "default";
  return <Chip size="small" variant="outlined" color={color} label={label} sx={{ maxWidth: "100%" }} />;
}

function Stat({ label, value }: { label: string; value: number }) {
  return (
    <Paper variant="outlined" sx={{ p: 2, height: "100%" }}>
      <Typography variant="h4" component="p">
        {value}
      </Typography>
      <Typography variant="body2" component="p" sx={{ color: "text.secondary" }}>
        {label}
      </Typography>
    </Paper>
  );
}

function ReconnectButton() {
  return (
    <Button href="/oauth2/authorize" size="small">
      Reconnect Google Workspace
    </Button>
  );
}

/** "20.00 EUR" -- the app names currencies by ISO code, never by symbol. Null stays a dash. */
function withCode(money: Money | null): string {
  return money ? `${formatMoney(money)} ${money.currency}` : formatMoneyOrDash(null);
}

/** The window's end is exclusive (midnight after the scan day); the last day covered is the day before. */
function lastDayOf(exclusiveEnd: string): string {
  return new Date(Date.parse(exclusiveEnd) - 86_400_000).toISOString().slice(0, 10);
}

function AiFrame({ children }: { children: ReactNode }) {
  return (
    <Box component="main">
      <Box sx={{ mb: { xs: 2.5, md: 3.5 } }}>
        <Typography variant="overline" component="p" sx={{ color: "primary.main" }}>
          AI seats
        </Typography>
        <Typography variant="h2" component="h1">
          Gemini add-ons
        </Typography>
      </Box>
      {children}
    </Box>
  );
}

export default AiSeats;
