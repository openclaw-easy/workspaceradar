/**
 * Settings audit spec 2026-11-20 §1.7 and §4.1: which of six Admin console settings leave the domain exposed, per
 * organisational unit, from the Cloud Identity Policy API. Rendered only when the security reads are on for the tenant
 * (`SessionDto.securityReadsEnabled`); off, Security is exactly what it was.
 *
 * Unknown is its own answer: "Could not tell" is never shown as fine, a check Radar could not read says so, and a state
 * Radar could not load says that does not mean the settings are fine. Rule 8: Radar reads the settings; it changes none,
 * and the only button here is Google's permission screen, at the app's own `/oauth2/grant` (never an address an answer
 * carried).
 */
import { Alert, Box, Button, Card, Chip, LinearProgress, Link, Stack, Typography } from "@mui/material";
import { useEffect, useRef, useState } from "react";
import { fetchJson } from "../api/client";
import type { SettingCheckDto, SettingRowDto, SettingsAuditDto, SettingVerdict } from "../api/types";
import { formatLongDate } from "../format/date";
import { useGrantNotice } from "../hooks/useGrantNotice";
import { useHashScroll } from "../hooks/useHashScroll";
import { SECURITY_READ_GRANT_URL } from "../lib/actions";
import {
  activeUsers,
  ALLOW_AGAIN,
  CONSOLE_HOME,
  emptyUnits,
  exceptionsNote,
  factsText,
  FAILED_FALLBACK,
  fromScan,
  GRANT_AGAIN,
  LOAD_FAILED,
  LOADING,
  missingScopeFallback,
  NEW_TAB,
  NO_OU_FALLBACK,
  OFFER_BUTTON,
  OFFER_HEADING,
  OFFER_TEXT,
  OPEN_CONSOLE,
  REFUSED_FALLBACK,
  ROWS_SHOWN,
  SCAN_STOPPED,
  SEE_REVIEW,
  SETTINGS_HEADING,
  SHOW_FEWER,
  showAll,
  sourceLabel,
  UNREAD_CHECK,
  unitLabel,
  unknownReason,
  VERDICT_LABEL,
  VIA_EXCEPTION,
  WAITING_FALLBACK,
} from "../lib/securityCopy";
import { visuallyHidden } from "../styles/visuallyHidden";

type Answer =
  | { kind: "ok"; value: SettingsAuditDto }
  | { kind: "hidden" }
  | { kind: "scanFailed" }
  | { kind: "error" };

const SECTION_ID = "settings-audit";
const HEADING_ID = "settings-audit-heading";
const TERMINAL = new Set(["COMPLETE", "PARTIAL", "FAILED"]);

/** Shape-checked: anything but the documented answer reads as "could not load", never as an empty, fine audit. */
function wellFormed(v: SettingsAuditDto | null | undefined): v is SettingsAuditDto {
  return !!v && typeof v.state === "string" && Array.isArray(v.checks) && Array.isArray(v.missingScopes);
}

export default function SettingsAuditSection({ jobId, scanStatus = null }: { jobId: string; scanStatus?: string | null }) {
  const notice = useGrantNotice("SECURITY_READ");
  const [answer, setAnswer] = useState<{ key: string; value: Answer } | null>(null);
  const [last, setLast] = useState<SettingsAuditDto | null>(null);
  const key = `${jobId}|${scanStatus}`;

  useEffect(() => {
    let cancelled = false;
    fetchJson<SettingsAuditDto>(`/api/v1/security/settings?jobId=${encodeURIComponent(jobId)}`).then((result) => {
      if (cancelled) return;
      let value: Answer;
      if (result.kind === "ok" && wellFormed(result.value)) value = { kind: "ok", value: result.value };
      else if (result.kind === "notFound" || result.kind === "unauthenticated") value = { kind: "hidden" };
      else if (result.kind === "scanFailed") value = { kind: "scanFailed" };
      else value = { kind: "error" };
      if (value.kind === "ok") setLast(value.value);
      setAnswer({ key, value });
    });
    return () => {
      cancelled = true;
    };
  }, [jobId, key]);

  const loading = answer?.key !== key;
  const current = answer?.value ?? null;
  // On a failed reload, what was already shown stays, with the note (never blank, never "fine").
  const data = current?.kind === "ok" ? current.value : current?.kind === "error" ? last : null;
  useHashScroll([SECTION_ID], current !== null && current.kind !== "hidden");

  // The grant's return trip: the notice takes the focus, so a screen reader hears it and the keyboard starts there.
  const noticeRef = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (notice !== null) noticeRef.current?.focus();
  }, [notice]);

  if (current?.kind === "hidden") return null;
  const offer = data?.state === "OFFER";

  return (
    <Card id={SECTION_ID} variant="outlined" component="section" aria-labelledby={HEADING_ID} sx={{ p: { xs: 2, md: 2.5 }, mb: 3 }}>
      <Typography id={HEADING_ID} variant="h3" component="h2" sx={{ mb: 1 }}>
        {offer ? OFFER_HEADING : SETTINGS_HEADING}
      </Typography>
      {notice && (
        <Alert ref={noticeRef} tabIndex={-1} severity={notice.severity} variant="outlined" role="status" sx={{ mb: 1.5 }}>
          {notice.text}
        </Alert>
      )}
      {loading && (
        <Typography component="p" variant="caption" role="status" sx={{ display: "block", color: "text.secondary", mb: 1 }}>
          {LOADING}
        </Typography>
      )}
      {current?.kind === "error" && (
        <Alert severity="warning" variant="outlined" sx={{ mb: 1.5 }}>
          {LOAD_FAILED}
        </Alert>
      )}
      {current?.kind === "scanFailed" && (
        <Alert severity="warning" variant="outlined">
          {SCAN_STOPPED}
        </Alert>
      )}
      {data && current?.kind !== "scanFailed" && <Body data={data} scanRunning={scanStatus !== null && !TERMINAL.has(scanStatus)} />}
    </Card>
  );
}

function Body({ data, scanRunning }: { data: SettingsAuditDto; scanRunning: boolean }) {
  const missing = data.state === "OFFER" || data.state === "NO_OU_ACCESS" ? null : <Missing data={data} />;
  switch (data.state) {
    case "OFFER":
      return (
        <>
          <Typography component="p" variant="body2" sx={{ mb: 1.5 }}>
            {data.message || OFFER_TEXT}
          </Typography>
          <Button variant="contained" href={SECURITY_READ_GRANT_URL}>
            {OFFER_BUTTON}
          </Button>
        </>
      );
    case "WAITING":
      return (
        <>
          <Typography component="p" variant="body2" role="status">
            {data.message || WAITING_FALLBACK}
          </Typography>
          {scanRunning && <LinearProgress aria-hidden sx={{ mt: 1, maxWidth: 420 }} />}
          {missing}
        </>
      );
    case "REFUSED":
      return (
        <>
          <Alert severity="warning" variant="outlined">
            {data.message || REFUSED_FALLBACK}
          </Alert>
          {missing}
        </>
      );
    case "FAILED":
      return (
        <>
          <Alert severity="warning" variant="outlined">
            {data.message || FAILED_FALLBACK}
          </Alert>
          {missing}
        </>
      );
    case "NO_OU_ACCESS":
      return (
        <Alert
          severity="warning"
          variant="outlined"
          action={
            // Only when the server says a grant would help (org units not granted); the address is always the app's own.
            data.grantUrl ? (
              <Button color="inherit" size="small" href={SECURITY_READ_GRANT_URL}>
                {GRANT_AGAIN}
              </Button>
            ) : undefined
          }
        >
          {data.message || NO_OU_FALLBACK}
          {data.missingScopes.map((m) => (
            <Box key={m.scope} component="span" sx={{ display: "block", mt: 0.5 }}>
              {m.sentence || missingScopeFallback(m.scope)}
            </Box>
          ))}
        </Alert>
      );
    case "READ":
    case "PARTIAL":
      return (
        <>
          {data.scanStartedAt && (
            <Typography component="p" variant="caption" sx={{ display: "block", color: "text.secondary", mb: 1.5 }}>
              {fromScan(formatLongDate(data.scanStartedAt.slice(0, 10)))}
            </Typography>
          )}
          {missing}
          <Stack spacing={2.5} sx={{ mt: 1.5 }}>
            {data.checks.map((c) => (
              <Check key={c.id} check={c} />
            ))}
          </Stack>
        </>
      );
    default:
      // A state this screen does not know is no answer: said as one, never as fine.
      return (
        <Alert severity="warning" variant="outlined">
          {LOAD_FAILED}
        </Alert>
      );
  }
}

/** Spec §4.1: a partial grant names each read Radar was not allowed, with one way to allow them again. */
function Missing({ data }: { data: SettingsAuditDto }) {
  if (data.missingScopes.length === 0) return null;
  return (
    <Alert
      severity="info"
      variant="outlined"
      sx={{ mt: 1.5 }}
      action={
        <Button color="inherit" size="small" href={SECURITY_READ_GRANT_URL}>
          {ALLOW_AGAIN}
        </Button>
      }
    >
      {data.missingScopes.map((m) => (
        <Box key={m.scope} component="span" sx={{ display: "block" }}>
          {m.sentence || missingScopeFallback(m.scope)}
        </Box>
      ))}
    </Alert>
  );
}

const ORDER: Record<SettingVerdict, number> = { RISKY: 0, UNKNOWN: 1, OK: 2 };
const TONE: Record<SettingVerdict, "error" | "success" | "default"> = { RISKY: "error", OK: "success", UNKNOWN: "default" };

/** A verdict this screen does not know (a newer server) is no answer: it reads "Could not tell", never fine (ruling 556). */
const verdictOf = (v: unknown): SettingVerdict => (v === "RISKY" || v === "OK" ? v : "UNKNOWN");

/** Ruling 387: only a link into the Admin console is followed; anything else, or no link at all, is the console's home. */
const consoleHref = (url: unknown) => (typeof url === "string" && url.startsWith(CONSOLE_HOME) ? url : CONSOLE_HOME);

function Check({ check }: { check: SettingCheckDto }) {
  const [all, setAll] = useState(false);
  const headingId = `settings-check-${check.id}`;
  // Risky first, then the unknowns, then the fine ones; by path within each.
  const rows = check.rows
    .map((r) => ({ ...r, verdict: verdictOf(r.verdict) }))
    .sort((a, b) => ORDER[a.verdict] - ORDER[b.verdict] || a.path.localeCompare(b.path));
  const shown = all ? rows : rows.slice(0, ROWS_SHOWN);
  return (
    <Box component="section" aria-labelledby={headingId} data-check={check.id}>
      <Typography id={headingId} variant="h4" component="h3" sx={{ mb: 0.5 }}>
        {check.name}
      </Typography>
      {!check.read ? (
        <Typography component="p" variant="body2">
          {check.unreadMessage || UNREAD_CHECK}
        </Typography>
      ) : (
        <>
          {rows.length > 0 && (
            <Box component="ul" sx={{ m: 0, pl: 0, listStyle: "none" }}>
              {shown.map((r) => (
                <Row key={r.path} check={check} row={r} />
              ))}
            </Box>
          )}
          {rows.length > ROWS_SHOWN && (
            <Button size="small" aria-expanded={all} onClick={() => setAll((v) => !v)}>
              {all ? SHOW_FEWER : showAll(rows.length)}
            </Button>
          )}
          {check.emptyUnits > 0 && (
            <Typography component="p" variant="caption" sx={{ display: "block", color: "text.secondary" }}>
              {emptyUnits(check.emptyUnits, rows.length === 0)}
            </Typography>
          )}
        </>
      )}
      <Stack direction="row" spacing={2} useFlexGap sx={{ flexWrap: "wrap", mt: 0.75 }}>
        {check.proposalId && (
          <Link href={`/home?proposal=${encodeURIComponent(check.proposalId)}`} variant="body2">
            {SEE_REVIEW}
            <Box component="span" sx={visuallyHidden}>
              {`: ${check.name}`}
            </Box>
          </Link>
        )}
        <Link href={consoleHref(check.consoleUrl)} target="_blank" rel="noopener noreferrer" variant="body2">
          {OPEN_CONSOLE}
          <Box component="span" sx={visuallyHidden}>
            {`: ${check.name} ${NEW_TAB}`}
          </Box>
        </Link>
      </Stack>
    </Box>
  );
}

function Row({ check, row }: { check: SettingCheckDto; row: SettingRowDto }) {
  const source = row.verdict === "UNKNOWN" ? null : sourceLabel(check.id, row.source);
  const facts = factsText(check.id, row.facts ?? {}, formatLongDate);
  const notes = [
    source,
    ...facts,
    row.verdict === "UNKNOWN" ? unknownReason(row.unknownReason) : null,
    row.exceptions > 0 && !row.viaException ? exceptionsNote(row.exceptions) : null,
  ].filter((n): n is string => !!n);
  return (
    <Box component="li" data-verdict={row.verdict} sx={{ py: 0.75, borderTop: 1, borderColor: "divider" }}>
      <Stack direction="row" spacing={1} useFlexGap sx={{ alignItems: "baseline", flexWrap: "wrap" }}>
        <Chip size="small" variant="outlined" color={TONE[row.verdict]} label={VERDICT_LABEL[row.verdict]} />
        <Typography component="span" variant="body2" sx={{ fontWeight: 500, overflowWrap: "anywhere" }}>
          {unitLabel(row.path)}
          {row.verdict === "RISKY" && row.viaException ? VIA_EXCEPTION : ""}
        </Typography>
        <Typography component="span" variant="body2" sx={{ color: "text.secondary" }}>
          {activeUsers(row.activeUsers)}
        </Typography>
      </Stack>
      {notes.length > 0 && (
        <Typography component="p" variant="caption" sx={{ display: "block", color: "text.secondary", mt: 0.25 }}>
          {notes.join(" · ")}
        </Typography>
      )}
    </Box>
  );
}
