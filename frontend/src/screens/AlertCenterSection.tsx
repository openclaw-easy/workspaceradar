/**
 * Alert center spec 2026-11-21 §5.1: "Google's alerts", right after "Google-flagged sign-ins" (should-have #13), so a leaked
 * password is never counted twice without saying so (ruling 910). Per alert type: how many, the highest severity, open or closed,
 * and the latest day, from Google's alert center, the 30 days before the scan. Never who: the endpoint carries no person.
 *
 * Shown only with `ALERT_CENTER_ENABLED` on: Security does not mount this with the flag off, so nothing is asked for, and an `OFF`
 * answer renders nothing. The one rule: what Radar could not read is never "no alerts". The one button is Google's permission
 * screen, at the app's own `/oauth2/grant` (never an address an answer supplies), and the offer quotes Google's wording first
 * (ruling 917). Rule 8: Radar changes no alert.
 */
import { Alert, Box, Button, Card, Link, Paper, Table, TableBody, TableCell, TableContainer, TableHead, TableRow, Typography } from "@mui/material";
import { useEffect, useRef, useState } from "react";
import { fetchJson } from "../api/client";
import type { AlertCenterDto, AlertGroupDto, AlertOverlap } from "../api/types";
import { useGrantNotice } from "../hooks/useGrantNotice";
import { useHashScroll } from "../hooks/useHashScroll";
import { ALERT_CENTER_GRANT_URL } from "../lib/actions";
import {
  ALERTS_HEADING,
  ALERTS_INTRO,
  ALERTS_LOAD_FAILED,
  ALERTS_NEXT_SCAN,
  ALERTS_NOT_READABLE,
  ALERTS_OFFER_BUTTON,
  ALERTS_OFFER_TEXT,
  ALERTS_OFFER_WORDING,
  ALERTS_ALLOW_AGAIN,
  ALERTS_PARTIAL_NONE_SEEN,
  ALERTS_SECTION_ID,
  ALERTS_UNREAD,
  ALERTS_WAITING,
  alertsNotAllowed,
  alertsRefused,
  COL_COUNT,
  COL_LATEST,
  COL_SEVERITY,
  COL_STATUS,
  COL_TYPE,
  CONSOLE_LINK,
  countText,
  EDITION_NOTE,
  latestText,
  noAlerts,
  overlapText,
  partialText,
  severityText,
  statusText,
  summaryText,
  TABLE_ALERTS,
  windowText,
} from "../lib/alertCenter";

const count = (v: unknown): number => (typeof v === "number" && Number.isFinite(v) && v > 0 ? Math.floor(v) : 0);
const text = (v: unknown): string | null => (typeof v === "string" && v.trim() ? v : null);
const SEVERITIES = ["HIGH", "MEDIUM", "LOW"] as const;
const OVERLAPS: readonly AlertOverlap[] = ["ACCOUNT_WARNING", "ADMIN_CHANGE"];
/** Only Google's admin console: anything else an answer carried is not linked. */
const CONSOLE = "https://admin.google.com/ac/ac";

function group(v: unknown): AlertGroupDto | null {
  if (typeof v !== "object" || v === null) return null;
  const g = v as Partial<AlertGroupDto>;
  if (typeof g.type !== "string" || typeof g.latestOn !== "string") return null;
  return {
    type: g.type,
    source: typeof g.source === "string" ? g.source : "",
    count: count(g.count),
    latestOn: g.latestOn,
    severity: SEVERITIES.includes(g.severity as (typeof SEVERITIES)[number]) ? (g.severity as AlertGroupDto["severity"]) : null,
    open: count(g.open),
    closed: count(g.closed),
    statusUnknown: count(g.statusUnknown),
    overlap: OVERLAPS.includes(g.overlap as AlertOverlap) ? (g.overlap as AlertOverlap) : null,
  };
}

/** The documented answer, or null: anything else steps aside rather than breaking Security. */
function shaped(v: unknown): AlertCenterDto | null {
  if (typeof v !== "object" || v === null) return null;
  const d = v as Partial<AlertCenterDto>;
  if (typeof d.state !== "string") return null;
  return {
    state: d.state,
    windowStart: text(d.windowStart),
    windowEnd: text(d.windowEnd),
    groups: Array.isArray(d.groups) ? d.groups.map(group).filter((g): g is AlertGroupDto => g !== null) : [],
    total: count(d.total),
    high: count(d.high),
    open: count(d.open),
    partial: d.partial === true,
    reason: text(d.reason),
    refusedReason: text(d.refusedReason),
    consoleUrl: d.consoleUrl === CONSOLE ? CONSOLE : null,
  };
}

export default function AlertCenterSection({ jobId, scanStatus = null }: { jobId: string; scanStatus?: string | null }) {
  const notice = useGrantNotice("ALERT_CENTER");
  const [data, setData] = useState<AlertCenterDto | null>(null);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    let cancelled = false;
    fetchJson<AlertCenterDto>(`/api/v1/scans/${encodeURIComponent(jobId)}/alert-center`).then((result) => {
      if (cancelled) return;
      if (result.kind === "error") {
        // Never blank, never "no alerts": what is already shown stays, with the note.
        setFailed(true);
        return;
      }
      setFailed(false);
      setData(result.kind === "ok" ? shaped(result.value) : null);
    });
    return () => {
      cancelled = true;
    };
  }, [jobId, scanStatus]);

  // The grant's return trip: the notice takes the focus, so a screen reader hears it and the keyboard starts there.
  const noticeRef = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (notice !== null) noticeRef.current?.focus();
  }, [notice]);

  const shown = failed || notice !== null || (data !== null && data.state !== "OFF");
  useHashScroll([ALERTS_SECTION_ID], shown);
  if (!shown) return null;

  return (
    <Card id={ALERTS_SECTION_ID} variant="outlined" component="section" aria-labelledby="google-alerts-heading" sx={{ p: { xs: 2, md: 2.5 }, mb: 3 }}>
      <Typography id="google-alerts-heading" variant="h3" component="h2" sx={{ mb: 0.5 }}>
        {ALERTS_HEADING}
      </Typography>
      <Typography component="p" variant="body2" sx={{ color: "text.secondary", mb: 1.5 }}>
        {ALERTS_INTRO}
      </Typography>
      {notice && (
        <Alert ref={noticeRef} tabIndex={-1} severity={notice.severity} variant="outlined" role="status" sx={{ mb: 1.5 }}>
          {notice.text}
        </Alert>
      )}
      {failed && (
        <Alert severity="warning" variant="outlined" sx={{ mb: 1.5 }}>
          {ALERTS_LOAD_FAILED}
        </Alert>
      )}
      {data !== null && data.state !== "OFF" && <Body data={data} />}
    </Card>
  );
}

function Body({ data }: { data: AlertCenterDto }) {
  switch (data.state) {
    case "OFFER":
      return (
        <>
          <Typography component="p" variant="body2" sx={{ mb: 1 }}>
            {ALERTS_OFFER_TEXT}
          </Typography>
          <Typography component="p" variant="body2" sx={{ mb: 1.5, color: "text.secondary" }}>
            {ALERTS_OFFER_WORDING}
          </Typography>
          <Button variant="contained" href={ALERT_CENTER_GRANT_URL}>
            {ALERTS_OFFER_BUTTON}
          </Button>
        </>
      );
    case "WAITING":
      return (
        <Typography component="p" variant="body2" role="status">
          {ALERTS_WAITING}
        </Typography>
      );
    case "NEXT_SCAN":
      return (
        <Typography component="p" variant="body2" role="status">
          {ALERTS_NEXT_SCAN}
        </Typography>
      );
    case "NOT_ALLOWED":
      return (
        <Alert
          severity="warning"
          variant="outlined"
          action={
            <Button color="inherit" size="small" href={ALERT_CENTER_GRANT_URL}>
              {ALERTS_ALLOW_AGAIN}
            </Button>
          }
        >
          {alertsNotAllowed(data.refusedReason)}
        </Alert>
      );
    case "REFUSED":
      return (
        <Alert severity="warning" variant="outlined">
          {alertsRefused(data.refusedReason)}
        </Alert>
      );
    case "NOT_READABLE":
      return (
        <Alert severity="warning" variant="outlined">
          {ALERTS_NOT_READABLE}
        </Alert>
      );
    case "READ":
    case "PARTIAL":
      return <Read data={data} />;
    default:
      // UNREAD, and any state this screen does not know: nothing is claimed.
      return (
        <Alert severity="warning" variant="outlined">
          {ALERTS_UNREAD}
        </Alert>
      );
  }
}

const WRAP = { overflowWrap: "anywhere" } as const;
const ONLY_SM_UP = { display: { xs: "none", sm: "table-cell" } } as const;
const CAPTION = { display: "block", color: "text.secondary", mt: 1 } as const;

function Read({ data }: { data: AlertCenterDto }) {
  const partial = data.state === "PARTIAL";
  const window = windowText(data.windowStart, data.windowEnd);
  return (
    <>
      {window && (
        <Typography component="p" variant="body2" sx={{ mb: 1.5 }}>
          {window}
        </Typography>
      )}
      {partial && data.groups.length > 0 && (
        <Alert severity="info" variant="outlined" sx={{ mb: 1.5 }}>
          {partialText(data.reason)}
        </Alert>
      )}
      {data.groups.length === 0 ? (
        <Typography component="p" variant="body2">
          {partial ? ALERTS_PARTIAL_NONE_SEEN : noAlerts(data.windowStart, data.windowEnd)}
        </Typography>
      ) : (
        <>
          <Typography component="p" variant="body2" sx={{ mb: 1.5 }}>
            {summaryText(data.total, data.high, data.open, partial)}
          </Typography>
          <TableContainer component={Paper} variant="outlined">
            <Table size="small" aria-label={TABLE_ALERTS}>
              <TableHead>
                <TableRow>
                  <TableCell component="th" scope="col">{COL_TYPE}</TableCell>
                  <TableCell component="th" scope="col" sx={ONLY_SM_UP}>{COL_COUNT}</TableCell>
                  <TableCell component="th" scope="col" sx={ONLY_SM_UP}>{COL_SEVERITY}</TableCell>
                  <TableCell component="th" scope="col" sx={ONLY_SM_UP}>{COL_STATUS}</TableCell>
                  <TableCell component="th" scope="col" sx={ONLY_SM_UP}>{COL_LATEST}</TableCell>
                </TableRow>
              </TableHead>
              <TableBody>
                {data.groups.map((g, i) => (
                  <GroupRow key={`${g.source}|${g.type}|${i}`} row={g} partial={partial} />
                ))}
              </TableBody>
            </Table>
          </TableContainer>
        </>
      )}
      <Typography component="p" variant="caption" sx={CAPTION}>
        {EDITION_NOTE}
      </Typography>
      {data.consoleUrl && (
        <Typography component="p" variant="body2" sx={{ mt: 1 }}>
          <Link href={data.consoleUrl} target="_blank" rel="noopener noreferrer">
            {CONSOLE_LINK}
          </Link>
        </Typography>
      )}
    </>
  );
}

function GroupRow({ row, partial }: { row: AlertGroupDto; partial: boolean }) {
  const n = countText(row.count, partial);
  const severity = severityText(row.severity);
  const status = statusText(row);
  const latest = latestText(row.latestOn);
  const also = overlapText(row.overlap);
  return (
    <TableRow sx={{ verticalAlign: "top" }}>
      <TableCell component="th" scope="row" sx={WRAP}>
        <Box component="span" sx={{ fontWeight: 500 }}>
          {row.type}
        </Box>
        {row.source && row.source !== row.type && (
          <Box component="span" sx={{ display: "block", color: "text.secondary", typography: "caption", mt: 0.25 }}>
            {row.source}
          </Box>
        )}
        {/* At a phone's width the columns go: their figures follow the type, labelled (as the token log section). */}
        <Box component="span" sx={{ display: { xs: "block", sm: "none" }, color: "text.secondary", typography: "caption", mt: 0.25 }}>
          {`${COL_COUNT}: ${n} · ${COL_SEVERITY}: ${severity} · ${COL_STATUS}: ${status} · ${COL_LATEST}: ${latest}`}
        </Box>
        {also && (
          <Box component="span" sx={{ display: "block", color: "text.secondary", typography: "caption", mt: 0.25 }}>
            {also}
          </Box>
        )}
      </TableCell>
      <TableCell sx={ONLY_SM_UP}>{n}</TableCell>
      <TableCell sx={ONLY_SM_UP}>{severity}</TableCell>
      <TableCell sx={ONLY_SM_UP}>{status}</TableCell>
      <TableCell sx={{ ...ONLY_SM_UP, whiteSpace: "nowrap" }}>{latest}</TableCell>
    </TableRow>
  );
}
