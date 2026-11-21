/**
 * Token log spec 2026-11-21 §5: "App requests and recent access changes", right after "Apps with access to your users' data".
 * From Google's token log, per app: who asked for it (counted, never named), and access given or removed, in the last 30 days.
 *
 * Shown only with `TOKEN_LOG_ENABLED` on: Security does not mount this with the flag off, so nothing is asked for, and an `OFF`
 * answer renders nothing. The one rule: what Radar could not read is never "none". Each part reads its own state (ruling 824), and
 * only a part read in full says "Nobody …". Rule 8: nothing to press; Radar changes no app access.
 */
import { Alert, Box, Paper, Table, TableBody, TableCell, TableContainer, TableHead, TableRow, Typography } from "@mui/material";
import { useEffect, useState } from "react";
import { fetchJson } from "../api/client";
import type { TokenChangeDto, TokenLogDto, TokenNameRead, TokenRequestDto } from "../api/types";
import { useHashScroll } from "../hooks/useHashScroll";
import {
  askedText,
  CHANGES_HEADING,
  CHANGES_NOTE,
  CHANGES_PARTIAL,
  changesNone,
  changesNoneSeen,
  changesUnattributed,
  clientIdText,
  COL_APP,
  COL_ASKED,
  COL_GIVEN,
  COL_LAST_ASKED,
  COL_REMOVED,
  GIVEN_UNREAD,
  givenText,
  isRead,
  lastAskedText,
  moreAppsText,
  REMOVED_UNREAD,
  removedText,
  REQUESTS_HEADING,
  REQUESTS_HOW_TO_ANSWER,
  REQUESTS_NONE_SEEN,
  REQUESTS_PARTIAL,
  REQUESTS_UNREAD,
  requestsNone,
  requestsUnattributed,
  TABLE_CHANGES,
  TABLE_REQUESTS,
  TOKEN_HEADING,
  TOKEN_INTRO,
  TOKEN_LOAD_FAILED,
  TOKEN_SECTION_ID,
  TOKEN_UNREAD,
  TOKEN_WAITING,
  tokenRefused,
  UNNAMED_APP,
  windowText,
} from "../lib/tokenLog";

const NAME_READS: readonly TokenNameRead[] = ["READ", "PARTIAL", "UNREAD", "NOT_READABLE"];
const nameRead = (v: unknown): TokenNameRead | null => (NAME_READS.includes(v as TokenNameRead) ? (v as TokenNameRead) : null);
const count = (v: unknown): number => (typeof v === "number" && Number.isFinite(v) && v > 0 ? Math.floor(v) : 0);

/** The documented answer, or null: anything else steps aside rather than breaking Security. */
function shaped(v: unknown): TokenLogDto | null {
  if (typeof v !== "object" || v === null) return null;
  const d = v as Partial<TokenLogDto>;
  if (typeof d.state !== "string") return null;
  return {
    state: d.state,
    windowStart: typeof d.windowStart === "string" ? d.windowStart : null,
    windowEnd: typeof d.windowEnd === "string" ? d.windowEnd : null,
    requestsRead: nameRead(d.requestsRead),
    grantsRead: nameRead(d.grantsRead),
    revokesRead: nameRead(d.revokesRead),
    requested: Array.isArray(d.requested) ? d.requested.filter((r) => typeof r?.lastOn === "string") : [],
    changed: Array.isArray(d.changed) ? d.changed : [],
    moreApps: count(d.moreApps),
    unattributed: count(d.unattributed),
    unattributedRequests: count(d.unattributedRequests),
    unattributedChanges: count(d.unattributedChanges),
    refusedReason: typeof d.refusedReason === "string" ? d.refusedReason : null,
  };
}

export default function TokenLogSection({ jobId, scanStatus = null }: { jobId: string; scanStatus?: string | null }) {
  const [data, setData] = useState<TokenLogDto | null>(null);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    let cancelled = false;
    fetchJson<TokenLogDto>(`/api/v1/scans/${encodeURIComponent(jobId)}/token-log`).then((result) => {
      if (cancelled) return;
      if (result.kind === "error") {
        // Never blank, never "none": what is already shown stays, with the note.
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

  const shown = failed || (data !== null && data.state !== "OFF");
  useHashScroll([TOKEN_SECTION_ID], shown);
  if (!shown) return null;

  return (
    <Box component="section" id={TOKEN_SECTION_ID} aria-labelledby="app-requests-heading" sx={{ mb: 3 }}>
      <Typography id="app-requests-heading" variant="h3" component="h2" sx={{ mb: 0.5 }}>
        {TOKEN_HEADING}
      </Typography>
      <Typography component="p" variant="body2" sx={{ color: "text.secondary", mb: 1.5 }}>
        {TOKEN_INTRO}
      </Typography>
      {failed && (
        <Alert severity="warning" variant="outlined" sx={{ mb: 1.5 }}>
          {TOKEN_LOAD_FAILED}
        </Alert>
      )}
      {data !== null && <Body data={data} />}
    </Box>
  );
}

function Body({ data }: { data: TokenLogDto }) {
  switch (data.state) {
    case "WAITING":
      return (
        <Typography component="p" variant="body2">
          {TOKEN_WAITING}
        </Typography>
      );
    case "REFUSED":
      return (
        <Alert severity="warning" variant="outlined">
          {tokenRefused(data.refusedReason)}
        </Alert>
      );
    case "READ":
    case "PARTIAL":
      return (
        <>
          {windowText(data.windowStart, data.windowEnd) && (
            <Typography component="p" variant="body2" sx={{ mb: 1.5 }}>
              {windowText(data.windowStart, data.windowEnd)}
            </Typography>
          )}
          <Requests data={data} />
          <Changes data={data} />
          {data.moreApps > 0 && (
            <Typography component="p" variant="caption" sx={{ display: "block", color: "text.secondary", mt: 1 }}>
              {moreAppsText(data.moreApps)}
            </Typography>
          )}
        </>
      );
    default:
      // UNREAD, and any state this screen does not know: nothing is claimed.
      return (
        <Alert severity="warning" variant="outlined">
          {TOKEN_UNREAD}
        </Alert>
      );
  }
}

const WRAP = { overflowWrap: "anywhere" } as const;
const ONLY_SM_UP = { display: { xs: "none", sm: "table-cell" } } as const;

function AppName({ name, clientId }: { name: string | null; clientId: string | null }) {
  const id = clientIdText(clientId);
  return (
    <>
      <Box component="span" sx={{ fontWeight: 500, color: name === null ? "text.secondary" : undefined }}>
        {name ?? UNNAMED_APP}
      </Box>
      {id && (
        <Box component="span" sx={{ display: "block", color: "text.secondary", typography: "caption", mt: 0.25 }}>
          {id}
        </Box>
      )}
    </>
  );
}

function Requests({ data }: { data: TokenLogDto }) {
  const state = data.requestsRead;
  const atLeast = state === "PARTIAL";
  return (
    <Box sx={{ mb: 2.5 }}>
      <Typography variant="h4" component="h3" sx={{ mb: 1 }}>
        {REQUESTS_HEADING}
      </Typography>
      {!isRead(state) ? (
        <Alert severity="warning" variant="outlined">
          {REQUESTS_UNREAD}
        </Alert>
      ) : (
        <>
          {/* Re-review N3: cut short says so whenever something was read, rows or events that named no app. */}
          {atLeast && (data.requested.length > 0 || data.unattributedRequests > 0) && (
            <Alert severity="info" variant="outlined" sx={{ mb: 1.5 }}>
              {REQUESTS_PARTIAL}
            </Alert>
          )}
          {data.requested.length === 0 && data.unattributedRequests > 0 ? (
            // Ruling 830 (review I1): requests Google logged without an app are never "Nobody asked".
            <Alert severity="info" variant="outlined">
              {requestsUnattributed(data.unattributedRequests, false)}
            </Alert>
          ) : data.requested.length === 0 ? (
            <Typography component="p" variant="body2">
              {atLeast ? REQUESTS_NONE_SEEN : requestsNone(data.windowStart, data.windowEnd)}
            </Typography>
          ) : (
            <TableContainer component={Paper} variant="outlined">
              <Table size="small" aria-label={TABLE_REQUESTS}>
                <TableHead>
                  <TableRow>
                    <TableCell component="th" scope="col">{COL_APP}</TableCell>
                    <TableCell component="th" scope="col" sx={ONLY_SM_UP}>{COL_ASKED}</TableCell>
                    <TableCell component="th" scope="col" sx={ONLY_SM_UP}>{COL_LAST_ASKED}</TableCell>
                  </TableRow>
                </TableHead>
                <TableBody>
                  {data.requested.map((r, i) => (
                    <RequestRow key={`${r.clientId ?? ""}|${r.name ?? ""}|${i}`} row={r} atLeast={atLeast} />
                  ))}
                </TableBody>
              </Table>
            </TableContainer>
          )}
          {data.requested.length > 0 && data.unattributedRequests > 0 && (
            <Typography component="p" variant="caption" sx={{ display: "block", color: "text.secondary", mt: 1 }}>
              {requestsUnattributed(data.unattributedRequests, true)}
            </Typography>
          )}
          <Typography component="p" variant="caption" sx={{ display: "block", color: "text.secondary", mt: 1 }}>
            {REQUESTS_HOW_TO_ANSWER}
          </Typography>
        </>
      )}
    </Box>
  );
}

function RequestRow({ row, atLeast }: { row: TokenRequestDto; atLeast: boolean }) {
  const asked = askedText(row, atLeast);
  const last = lastAskedText(row.lastOn);
  return (
    <TableRow sx={{ verticalAlign: "top" }}>
      <TableCell component="th" scope="row" sx={WRAP}>
        <AppName name={row.name} clientId={row.clientId} />
        {/* At a phone's width the columns go: their figures follow the app, labelled (as ActionsTab). */}
        <Box component="span" sx={{ display: { xs: "block", sm: "none" }, color: "text.secondary", typography: "caption", mt: 0.25 }}>
          {`${COL_ASKED}: ${asked} · ${COL_LAST_ASKED}: ${last}`}
        </Box>
      </TableCell>
      <TableCell sx={ONLY_SM_UP}>{asked}</TableCell>
      <TableCell sx={{ ...ONLY_SM_UP, whiteSpace: "nowrap" }}>{last}</TableCell>
    </TableRow>
  );
}

function Changes({ data }: { data: TokenLogDto }) {
  const given = isRead(data.grantsRead);
  const removed = isRead(data.revokesRead);
  const givenAtLeast = data.grantsRead === "PARTIAL";
  const removedAtLeast = data.revokesRead === "PARTIAL";
  const complete = data.grantsRead === "READ" && data.revokesRead === "READ";
  return (
    <Box>
      <Typography variant="h4" component="h3" sx={{ mb: 1 }}>
        {CHANGES_HEADING}
      </Typography>
      {!given && (
        <Alert severity="warning" variant="outlined" sx={{ mb: 1.5 }}>
          {GIVEN_UNREAD}
        </Alert>
      )}
      {!removed && (
        <Alert severity="warning" variant="outlined" sx={{ mb: 1.5 }}>
          {REMOVED_UNREAD}
        </Alert>
      )}
      {(given || removed) && (
        <>
          {(givenAtLeast || removedAtLeast) && (data.changed.length > 0 || data.unattributedChanges > 0) && (
            <Alert severity="info" variant="outlined" sx={{ mb: 1.5 }}>
              {CHANGES_PARTIAL}
            </Alert>
          )}
          {data.changed.length === 0 && data.unattributedChanges > 0 ? (
            <Alert severity="info" variant="outlined">
              {changesUnattributed(data.unattributedChanges, false)}
            </Alert>
          ) : data.changed.length === 0 ? (
            <Typography component="p" variant="body2">
              {complete ? changesNone(data.windowStart, data.windowEnd) : changesNoneSeen(data.windowStart, data.windowEnd)}
            </Typography>
          ) : (
            <TableContainer component={Paper} variant="outlined">
              <Table size="small" aria-label={TABLE_CHANGES}>
                <TableHead>
                  <TableRow>
                    <TableCell component="th" scope="col">{COL_APP}</TableCell>
                    <TableCell component="th" scope="col" sx={ONLY_SM_UP}>{COL_GIVEN}</TableCell>
                    <TableCell component="th" scope="col" sx={ONLY_SM_UP}>{COL_REMOVED}</TableCell>
                  </TableRow>
                </TableHead>
                <TableBody>
                  {data.changed.map((r, i) => (
                    <ChangeRow key={`${r.clientId ?? ""}|${r.name ?? ""}|${i}`} row={r} givenAtLeast={givenAtLeast} removedAtLeast={removedAtLeast} />
                  ))}
                </TableBody>
              </Table>
            </TableContainer>
          )}
          {data.changed.length > 0 && data.unattributedChanges > 0 && (
            <Typography component="p" variant="caption" sx={{ display: "block", color: "text.secondary", mt: 1 }}>
              {changesUnattributed(data.unattributedChanges, true)}
            </Typography>
          )}
        </>
      )}
      <Typography component="p" variant="caption" sx={{ display: "block", color: "text.secondary", mt: 1 }}>
        {CHANGES_NOTE}
      </Typography>
    </Box>
  );
}

function ChangeRow({ row, givenAtLeast, removedAtLeast }: { row: TokenChangeDto; givenAtLeast: boolean; removedAtLeast: boolean }) {
  const given = givenText(row, givenAtLeast);
  const removed = removedText(row, removedAtLeast);
  const small = [given ? `${COL_GIVEN}: ${given}` : null, removed ? `${COL_REMOVED}: ${removed}` : null].filter(Boolean).join(" · ");
  return (
    <TableRow sx={{ verticalAlign: "top" }}>
      <TableCell component="th" scope="row" sx={WRAP}>
        <AppName name={row.name} clientId={row.clientId} />
        <Box component="span" sx={{ display: { xs: "block", sm: "none" }, color: "text.secondary", typography: "caption", mt: 0.25 }}>
          {small}
        </Box>
      </TableCell>
      <TableCell sx={ONLY_SM_UP}>{given}</TableCell>
      <TableCell sx={ONLY_SM_UP}>{removed}</TableCell>
    </TableRow>
  );
}
