/**
 * The Actions tab of Activity (agent spec §5.3): every change the agent made in the domain, newest
 * first, with what it did, to whom, who approved it, how Google answered, and, behind "Details",
 * the two Google calls exactly as they were sent and answered (Rule 9). "Undo" appears only where
 * the server says the action is `undoable`.
 *
 * Spec 2026-11-20 §5: "Download CSV" is a plain link to the whole log (the domain's own record, not paid), shown once the
 * list has rows. This tab is shown only while actions are on, which is also when the server answers the file.
 */
import {
  Alert,
  Box,
  Button,
  Chip,
  CircularProgress,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  LinearProgress,
  Link,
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
import { useEffect, useRef, useState } from "react";
import { Link as RouterLink } from "react-router";
import { fetchJson } from "../api/client";
import type { ActionCallDto, ActionDto } from "../api/types";
import { formatShortDateTime } from "../format/date";
import { actionOutcomeText, actionTitle } from "../lib/actions";
import { actionScheduleLine } from "../lib/scheduleCopy";
import { ACTIONS_CSV_URL, DOWNLOAD_CSV, DOWNLOAD_CSV_LABEL } from "../lib/hygieneCopy";
import { visuallyHidden } from "../styles/visuallyHidden";
import { useUndoing } from "../hooks/useUndoing";
import SaidList from "./SaidList";
import UndoButton from "./UndoButton";

const API = "/api/v1/agent";
const PAGE_SIZE = 50;

/** `pages`: how many pages `items` holds, so "Show older" asks for the next one and only that. */
type Load = { kind: "loading" } | { kind: "error" } | { kind: "ok"; items: ActionDto[]; more: boolean; pages: number };

export interface ActionsTabProps {
  pollMs?: number;
}

export default function ActionsTab({ pollMs }: ActionsTabProps) {
  const [load, setLoad] = useState<Load>({ kind: "loading" });
  const [attempt, setAttempt] = useState(0);
  const [loadingMore, setLoadingMore] = useState(false);
  const [moreFailed, setMoreFailed] = useState(false);
  const [detail, setDetail] = useState<ActionDto | null>(null);
  const undo = useUndoing();
  // Which reading of the first page an older page belongs to: one that lands after a reload is dropped.
  const generation = useRef(0);

  // The first page, again on a retry or after an undo; older pages are added by `loadOlder`.
  useEffect(() => {
    let cancelled = false;
    generation.current++;
    fetchJson<ActionDto[]>(`${API}/actions?page=0&size=${PAGE_SIZE}`).then((result) => {
      if (cancelled) return;
      setLoadingMore(false);
      setMoreFailed(false);
      setLoad((previous) => {
        if (result.kind !== "ok" || !result.value) return previous.kind === "ok" ? previous : { kind: "error" };
        return { kind: "ok", items: result.value, more: result.value.length === PAGE_SIZE, pages: 1 };
      });
    });
    return () => {
      cancelled = true;
    };
  }, [attempt]);

  async function loadOlder(pages: number) {
    const reading = generation.current;
    setLoadingMore(true);
    setMoreFailed(false);
    const result = await fetchJson<ActionDto[]>(`${API}/actions?page=${pages}&size=${PAGE_SIZE}`);
    if (generation.current !== reading) return;
    setLoadingMore(false);
    if (result.kind !== "ok" || !result.value) {
      // Nothing is added and the next try asks for the same page, so no page is skipped.
      setMoreFailed(true);
      return;
    }
    const older = result.value;
    setLoad((previous) =>
      previous.kind === "ok" ? { kind: "ok", items: [...previous.items, ...older], more: older.length === PAGE_SIZE, pages: previous.pages + 1 } : previous,
    );
  }

  if (load.kind === "loading") return <LinearProgress aria-label="Loading actions" />;
  if (load.kind === "error") {
    return (
      <Alert
        severity="error"
        variant="outlined"
        action={
          <Button
            color="inherit"
            size="small"
            onClick={() => {
              setLoad({ kind: "loading" });
              setAttempt((n) => n + 1);
            }}
          >
            Retry
          </Button>
        }
      >
        Actions didn't load.
      </Alert>
    );
  }
  if (load.items.length === 0) {
    return (
      <Typography component="p" sx={{ color: "text.secondary" }}>
        Nothing done yet. When you approve a proposal, what I did and what Google answered show up here.
      </Typography>
    );
  }

  return (
    <>
      <SaidList said={undo.said} sx={{ mb: 1.5 }} />
      <Box sx={{ display: "flex", justifyContent: "flex-end", mb: 1 }}>
        <Link href={ACTIONS_CSV_URL} download aria-label={DOWNLOAD_CSV_LABEL} variant="body2">
          {DOWNLOAD_CSV}
        </Link>
      </Box>
      <TableContainer component={Paper} variant="outlined">
        <Table size="small" aria-label="Changes your agent made">
          <TableHead>
            <TableRow>
              <TableCell component="th" scope="col">What</TableCell>
              <TableCell component="th" scope="col" sx={{ display: { xs: "none", md: "table-cell" } }}>Account</TableCell>
              <TableCell component="th" scope="col">Outcome</TableCell>
              <TableCell component="th" scope="col" sx={{ display: { xs: "none", md: "table-cell" } }}>Approved by</TableCell>
              <TableCell component="th" scope="col" sx={{ display: { xs: "none", sm: "table-cell" } }}>When</TableCell>
              <TableCell component="th" scope="col" align="right">
                <Box component="span" sx={visuallyHidden}>
                  Open
                </Box>
              </TableCell>
            </TableRow>
          </TableHead>
          <TableBody>
            {undo.withKept(load.items).map((a) => {
              const outcome = actionOutcomeText(a);
              const scheduled = actionScheduleLine(a);
              return (
                <TableRow key={a.id}>
                  <TableCell>
                    {actionTitle(a)}
                    {/* The Account column goes on a phone: whose account it is must not go with it. */}
                    <Typography component="span" variant="caption" sx={{ display: { xs: "block", md: "none" }, color: "text.secondary", overflowWrap: "anywhere" }}>
                      {a.primaryEmail ?? "Not recorded"}
                    </Typography>
                    {/* Beside "Approved by", which a phone does not show: here instead (spec §5.4). */}
                    {scheduled && (
                      <Typography component="span" variant="caption" sx={{ display: { xs: "block", md: "none" }, color: "text.secondary" }}>
                        {scheduled}
                      </Typography>
                    )}
                  </TableCell>
                  <TableCell sx={{ color: "text.secondary", overflowWrap: "anywhere", display: { xs: "none", md: "table-cell" } }}>
                    {a.primaryEmail ?? "Not recorded"}
                  </TableCell>
                  <TableCell>
                    <Chip size="small" variant="outlined" color={outcome.tone} label={outcome.label} />
                    {outcome.detail && (
                      <Typography component="span" variant="caption" sx={{ display: "block", color: "text.secondary", mt: 0.25, maxWidth: 280 }}>
                        {outcome.detail}
                      </Typography>
                    )}
                  </TableCell>
                  <TableCell sx={{ overflowWrap: "anywhere", display: { xs: "none", md: "table-cell" } }}>
                    {a.approvedBy ?? "Not recorded"}
                    {scheduled && (
                      <Typography component="span" variant="caption" sx={{ display: "block", color: "text.secondary", mt: 0.25 }}>
                        {scheduled}
                      </Typography>
                    )}
                  </TableCell>
                  <TableCell sx={{ color: "text.secondary", whiteSpace: "nowrap", display: { xs: "none", sm: "table-cell" } }}>
                    {formatShortDateTime(a.finishedAt ?? a.startedAt)}
                  </TableCell>
                  <TableCell align="right">
                    {/* Side by side they run off a phone's edge, Undo first, the one that matters most. */}
                    <Box sx={{ display: "flex", flexDirection: { xs: "column", sm: "row" }, alignItems: "flex-end", justifyContent: "flex-end", whiteSpace: "nowrap" }}>
                    <Button size="small" aria-label={`Details: ${actionTitle(a)}${a.primaryEmail ? `, ${a.primaryEmail}` : ""}`} onClick={() => setDetail(a)}>
                      Details
                    </Button>
                    {undo.offers(a) && (
                      <UndoButton
                        action={a}
                        pollMs={pollMs}
                        onStarted={() => undo.started(a)}
                        onSettled={(result) => {
                          undo.settled(a, result);
                          setAttempt((n) => n + 1);
                        }}
                      />
                    )}
                    </Box>
                  </TableCell>
                </TableRow>
              );
            })}
          </TableBody>
        </Table>
      </TableContainer>
      {moreFailed && (
        <Alert severity="error" variant="outlined" role="alert" sx={{ mt: 1.5 }}>
          Older actions didn't load. Try again.
        </Alert>
      )}
      {load.more && (
        <Button sx={{ mt: 1.5 }} disabled={loadingMore} onClick={() => void loadOlder(load.pages)}>
          Show older actions
        </Button>
      )}
      {detail && <DetailsDialog action={detail} onClose={() => setDetail(null)} />}
    </>
  );
}

type Detail = { kind: "loading" } | { kind: "error" } | { kind: "ok"; action: ActionDto };

/** Raw JSON as it was recorded, indented; nothing recorded reads as such. */
function pretty(value: unknown): string {
  return value === null || value === undefined ? "None recorded" : JSON.stringify(value, null, 2);
}

function Call({ title, call }: { title: string; call: ActionCallDto | null }) {
  return (
    <Box component="section" aria-label={title} sx={{ mb: 2 }}>
      <Typography variant="subtitle2" component="h3">
        {title}
      </Typography>
      {call === null ? (
        <Typography component="p" variant="body2" sx={{ color: "text.secondary" }}>
          Not made.
        </Typography>
      ) : (
        <>
          <Typography component="p" variant="body2" sx={{ fontFamily: "monospace", overflowWrap: "anywhere" }}>
            {call.verb} {call.endpoint}
          </Typography>
          <Typography component="p" variant="body2" sx={{ color: "text.secondary", mb: 0.5 }}>
            {call.status === null ? "Google did not answer." : `Google answered ${call.status}.`}
          </Typography>
          <JsonBlock label={`${title}: what was sent`} value={call.request} />
          <JsonBlock label={`${title}: what Google answered`} value={call.response} />
        </>
      )}
    </Box>
  );
}

function JsonBlock({ label, value }: { label: string; value: unknown }) {
  return (
    <Box
      component="pre"
      aria-label={label}
      sx={{ m: 0, mb: 1, p: 1.5, borderRadius: 1, bgcolor: "action.hover", fontFamily: "monospace", fontSize: "0.8125rem", lineHeight: 1.5, whiteSpace: "pre-wrap", overflowWrap: "anywhere" }}
    >
      {pretty(value)}
    </Box>
  );
}

/** One action with the two Google calls it made, as recorded, and who approved it. */
function DetailsDialog({ action, onClose }: { action: ActionDto; onClose: () => void }) {
  const [detail, setDetail] = useState<Detail>({ kind: "loading" });

  useEffect(() => {
    let cancelled = false;
    fetchJson<ActionDto>(`${API}/actions/${encodeURIComponent(action.id)}`).then((result) => {
      if (cancelled) return;
      setDetail(result.kind === "ok" && result.value ? { kind: "ok", action: result.value } : { kind: "error" });
    });
    return () => {
      cancelled = true;
    };
  }, [action.id]);

  const outcome = actionOutcomeText(action);
  return (
    <Dialog open onClose={onClose} fullWidth maxWidth="md" aria-labelledby="activity-action-title">
      <DialogTitle id="activity-action-title" sx={{ overflowWrap: "anywhere" }}>
        {actionTitle(action)}
        {action.primaryEmail ? `: ${action.primaryEmail}` : ""}
      </DialogTitle>
      <DialogContent dividers>
        <Stack direction="row" spacing={1} useFlexGap sx={{ alignItems: "center", flexWrap: "wrap", mb: 1.5 }}>
          <Chip size="small" variant="outlined" color={outcome.tone} label={outcome.label} />
          {outcome.detail && (
            <Typography component="span" variant="body2">
              {outcome.detail}
            </Typography>
          )}
        </Stack>
        <Typography component="p" variant="body2" sx={{ mb: 0.5 }}>
          Approved by {action.approvedBy ?? "an admin (not recorded)"}
          {action.approvedAt ? ` on ${formatShortDateTime(action.approvedAt)}` : ""}.
        </Typography>
        {actionScheduleLine(action) && (
          <Typography component="p" variant="body2" sx={{ mb: 0.5 }}>
            {actionScheduleLine(action)}.
          </Typography>
        )}
        <Typography component="p" variant="body2" sx={{ mb: 2 }}>
          <Link component={RouterLink} to="/activity?tab=proposals" onClick={onClose}>
            See the proposal and why it was made
          </Link>
        </Typography>
        {detail.kind === "loading" && <CircularProgress size={22} aria-label="Loading the details" />}
        {detail.kind === "error" && (
          <Alert severity="error" variant="outlined">
            The details didn't load. Close and try again.
          </Alert>
        )}
        {detail.kind === "ok" && (
          <>
            {detail.action.identity && <Call title="Who the account is now" call={detail.action.identity} />}
            {/* Data transfer spec §7.3: the recipient's read, the applications list, and any list read that settled it. */}
            {(detail.action.moreCalls ?? []).filter((c) => !settlingRead(c)).map((c, i) => (
              <Call key={`${c.endpoint}-${i}`} title={moreCallTitle(c.endpoint)} call={c} />
            ))}
            <Call title="Check before changing" call={detail.action.precheck} />
            <Call title="The change" call={detail.action.write} />
            {/* Review N-2: a list read that settled an unconfirmed request was made afterwards, so it comes after the request. */}
            {(detail.action.moreCalls ?? []).filter(settlingRead).map((c, i) => (
              <Call key={`settle-${i}`} title={moreCallTitle(c.endpoint)} call={c} />
            ))}
          </>
        )}
      </DialogContent>
      <DialogActions>
        <Button onClick={onClose}>Close</Button>
      </DialogActions>
    </Dialog>
  );
}

/** What each of a transfer's extra calls was for. */
function moreCallTitle(endpoint: string): string {
  if (endpoint === "directory.users.get") return "Who the files go to";
  if (endpoint === "datatransfer.applications.list") return "What Google can transfer in this domain";
  if (endpoint === "datatransfer.transfers.list") return "Google's list of transfers, read afterwards";
  return endpoint;
}

/** A transfer's extra call made after the request: the transfer-list read that settled it (the run's own list read is its precheck). */
function settlingRead(c: { endpoint: string }): boolean {
  return c.endpoint === "datatransfer.transfers.list";
}
