/**
 * Spec 2026-11-19 (admin log) §2.3: what was changed in the Admin console, from Google's admin log. A record, not a finding:
 * nothing here asks for a decision. Unknown is its own answer: a part of the log that could not be read is named, and never
 * reads as "no changes". Rule 8: Radar reads the log; it changes nothing.
 */
import { Alert, Box, Button, Card, Chip, Link, Stack, Typography } from "@mui/material";
import { useEffect, useState } from "react";
import { fetchJson } from "../api/client";
import type { AdminLogDto, AdminLogGroup, AdminLogRowDto } from "../api/types";
import { formatLongDate } from "../format/date";

export const ADMIN_LOG_INTRO =
  "From Google's admin log: what was changed in the Admin console in the last 30 days. Radar reads the log; it changes nothing.";
export const ADMIN_LOG_FOOTER =
  "Radar reads admin access, sign-in protection, apps given access to your domain, access to someone's mail, account changes, offboarding steps, automatic licensing and app settings. Google keeps this log for 6 months.";
export const ADMIN_LOG_NOTHING = "No changes of the kinds Radar reads in the last 30 days.";
export const ADMIN_LOG_NOTHING_FULL = "No changes of the kinds Radar reads in the last 6 months.";
export const ADMIN_LOG_NOT_READ =
  "Google's admin log could not be read on this scan, so no admin changes are shown. That does not mean there were none.";
export const SETTINGS_KEPT = "Setting changes are kept for 35 days.";
export const TRUNCATED = "Showing the newest 1000 changes.";

const GROUP_NAMES: Record<AdminLogGroup, string> = {
  ACCOUNTS: "account changes",
  OFFBOARDING: "offboarding steps",
  ADMIN_ACCESS: "admin access",
  MAIL_ACCESS: "access to someone's mail",
  SIGN_IN: "sign-in protection",
  APP_ACCESS: "apps given access",
  LICENSING: "automatic licensing",
  SETTINGS: "app settings",
};

export function adminLogPartlyUnread(groups: AdminLogGroup[]): string {
  return `Part of Google's admin log could not be read on this scan (${groups.map((g) => GROUP_NAMES[g]).join(", ")}). Changes of those kinds are not listed, which does not mean there were none.`;
}

type Filter = "all" | "access" | "accounts" | "settings";
const FILTERS: Array<{ value: Filter; label: string; groups: AdminLogGroup[] | null }> = [
  { value: "all", label: "Everything", groups: null },
  { value: "access", label: "Access and sign-in", groups: ["ADMIN_ACCESS", "MAIL_ACCESS", "SIGN_IN", "APP_ACCESS"] },
  { value: "accounts", label: "Accounts and leavers", groups: ["ACCOUNTS", "OFFBOARDING"] },
  { value: "settings", label: "Settings", groups: ["SETTINGS", "LICENSING"] },
];

export default function AdminLogSection({ jobId, scanStatus = null }: { jobId: string; scanStatus?: string | null }) {
  const [full, setFull] = useState(false);
  const [data, setData] = useState<AdminLogDto | null>(null);
  const [filter, setFilter] = useState<Filter>("all");

  useEffect(() => {
    let cancelled = false;
    fetchJson<AdminLogDto>(`/api/v1/scans/${jobId}/admin-log${full ? "?full=true" : ""}`).then((result) => {
      if (cancelled) return;
      // Shape-checked: anything but the documented answer steps aside rather than breaking Security.
      setData(result.kind === "ok" && result.value && Array.isArray(result.value.days) ? result.value : null);
    });
    return () => {
      cancelled = true;
    };
  }, [jobId, scanStatus, full]);

  if (data === null || data.state === "PENDING" || data.state === "NOT_RECORDED") return null;
  const groups = FILTERS.find((f) => f.value === filter)?.groups ?? null;
  const days = data.days
    .map((d) => ({ ...d, rows: d.rows.filter((r) => groups === null || groups.includes(r.group)) }))
    .filter((d) => d.rows.length > 0);
  const empty = data.days.length === 0;

  return (
    <Card variant="outlined" component="section" aria-labelledby="admin-log-heading" sx={{ p: { xs: 2, md: 2.5 }, mb: 3 }}>
      <Typography id="admin-log-heading" variant="h3" component="h2" sx={{ mb: 0.5 }}>
        Admin changes
      </Typography>
      <Typography component="p" variant="body2" sx={{ color: "text.secondary", mb: 1.5 }}>
        {ADMIN_LOG_INTRO}
      </Typography>
      {data.state === "UNAVAILABLE" ? (
        <Alert severity="warning" variant="outlined">
          {ADMIN_LOG_NOT_READ}
        </Alert>
      ) : (
        <>
          {data.unreadGroups.length > 0 && (
            <Alert severity="info" variant="outlined" sx={{ mb: 1.5 }}>
              {adminLogPartlyUnread(data.unreadGroups)}
            </Alert>
          )}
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
          {days.map((d) => (
            <Box key={d.date} sx={{ mb: 1.5 }}>
              <Typography variant="h4" component="h3" sx={{ mb: 0.5 }}>
                {formatLongDate(d.date)}
              </Typography>
              <Box component="ul" sx={{ m: 0, pl: 2.5 }}>
                {d.rows.map((r) => (
                  <Row key={`${r.at}|${r.sentence}`} row={r} />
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
            <Button size="small" sx={{ mt: 0.5 }} onClick={() => setFull(true)}>
              Show 6 months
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
          automatic
        </Box>
      )}
      <Box component="span" sx={{ display: "block", color: "text.secondary", typography: "caption" }}>
        {row.eventNames.join(", ")}
        {row.evidenceUrl && (
          <>
            {" · "}
            <Link href={row.evidenceUrl} target="_blank" rel="noopener">
              Google's response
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
