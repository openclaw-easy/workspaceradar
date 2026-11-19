/**
 * History -- what changed between scans, and every licence released since the first one
 * (docs/FEATURES.md, Batch 4 feature 2). Reads `GET /api/v1/history`; the weekly rescan switch
 * writes `PUT /api/v1/tenant/monitoring`.
 *
 * Rule 9 shapes the copy. "Released" is only ever what two of our own finished scans show (complete
 * or partial; a partial scan's gaps never become a change, see the backend's ChangeEngine): a
 * licence on a dormant seat at one scan and gone at the next. We don't know who removed it or
 * why, and the screen says so rather than taking credit. With fewer than two finished scans
 * there is nothing to compare, which is said plainly, never shown as zero.
 *
 * Rule 8: the only control here turns *our* rescans on or off. Nothing touches the Workspace.
 *
 * Rule 3: a released licence's value was priced the same way the dashboard priced it, so a
 * list-price value is marked estimated here too, and so is the running total whenever any such
 * value feeds it (`ProvenanceFigure`).
 */
import { useEffect, useState } from "react";
import { fetchJson } from "../api/client";
import { isSignInAgain } from "../lib/agent";
import { SignInAgainAlert } from "./SignInAgain";
import type { HistoryDto, Money, ReleasedLicenceDto, ScanStatus, SeatRefDto } from "../api/types";
import { useBilling } from "../hooks/useBilling";
import { formatLongDate, formatShortDate } from "../format/date";
import { formatMoney } from "../format/money";
import { isLocked } from "../lib/billing";
import { SCAN_STATUS_LABEL } from "../lib/copy";
import { shortLicenceName } from "../lib/licence";
import { LockedFeatureCard } from "./PaidFeature";
import ProvenanceFigure from "./ProvenanceFigure";
import {
  Alert,
  Box,
  Button,
  Chip,
  FormControlLabel,
  LinearProgress,
  List,
  ListItem,
  ListItemText,
  Paper,
  Stack,
  Switch,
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

export interface HistoryProps {
  /** Refetch when the current scan's status moves on, so a scan that just finished shows up. */
  scanStatus?: string | null;
  /**
   * Rendered as Activity's History tab: the page around it already has the landmark and the
   * heading, so only the content is drawn. Alone (the agent off), History is its own page.
   */
  embedded?: boolean;
}

type Load =
  | { kind: "loading" }
  | { kind: "ok"; value: HistoryDto }
  | { kind: "unauthenticated" }
  | { kind: "locked" }
  | { kind: "error" };

function History({ scanStatus, embedded = false }: HistoryProps) {
  const { billing, refresh } = useBilling();
  const locked = isLocked(billing);
  const [load, setLoad] = useState<Load>({ kind: "loading" });

  useEffect(() => {
    // A free domain is never asked for: the endpoint would only answer 402 (billing spec §4.3).
    if (locked) return;
    let cancelled = false;
    fetchJson<HistoryDto>("/api/v1/history").then((result) => {
      if (cancelled) return;
      if (result.kind === "ok" && result.value) setLoad({ kind: "ok", value: result.value });
      else if (result.kind === "unauthenticated") setLoad({ kind: "unauthenticated" });
      else if (result.kind === "error" && result.status === 402 && result.payment?.reason === "PAID_FEATURE") {
        // Stale billing state: the server says free. Show the locked card, and catch the app up.
        setLoad({ kind: "locked" });
        void refresh();
      } else setLoad({ kind: "error" });
    });
    return () => {
      cancelled = true;
    };
  }, [scanStatus, locked, refresh]);

  let content: ReactNode;
  if (locked || load.kind === "locked") {
    content = <LockedFeatureCard title="History, weekly rescans and the weekly briefing" />;
  } else if (load.kind === "loading") {
    content = <LinearProgress aria-label="Loading history" />;
  } else if (load.kind === "unauthenticated") {
    content = (
      <Alert
        severity="warning"
        variant="outlined"
        action={
          <Button href="/oauth2/authorize" size="small">
            Reconnect Google Workspace
          </Button>
        }
      >
        Your session expired. Reconnect to pick up where you left off.
      </Alert>
    );
  } else if (load.kind === "error") {
    content = (
      <Alert severity="error" variant="outlined">
        We couldn't load your scan history. Reload to try again.
      </Alert>
    );
  } else {
    content = <HistoryView history={load.value} />;
  }

  if (embedded) return <Box>{content}</Box>;

  return (
    <Box component="main">
      <Box sx={{ mb: { xs: 2.5, md: 3.5 } }}>
        <Typography variant="overline" component="p" sx={{ color: "primary.main" }}>
          History
        </Typography>
        <Typography variant="h2" component="h1">
          What changed
        </Typography>
      </Box>
      {content}
    </Box>
  );
}

function HistoryView({ history }: { history: HistoryDto }) {
  return (
    // The story first -- what the scans found and what it saved -- then the settings that keep it
    // running, which an admin sets once.
    <Stack spacing={3.5}>
      <ReleasedCard history={history} />
      <LatestChange history={history} />
      <ScanList history={history} />
      <Box component="section" aria-labelledby="monitoring-heading">
        <Typography id="monitoring-heading" variant="h5" component="h2" sx={{ mb: 1.5 }}>
          Monitoring
        </Typography>
        <MonitoringSwitch history={history} />
      </Box>
    </Stack>
  );
}

function MonitoringSwitch({ history }: { history: HistoryDto }) {
  const [enabled, setEnabled] = useState(history.monitoringEnabled);
  const [saving, setSaving] = useState(false);
  const [failed, setFailed] = useState<"replaced" | "error" | null>(null);

  async function toggle(next: boolean) {
    setSaving(true);
    setFailed(null);
    setEnabled(next);
    const result = await fetchJson<null>("/api/v1/tenant/monitoring", {
      method: "PUT",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ enabled: next }),
    });
    setSaving(false);
    if (result.kind !== "ok") {
      // Put the switch back where the server still has it. A switch that shows a state the
      // server never saved is exactly the kind of quiet lie this product avoids.
      setEnabled(!next);
      setFailed(isSignInAgain(result) ? "replaced" : "error");
    }
  }

  return (
    <Paper variant="outlined" sx={{ p: { xs: 2, md: 2.5 } }}>
      <FormControlLabel
        control={<Switch checked={enabled} disabled={saving} onChange={(_, checked) => void toggle(checked)} />}
        label={`Rescan every ${history.intervalDays} days`}
      />
      <Typography component="p" variant="body2" sx={{ color: "text.secondary", mt: 0.5 }}>
        {enabled
          ? history.nextScanDueAfter && history.monitoringEnabled
            ? `Next rescan after ${formatLongDate(history.nextScanDueAfter.slice(0, 10))}. We use the access you already granted, read only, and never while another scan is running.`
            : "We rescan with the access you already granted, read only, and never while another scan is running."
          : "Off. Nothing is rescanned on a schedule. Opening the app starts a scan if none is recent and your plan allows one."}
      </Typography>
      {failed === "replaced" && <SignInAgainAlert sx={{ mt: 1.5 }} />}
      {failed === "error" && (
        <Alert severity="error" variant="outlined" sx={{ mt: 1.5 }}>
          We couldn't save that. The switch shows what is still in effect.
        </Alert>
      )}
    </Paper>
  );
}

function ReleasedCard({ history }: { history: HistoryDto }) {
  const released = history.released;
  if (history.finishedScanCount < 2) {
    return (
      <Alert severity="info" variant="outlined">
        History starts with your second finished scan: that is the first time there is anything to compare.
        {history.monitoringEnabled && " The weekly rescan will take care of it."}
      </Alert>
    );
  }
  return (
    <Paper
      variant="outlined"
      sx={(theme) => ({
        p: { xs: 2, md: 2.5 },
        borderLeft: `4px solid ${released.count > 0 ? theme.palette.success.main : theme.palette.divider}`,
      })}
    >
      <Grid container spacing={2} sx={{ alignItems: "baseline" }}>
        <Grid size={{ xs: 12, md: 5 }}>
          <Typography variant="figure" component="p" sx={{ fontSize: "1.75rem", lineHeight: 1.2 }}>
            {released.count} {released.count === 1 ? "licence" : "licences"}
          </Typography>
          <Typography component="p" variant="body2" sx={{ color: "text.secondary" }}>
            released since {released.since ? formatLongDate(released.since.slice(0, 10)) : "your first scan"}
          </Typography>
        </Grid>
        <Grid size={{ xs: 12, md: 7 }}>
          {released.monthlyValue ? (
            <Typography component="p">
              <ProvenanceFigure component="strong" estimated={released.items.some(isEstimated)}>
                {withCode(released.monthlyValue)} a month
              </ProvenanceFigure>{" "}
              that those licences cost while
              they sat on dormant seats.
              {released.unpricedCount > 0 && ` ${released.unpricedCount} more had no price.`}
            </Typography>
          ) : released.count > 0 ? (
            <Typography component="p">None of them had a price, so there is no figure to show.</Typography>
          ) : (
            <Typography component="p">None yet.</Typography>
          )}
          <Typography component="p" variant="body2" sx={{ color: "text.secondary", mt: 0.5 }}>
            A licence counts as released when it was on a dormant seat at one scan and gone at the next. We
            don't know who removed it or why.
          </Typography>
        </Grid>
      </Grid>
    </Paper>
  );
}

function LatestChange({ history }: { history: HistoryDto }) {
  const change = history.latestChange;
  if (!change) return null;
  const nothing =
    change.released.length === 0 &&
    change.becameDormant.length === 0 &&
    change.returnedToActivity.length === 0 &&
    change.nowCountedActive.length === 0;
  return (
    <Box>
      <Typography variant="h5" component="h2" sx={{ mb: 1 }}>
        Since the scan before
      </Typography>
      <Typography component="p" variant="body2" sx={{ color: "text.secondary", mb: 1.5 }}>
        Comparing {formatShortDate(change.fromStartedAt.slice(0, 10))} with{" "}
        {formatShortDate(change.toStartedAt.slice(0, 10))}.
      </Typography>
      {history.neverUsedLicenceCount > 0 && (
        <Typography component="p" variant="body2" sx={{ mb: 1.5 }}>
          {history.neverUsedLicenceCount === 1
            ? "1 seat has a licence bought at least 30 days ago and never used."
            : `${history.neverUsedLicenceCount} seats have a licence bought at least 30 days ago and never used.`}
        </Typography>
      )}
      {change.thresholdChanged && (
        <Alert severity="info" variant="outlined" sx={{ mb: 1.5 }}>
          These two scans used different inactivity thresholds, so we don't compare who became dormant. Released
          licences are still shown.
        </Alert>
      )}
      {nothing ? (
        <Typography component="p">Nothing changed.</Typography>
      ) : (
        <Grid container spacing={2}>
          <Grid size={{ xs: 12, md: 4 }}>
            <ChangeList title="Released" empty="None" items={change.released.map(releasedLine)} />
          </Grid>
          <Grid size={{ xs: 12, md: 4 }}>
            <ChangeList title="Became dormant" empty="None" items={change.becameDormant.map(seatLine)} />
          </Grid>
          <Grid size={{ xs: 12, md: 4 }}>
            <ChangeList title="In use again" empty="None" items={change.returnedToActivity.map(seatLine)} />
          </Grid>
          {change.nowCountedActive.length > 0 && (
            <Grid size={{ xs: 12, md: 4 }}>
              <ChangeList
                title="Now counted as active (reads mail in a mail app)"
                empty="None"
                items={change.nowCountedActive.map(seatLine)}
              />
            </Grid>
          )}
        </Grid>
      )}
    </Box>
  );
}

type Line = { key: string; primary: string; secondary?: ReactNode };

function releasedLine(r: ReleasedLicenceDto): Line {
  return {
    key: `${r.seatId}-${r.skuId}`,
    primary: r.primaryEmail,
    secondary: (
      <>
        {shortLicenceName(r.skuName) ?? `SKU ${r.skuId}`} ·{" "}
        {r.monthlyCost ? (
          <ProvenanceFigure estimated={isEstimated(r)}>{withCode(r.monthlyCost)} a month</ProvenanceFigure>
        ) : (
          "no price"
        )}
      </>
    ),
  };
}

/** A priced release whose value came from the list-price table, not from the admin. */
function isEstimated(r: ReleasedLicenceDto): boolean {
  return r.monthlyCost !== null && r.provenance === "LIST_PRICE_ESTIMATE";
}

function seatLine(s: SeatRefDto): Line {
  return { key: s.seatId, primary: s.primaryEmail };
}

function ChangeList({ title, empty, items }: { title: string; empty: string; items: Line[] }) {
  return (
    <Paper variant="outlined" sx={{ p: 2, height: "100%" }}>
      <Typography variant="subtitle1" component="h3" sx={{ fontWeight: 600 }}>
        {title} <Chip size="small" label={items.length} sx={{ ml: 0.5 }} />
      </Typography>
      {items.length === 0 ? (
        <Typography component="p" variant="body2" sx={{ color: "text.secondary", mt: 1 }}>
          {empty}
        </Typography>
      ) : (
        <List dense aria-label={title}>
          {items.map((line) => (
            <ListItem key={line.key} disableGutters>
              <ListItemText
                primary={line.primary}
                secondary={line.secondary}
                slotProps={{ primary: { sx: { overflowWrap: "anywhere" } } }}
              />
            </ListItem>
          ))}
        </List>
      )}
    </Paper>
  );
}

function ScanList({ history }: { history: HistoryDto }) {
  if (history.scans.length === 0) return null;
  return (
    <Box>
      <Typography variant="h5" component="h2" sx={{ mb: 1.5 }}>
        Recent scans
      </Typography>
      <TableContainer component={Paper} variant="outlined">
        <Table size="small" aria-label="Recent scans" sx={{ minWidth: 520, "& td, & th": { whiteSpace: "nowrap" } }}>
          <TableHead>
            <TableRow>
              <TableCell>Started</TableCell>
              <TableCell>Started by</TableCell>
              <TableCell>Result</TableCell>
              <TableCell align="right">Threshold</TableCell>
            </TableRow>
          </TableHead>
          <TableBody>
            {history.scans.map((scan) => (
              <TableRow key={scan.jobId}>
                <TableCell>{formatShortDate(scan.startedAt.slice(0, 10))}</TableCell>
                <TableCell>{scan.trigger === "SCHEDULED" ? "Weekly rescan" : "You"}</TableCell>
                <TableCell>
                  <Chip
                    size="small"
                    variant="outlined"
                    color={SCAN_STATUS_COLOR[scan.status]}
                    label={SCAN_STATUS_LABEL[scan.status]}
                  />
                </TableCell>
                <TableCell align="right">{scan.thresholdDays} days</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </TableContainer>
    </Box>
  );
}

/** A finished scan reads calm, an unfinished one stands out; a running one is neutral. */
const SCAN_STATUS_COLOR: Record<ScanStatus, "success" | "warning" | "error" | "default"> = {
  QUEUED: "default",
  ROSTER_READY: "default",
  COMPLETE: "success",
  PARTIAL: "warning",
  FAILED: "error",
};

/** "20.00 EUR" -- the app names currencies by ISO code, never by symbol. */
function withCode(money: Money): string {
  return `${formatMoney(money)} ${money.currency}`;
}

export default History;
