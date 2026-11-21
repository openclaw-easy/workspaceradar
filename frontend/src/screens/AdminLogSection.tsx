/**
 * Spec 2026-11-19 (admin log) §2.3: what was changed in the Admin console, from Google's admin log. A record, not a finding:
 * nothing here asks for a decision. Unknown is its own answer: a part of the log that could not be read is named, and never
 * reads as "no changes". Rule 8: Radar reads the log; it changes nothing.
 */
import { Alert, Box, Button, Card, Chip, Link, Stack, Typography } from "@mui/material";
import { useEffect, useState } from "react";
import { fetchJson } from "../api/client";
import type { AdminLogDto, AdminLogGroup, AdminLogRowDto, AdminLogSinceDto } from "../api/types";
import { formatLongDate } from "../format/date";
import { useHashScroll } from "../hooks/useHashScroll";
import { visuallyHidden } from "../styles/visuallyHidden";
import {
  ADMIN_LOG_FOOTER,
  ADMIN_LOG_INTRO,
  ADMIN_LOG_INTRO_FULL,
  ADMIN_LOG_NOT_READ,
  ADMIN_LOG_NOTHING,
  ADMIN_LOG_NOTHING_FULL,
  adminLogPartlyUnread,
  AUTOMATIC,
  EVIDENCE_LINK,
  FILTER_EMPTY,
  LOAD_FAILED,
  LOADING,
  NEW_TAB,
  SETTINGS_KEPT,
  SHOW_FULL,
  SHOW_FULL_LABEL,
  SINCE_SCAN_ADMIN_LABEL,
  SINCE_SCAN_HEADING,
  SINCE_SCAN_LATEST_FAILED,
  SINCE_SCAN_NOTHING,
  SINCE_SCAN_PARTLY,
  sinceScanCaption,
  TRUNCATED,
} from "./AdminLogCopy";

type Filter = "all" | "access" | "accounts" | "settings";
const FILTERS: Array<{ value: Filter; label: string; groups: AdminLogGroup[] | null }> = [
  { value: "all", label: "Everything", groups: null },
  { value: "access", label: "Access and sign-in", groups: ["ADMIN_ACCESS", "MAIL_ACCESS", "SIGN_IN", "APP_ACCESS"] },
  { value: "accounts", label: "Accounts and leavers", groups: ["ACCOUNTS", "OFFBOARDING"] },
  { value: "settings", label: "Settings", groups: ["SETTINGS", "LICENSING"] },
];

export default function AdminLogSection({ jobId, scanStatus = null }: { jobId: string; scanStatus?: string | null }) {
  // `request` carries a counter so a failed six-month read can be asked for again. Its parent keys it by the job, so its
  // state is one scan's. Ruling 366: `?adminLog=full` (Ask Radar's mail-access link, whose count is of the 6-month view) opens
  // it in that view; read once, on mount, from `window.location` so a screen rendered without a router works.
  const [request, setRequest] = useState(() => ({
    full: typeof window !== "undefined" && new URLSearchParams(window.location.search).get("adminLog") === "full",
    n: 0,
  }));
  const [data, setData] = useState<AdminLogDto | null>(null);
  const [failed, setFailed] = useState(false);
  const [doneKey, setDoneKey] = useState<string | null>(null);
  const [filter, setFilter] = useState<Filter>("all");
  const full = request.full;
  const key = `${jobId}|${full}|${request.n}|${scanStatus}`;
  const loading = doneKey !== key;

  useEffect(() => {
    let cancelled = false;
    fetchJson<AdminLogDto>(`/api/v1/scans/${jobId}/admin-log${full ? "?full=true" : ""}`).then((result) => {
      if (cancelled) return;
      setDoneKey(key);
      if (result.kind === "error") {
        // Never blank, never "none": what is already shown stays, with the note.
        setFailed(true);
        return;
      }
      setFailed(false);
      // Shape-checked: anything but the documented answer steps aside rather than breaking Security.
      setData(result.kind === "ok" && result.value && Array.isArray(result.value.days) ? result.value : null);
    });
    return () => {
      cancelled = true;
    };
  }, [jobId, full, key]);
  // Spec 2026-11-20 §2.4: `/security#admin-changes` scrolls once this card is rendered, which waits on its own fetch.
  // Not on PENDING or NOT_RECORDED: no card is drawn then, and a later READY must still scroll.
  useHashScroll(["admin-changes"], failed || (data !== null && data.state !== "PENDING" && data.state !== "NOT_RECORDED"));

  if (data === null && failed) {
    return (
      <Card id="admin-changes" variant="outlined" component="section" aria-labelledby="admin-log-heading" sx={{ p: { xs: 2, md: 2.5 }, mb: 3 }}>
        <Typography id="admin-log-heading" variant="h3" component="h2" sx={{ mb: 0.5 }}>
          Admin changes
        </Typography>
        <Alert severity="warning" variant="outlined">
          {LOAD_FAILED}
        </Alert>
      </Card>
    );
  }
  if (data === null || data.state === "PENDING" || data.state === "NOT_RECORDED") return null;
  const groups = FILTERS.find((f) => f.value === filter)?.groups ?? null;
  const days = data.days
    .map((d) => ({ ...d, rows: d.rows.filter((r) => groups === null || groups.includes(r.group)) }))
    .filter((d) => d.rows.length > 0);
  const empty = data.days.length === 0;

  return (
    <Card id="admin-changes" variant="outlined" component="section" aria-labelledby="admin-log-heading" sx={{ p: { xs: 2, md: 2.5 }, mb: 3 }}>
      <Typography id="admin-log-heading" variant="h3" component="h2" sx={{ mb: 0.5 }}>
        Admin changes
      </Typography>
      <Typography component="p" variant="body2" sx={{ color: "text.secondary", mb: 1.5 }}>
        {data.full ? ADMIN_LOG_INTRO_FULL : ADMIN_LOG_INTRO}
      </Typography>
      {failed && (
        <Alert severity="warning" variant="outlined" sx={{ mb: 1.5 }}>
          {LOAD_FAILED}
        </Alert>
      )}
      {loading && (
        <Typography component="p" variant="caption" role="status" sx={{ color: "text.secondary", mb: 1 }}>
          {LOADING}
        </Typography>
      )}
      {data.state === "UNAVAILABLE" ? (
        <>
          <Alert severity="warning" variant="outlined" sx={{ mb: data.sinceScan ? 1.5 : 0 }}>
            {ADMIN_LOG_NOT_READ}
          </Alert>
          {data.sinceScan && Array.isArray(data.sinceScan.days) && <SinceScan since={data.sinceScan} />}
        </>
      ) : (
        <>
          {data.unreadGroups.length > 0 && (
            <Alert severity="info" variant="outlined" sx={{ mb: 1.5 }}>
              {adminLogPartlyUnread(data.unreadGroups)}
            </Alert>
          )}
          {data.sinceScan && Array.isArray(data.sinceScan.days) && <SinceScan since={data.sinceScan} />}
          {!empty && (
            <Stack direction="row" spacing={1} useFlexGap sx={{ flexWrap: "wrap", mb: 1.5 }}>
              {FILTERS.map((f) => (
                <Chip
                  key={f.value}
                  label={f.label}
                  clickable
                  color={filter === f.value ? "primary" : "default"}
                  variant={filter === f.value ? "filled" : "outlined"}
                  aria-pressed={filter === f.value}
                  onClick={() => setFilter(f.value)}
                />
              ))}
            </Stack>
          )}
          {empty && data.unreadGroups.length === 0 && (
            <Typography component="p" variant="body2">
              {data.full ? ADMIN_LOG_NOTHING_FULL : ADMIN_LOG_NOTHING}
            </Typography>
          )}
          {!empty && days.length === 0 && (
            <Typography component="p" variant="body2">
              {FILTER_EMPTY}
            </Typography>
          )}
          {days.map((d) => (
            <Box key={d.date} sx={{ mb: 1.5 }}>
              <Typography variant="h4" component="h3" sx={{ mb: 0.5 }}>
                {formatLongDate(d.date)}
              </Typography>
              <Box component="ul" sx={{ m: 0, pl: 2.5 }}>
                {d.rows.map((r, i) => (
                  <Row key={`${r.at}|${r.sentence}|${i}`} row={r} />
                ))}
              </Box>
            </Box>
          ))}
          {data.truncated && (
            <Typography component="p" variant="caption" sx={{ color: "text.secondary" }}>
              {TRUNCATED}
            </Typography>
          )}
          {data.full ? (
            <Typography component="p" variant="caption" sx={{ display: "block", color: "text.secondary", mt: 1 }}>
              {SETTINGS_KEPT}
            </Typography>
          ) : (
            <Button size="small" sx={{ mt: 0.5 }} aria-label={SHOW_FULL_LABEL} onClick={() => setRequest((q) => ({ full: true, n: q.n + 1 }))}>
              {SHOW_FULL}
            </Button>
          )}
        </>
      )}
      <Typography component="p" variant="caption" sx={{ display: "block", color: "text.secondary", mt: 1.5 }}>
        {ADMIN_LOG_FOOTER}
      </Typography>
    </Card>
  );
}

/** Spec 2026-11-21 §4.1: what the daily check found after this scan, above the scan's own list and set apart from it. */
function SinceScan({ since }: { since: AdminLogSinceDto }) {
  return (
    <Box component="section" aria-label={SINCE_SCAN_ADMIN_LABEL} sx={{ mb: 2, pl: 1.5, borderLeft: 3, borderColor: "info.main" }}>
      <Typography variant="h4" component="h3" sx={{ mb: 0.25 }}>
        {SINCE_SCAN_HEADING}
      </Typography>
      <Typography component="p" variant="caption" sx={{ display: "block", color: "text.secondary", mb: 1 }}>
        {sinceScanCaption(formatLongDate(since.checkedOn), since.checkedTime)}
      </Typography>
      {since.latestCheckFailed && (
        <Typography component="p" variant="body2" sx={{ mb: 1 }}>
          {SINCE_SCAN_LATEST_FAILED}
        </Typography>
      )}
      {since.unreadGroups.length > 0 && (
        <Typography component="p" variant="body2" sx={{ mb: 1 }}>
          {SINCE_SCAN_PARTLY}
        </Typography>
      )}
      {since.days.length === 0 && since.unreadGroups.length === 0 && (
        <Typography component="p" variant="body2">
          {SINCE_SCAN_NOTHING}
        </Typography>
      )}
      {since.days.map((d) => (
        <Box key={d.date} sx={{ mb: 1 }}>
          <Typography variant="subtitle2" component="h4" sx={{ mb: 0.5 }}>
            {formatLongDate(d.date)}
          </Typography>
          <Box component="ul" sx={{ m: 0, pl: 2.5 }}>
            {d.rows.map((r, i) => (
              <Row key={`${r.at}|${r.sentence}|${i}`} row={r} />
            ))}
          </Box>
        </Box>
      ))}
      {since.truncated && (
        <Typography component="p" variant="caption" sx={{ color: "text.secondary" }}>
          {TRUNCATED}
        </Typography>
      )}
    </Box>
  );
}

function Row({ row }: { row: AdminLogRowDto }) {
  const [open, setOpen] = useState(false);
  return (
    <Typography component="li" variant="body2" sx={{ mb: 0.75 }}>
      <Box component="span" sx={{ color: "text.secondary", mr: 1 }}>
        {row.time}
      </Box>
      {row.settings.length > 0 ? (
        <Link component="button" type="button" variant="body2" aria-expanded={open} onClick={() => setOpen((o) => !o)} sx={{ verticalAlign: "baseline" }}>
          {row.sentence}
        </Link>
      ) : (
        row.sentence
      )}
      {row.automatic && (
        <Box component="span" sx={{ ml: 1, color: "text.secondary", typography: "caption" }}>
          {AUTOMATIC}
        </Box>
      )}
      <Box component="span" sx={{ display: "block", color: "text.secondary", typography: "caption" }}>
        {row.eventNames.join(", ")}
        {row.evidenceUrl && (
          <>
            {" · "}
            <Link href={row.evidenceUrl} target="_blank" rel="noopener noreferrer">
              {EVIDENCE_LINK}
              <Box component="span" sx={visuallyHidden}>
                {" "}
                {NEW_TAB}
              </Box>
            </Link>
          </>
        )}
      </Box>
      {open && (
        <Box component="ul" sx={{ m: 0, mt: 0.5, pl: 2.5 }}>
          {row.settings.map((s) => (
            <Typography key={s} component="li" variant="caption" sx={{ display: "list-item" }}>
              {s}
            </Typography>
          ))}
        </Box>
      )}
    </Typography>
  );
}
