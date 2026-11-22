/**
 * Activity (agent spec §5.3): what the agent did, so the admin never has to wonder. Up to four
 * tabs, kept in the address as `?tab=` so a link or a reload lands on the same one:
 *
 * - **Emails** (`messages`, the default): every email the agent queued, whether it went and, if
 *   not, why in plain words. "Read" opens it exactly as it was sent, text and all.
 * - **Proposals** (`proposals`): every proposal, the open ones first, answerable here as on Home;
 *   then the decided ones, with what became of each, who answered, when and why.
 * - **Actions** (`actions`): every change made in the domain, with Google's answers and an undo
 *   where there is one. Only while the deployment can make changes; otherwise the tab is not
 *   there and its address reads as the emails tab.
 * - **History** (`history`): the scan history, the `History` screen as it always was.
 *
 * With the agent off there is nothing for the first three to show, so the page is `History` alone,
 * exactly the page it was before the agent existed.
 *
 * Only an approval changes the domain (Rule 8), after the admin's confirmation, as on Home;
 * every other answer records what the admin decided.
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
  Tab,
  Table,
  TableBody,
  TableCell,
  TableContainer,
  TableHead,
  TableRow,
  Tabs,
  Typography,
} from "@mui/material";
import { useEffect, useState } from "react";
import { Link as RouterLink, useSearchParams } from "react-router";
import { fetchJson } from "../api/client";
import type { AgentSettingsDto, MessageDto, PlanType, ProposalDecision, ProposalDto, ProposalState, ScanStatus, SessionDto } from "../api/types";
import { formatShortDateTime } from "../format/date";
import { useBilling } from "../hooks/useBilling";
import {
  type ApproveResult,
  approvedResult,
  approveResultLink,
  approveResultText,
  grantUrlFor,
  isScheduled,
  keepsCard,
  waitsForDate,
  type Said,
  saidOf,
  WITHDRAW_TOO_LATE,
  type WithdrawOutcome,
  withdrawApproval,
  WITHDRAWN,
} from "../lib/actions";
import { CHANGE_ON_HOME, scheduledChip } from "../lib/scheduleCopy";
import { messageStatus, proposalOutcomeText, proposalTitle, routineLabel } from "../lib/agent";
import { isLocked } from "../lib/billing";
import ActionsTab from "./ActionsTab";
import History from "./History";
import ProposalCard from "./ProposalCard";
import SaidList from "./SaidList";
import { SignInAgainLink } from "./SignInAgain";
import { visuallyHidden } from "../styles/visuallyHidden";

export interface ActivityProps {
  session: SessionDto;
  /** The current scan's status, for the History tab's refetch. */
  scanStatus?: ScanStatus | null;
  /** How often to ask whether Google has answered an approval or an undo, in ms. */
  pollMs?: number;
}

type TabValue = "messages" | "proposals" | "actions" | "history";

const TABS: Array<{ value: TabValue; label: string }> = [
  { value: "messages", label: "Emails" },
  { value: "proposals", label: "Proposals" },
  { value: "actions", label: "Actions" },
  { value: "history", label: "History" },
];

const API = "/api/v1/agent";
const PAGE_SIZE = 50;
/** As many open proposals as `/proposals` serves in one page. */
const OPEN_SIZE = 200;
/** Approved first: each is still pending against the domain, so it gets the whole page `/proposals` serves. */
const DECIDED_STATES: Array<{ state: ProposalState; size: number }> = [
  { state: "APPROVED", size: OPEN_SIZE },
  ...(["EXECUTED", "FAILED", "SKIPPED_CHANGED", "DECLINED", "EXPIRED"] as const).map((state) => ({ state, size: PAGE_SIZE })),
];

/** The tab an address names, among those there are: Actions needs a deployment that can make changes. */
function tabOf(param: string | null, actionsEnabled: boolean): TabValue {
  return TABS.some((t) => t.value === param && (t.value !== "actions" || actionsEnabled)) ? (param as TabValue) : "messages";
}

export default function Activity({ session, scanStatus = null, pollMs = 2000 }: ActivityProps) {
  const [params, setParams] = useSearchParams();
  // Whether the Actions tab exists: null until the settings say. A failed read counts as off.
  const [actionsEnabled, setActionsEnabled] = useState<boolean | null>(null);
  const agentEnabled = session.agentEnabled;

  useEffect(() => {
    if (!agentEnabled) return;
    let cancelled = false;
    fetchJson<AgentSettingsDto>(`${API}/settings`).then((result) => {
      if (!cancelled) setActionsEnabled(result.kind === "ok" && result.value ? result.value.actionsEnabled : false);
    });
    return () => {
      cancelled = true;
    };
  }, [agentEnabled]);

  if (!agentEnabled) return <History scanStatus={scanStatus} />;
  const tab = tabOf(params.get("tab"), actionsEnabled === true);
  const tabs = TABS.filter((t) => t.value !== "actions" || actionsEnabled === true);
  // An address that names the Actions tab waits for the settings rather than flashing the emails.
  const waitingForTab = params.get("tab") === "actions" && actionsEnabled === null;

  return (
    <Box component="main">
      <Box sx={{ mb: { xs: 2, md: 2.5 } }}>
        <Typography variant="overline" component="p" sx={{ color: "primary.main" }}>
          Activity
        </Typography>
        <Typography variant="h2" component="h1">
          What your agent did
        </Typography>
      </Box>
      <Tabs
        value={tab}
        onChange={(_, next: TabValue) => setParams({ tab: next }, { replace: true })}
        aria-label="Activity"
        variant="scrollable"
        allowScrollButtonsMobile
        sx={{ mb: { xs: 2.5, md: 3 }, borderBottom: 1, borderColor: "divider" }}
      >
        {tabs.map((t) => (
          <Tab key={t.value} value={t.value} label={t.label} id={`activity-tab-${t.value}`} aria-controls={`activity-panel-${t.value}`} />
        ))}
      </Tabs>
      <Box role="tabpanel" id={`activity-panel-${tab}`} aria-labelledby={`activity-tab-${tab}`}>
        {waitingForTab && <LinearProgress aria-label="Loading actions" />}
        {!waitingForTab && tab === "messages" && <Messages />}
        {tab === "proposals" && <Proposals planType={session.planType} renewalDate={session.renewalDate} pollMs={pollMs} />}
        {tab === "actions" && <ActionsTab pollMs={pollMs} />}
        {tab === "history" && <History scanStatus={scanStatus} embedded />}
      </Box>
    </Box>
  );
}

// ---- Emails ----

type MessagesLoad = { kind: "loading" } | { kind: "error" } | { kind: "ok"; items: MessageDto[]; more: boolean };

function Messages() {
  const [load, setLoad] = useState<MessagesLoad>({ kind: "loading" });
  const [page, setPage] = useState(0);
  const [attempt, setAttempt] = useState(0);
  const [loadingMore, setLoadingMore] = useState(false);
  const [reading, setReading] = useState<MessageDto | null>(null);

  useEffect(() => {
    let cancelled = false;
    fetchJson<MessageDto[]>(`${API}/activity?page=${page}&size=${PAGE_SIZE}`).then((result) => {
      if (cancelled) return;
      setLoadingMore(false);
      setLoad((previous) => {
        if (result.kind !== "ok" || !result.value) return previous.kind === "ok" ? previous : { kind: "error" };
        const before = previous.kind === "ok" && page > 0 ? previous.items : [];
        return { kind: "ok", items: [...before, ...result.value], more: result.value.length === PAGE_SIZE };
      });
    });
    return () => {
      cancelled = true;
    };
  }, [page, attempt]);

  if (load.kind === "loading") return <LinearProgress aria-label="Loading emails" />;
  if (load.kind === "error") {
    return (
      <RetryAlert
        text="Emails didn't load."
        onRetry={() => {
          setLoad({ kind: "loading" });
          setAttempt((n) => n + 1);
        }}
      />
    );
  }
  if (load.items.length === 0) {
    return (
      <Typography component="p" sx={{ color: "text.secondary" }}>
        No emails yet. Switch on a routine in{" "}
        <Link component={RouterLink} to="/settings">
          Settings
        </Link>{" "}
        and every email it sends shows up here, readable as it went out.
      </Typography>
    );
  }

  return (
    <>
      <TableContainer component={Paper} variant="outlined">
        <Table size="small" aria-label="Emails your agent sent">
          <TableHead>
            <TableRow>
              <TableCell component="th" scope="col">Email</TableCell>
              <TableCell component="th" scope="col" sx={{ display: { xs: "none", md: "table-cell" } }}>To</TableCell>
              <TableCell component="th" scope="col">Delivery</TableCell>
              <TableCell component="th" scope="col" sx={{ display: { xs: "none", sm: "table-cell" } }}>When</TableCell>
              <TableCell component="th" scope="col" align="right">
                <Box component="span" sx={visuallyHidden}>
                  Open
                </Box>
              </TableCell>
            </TableRow>
          </TableHead>
          <TableBody>
            {load.items.map((m) => {
              const status = messageStatus(m);
              return (
                <TableRow key={m.id}>
                  <TableCell>
                    <Typography component="span" variant="caption" sx={{ display: "block", color: "text.secondary" }}>
                      {routineLabel(m.routineKind)}
                    </Typography>
                    <Box component="span" sx={{ overflowWrap: "anywhere" }}>
                      {m.subject}
                    </Box>
                    {m.sample && <Chip size="small" variant="outlined" label="Sample" sx={{ ml: 1 }} />}
                  </TableCell>
                  <TableCell sx={{ color: "text.secondary", overflowWrap: "anywhere", display: { xs: "none", md: "table-cell" } }}>
                    {m.recipient}
                  </TableCell>
                  <TableCell>
                    <Chip size="small" variant="outlined" color={status.tone} label={status.label} />
                    {status.detail && (
                      <Typography component="span" variant="caption" sx={{ display: "block", color: "text.secondary", mt: 0.25, maxWidth: 280 }}>
                        {status.detail}
                      </Typography>
                    )}
                  </TableCell>
                  <TableCell sx={{ color: "text.secondary", whiteSpace: "nowrap", display: { xs: "none", sm: "table-cell" } }}>
                    {formatShortDateTime(m.sentAt ?? m.createdAt)}
                  </TableCell>
                  <TableCell align="right">
                    <Button size="small" aria-label={`Read: ${m.subject}`} onClick={() => setReading(m)}>
                      Read
                    </Button>
                  </TableCell>
                </TableRow>
              );
            })}
          </TableBody>
        </Table>
      </TableContainer>
      {load.more && (
        <Button
          sx={{ mt: 1.5 }}
          disabled={loadingMore}
          onClick={() => {
            setLoadingMore(true);
            setPage((p) => p + 1);
          }}
        >
          Show older emails
        </Button>
      )}
      {reading && <MessageDialog message={reading} onClose={() => setReading(null)} />}
    </>
  );
}

type Body = { kind: "loading" } | { kind: "error" } | { kind: "ok"; message: MessageDto };

/** One email, as it was sent: its plain-text body, wrapped, in the monospace it was written in. */
function MessageDialog({ message, onClose }: { message: MessageDto; onClose: () => void }) {
  const [body, setBody] = useState<Body>({ kind: "loading" });

  useEffect(() => {
    let cancelled = false;
    fetchJson<MessageDto>(`${API}/activity/${encodeURIComponent(message.id)}`).then((result) => {
      if (cancelled) return;
      setBody(result.kind === "ok" && result.value ? { kind: "ok", message: result.value } : { kind: "error" });
    });
    return () => {
      cancelled = true;
    };
  }, [message.id]);

  const status = messageStatus(message);
  return (
    <Dialog open onClose={onClose} fullWidth maxWidth="md" aria-labelledby="activity-message-title">
      <DialogTitle id="activity-message-title" sx={{ overflowWrap: "anywhere" }}>
        {message.subject}
      </DialogTitle>
      <DialogContent dividers>
        <Typography component="p" variant="body2" sx={{ color: "text.secondary", mb: 1.5 }}>
          {routineLabel(message.routineKind)} to {message.recipient} · {status.label}
          {message.sentAt ? ` ${formatShortDateTime(message.sentAt)}` : ""}
          {message.sample ? " · Sample" : ""}
        </Typography>
        {body.kind === "loading" && <CircularProgress size={22} aria-label="Loading the email" />}
        {body.kind === "error" && (
          <Alert severity="error" variant="outlined">
            This email didn't load. Close and try again.
          </Alert>
        )}
        {body.kind === "ok" && (
          <>
            {body.message.writtenBy === "AI" && (
              <Typography component="p" variant="caption" sx={{ display: "block", color: "text.secondary", mb: 1 }}>
                The words are AI's; every figure is counted from your scan.
              </Typography>
            )}
            <Box
              component="pre"
              data-testid="message-text"
              sx={{
                m: 0,
                p: 2,
                borderRadius: 1,
                bgcolor: "action.hover",
                fontFamily: "monospace",
                fontSize: "0.8125rem",
                lineHeight: 1.6,
                whiteSpace: "pre-wrap",
                overflowWrap: "anywhere",
              }}
            >
              {body.message.renderedText ?? ""}
            </Box>
          </>
        )}
      </DialogContent>
      <DialogActions>
        <Button onClick={onClose}>Close</Button>
      </DialogActions>
    </Dialog>
  );
}

// ---- Proposals ----

type ProposalsLoad =
  | { kind: "loading" }
  | { kind: "error" }
  | { kind: "ok"; open: ProposalDto[]; decided: ProposalDto[]; actionsEnabled: boolean; canSuspend: boolean };

/** When a decided proposal was settled: its answer, or the day it expired unanswered. */
const settledAt = (p: ProposalDto) => p.decidedAt ?? p.expiresAt;

function Proposals({ planType, renewalDate, pollMs }: { planType: PlanType; renewalDate: string | null; pollMs: number }) {
  const { billing } = useBilling();
  const locked = isLocked(billing);
  const [load, setLoad] = useState<ProposalsLoad>({ kind: "loading" });
  const [attempt, setAttempt] = useState(0);
  const [said, setSaid] = useState<Said[]>([]);
  // Cards the open list no longer holds but that still have something to say, from a copy of
  // their proposal: one being approved (no longer open, so a reload drops it, while it waits for
  // Google), and one held (the permission, the rate limit, a stale scan), whose card says why and
  // carries the button that fixes it.
  const [kept, setKept] = useState<ProposalDto[]>([]);
  // Answered proposals whose card has done its job, until the list is read again without them.
  const [answered, setAnswered] = useState<string[]>([]);

  useEffect(() => {
    let cancelled = false;
    Promise.all([
      fetchJson<ProposalDto[]>(`${API}/proposals?state=PROPOSED&page=0&size=${OPEN_SIZE}`),
      fetchJson<AgentSettingsDto>(`${API}/settings`),
      ...DECIDED_STATES.map(({ state, size }) => fetchJson<ProposalDto[]>(`${API}/proposals?state=${state}&page=0&size=${size}`)),
    ]).then(([open, settings, ...decided]) => {
      if (cancelled) return;
      setLoad((previous) => {
        // The settings say whether Approve can work: unread, "switched off" would be a guess, so the tab says it didn't load.
        if (open.kind !== "ok" || !open.value || settings.kind !== "ok" || !settings.value || decided.some((d) => d.kind !== "ok" || !d.value)) {
          return previous.kind === "ok" ? previous : { kind: "error" };
        }
        const all = decided.flatMap((d) => (d.kind === "ok" ? ((d.value as ProposalDto[] | null) ?? []) : []));
        all.sort((a, b) => settledAt(b).localeCompare(settledAt(a)));
        return {
          kind: "ok",
          open: open.value as ProposalDto[],
          decided: all,
          actionsEnabled: (settings.value as AgentSettingsDto).actionsEnabled,
          canSuspend: (settings.value as AgentSettingsDto).canSuspend,
        };
      });
    });
    return () => {
      cancelled = true;
    };
  }, [attempt]);

  if (load.kind === "loading") return <LinearProgress aria-label="Loading proposals" />;
  if (load.kind === "error") {
    return (
      <RetryAlert
        text="Proposals didn't load."
        onRetry={() => {
          setLoad({ kind: "loading" });
          setAttempt((n) => n + 1);
        }}
      />
    );
  }

  const keep = (p: ProposalDto) => setKept((k) => (k.some((x) => x.id === p.id) ? k : [...k, p]));
  const release = (id: string) => setKept((k) => k.filter((x) => x.id !== id));
  const onDecided = (p: ProposalDto, decision: ProposalDecision, result?: ApproveResult) => {
    setAttempt((n) => n + 1);
    if (keepsCard(decision, result)) {
      keep(p);
      return;
    }
    release(p.id);
    // Approved for a later date: it is listed among the decided ones, with its date, once the tab is read again.
    if (!isScheduled(result)) setAnswered((ids) => [...ids, p.id]);
    const line = saidOf(p, decision, result);
    setSaid((all) => [...all.filter((x) => x.id !== p.id), line]);
  };

  const waiting = [...load.open, ...kept.filter((k) => !load.open.some((p) => p.id === k.id))].filter((p) => !answered.includes(p.id));

  if (waiting.length === 0 && load.decided.length === 0 && said.length === 0) {
    return (
      <Typography component="p" sx={{ color: "text.secondary" }}>
        Nothing proposed yet. After each scan I propose what's worth doing; it shows up here and on Home.
      </Typography>
    );
  }

  return (
    <Stack spacing={3.5}>
      <Box component="section" aria-labelledby="activity-open-heading">
        <Typography id="activity-open-heading" variant="h4" component="h2" sx={{ mb: 0.5 }}>
          Waiting for you ({waiting.length})
        </Typography>
        <Typography component="p" variant="body2" sx={{ color: "text.secondary", mb: 1.5 }}>
          Nothing changes in your domain until you approve it. Snoozed proposals come back here when the snooze ends.
        </Typography>
        <SaidList said={said} sx={{ mb: 1.5 }} />
        {waiting.length === 0 ? (
          <Typography component="p" sx={{ color: "text.secondary" }}>
            Nothing open right now.
          </Typography>
        ) : (
          <Stack spacing={1.5}>
            {waiting.map((p) => (
              <ProposalCard
                key={p.id}
                proposal={p}
                actionsEnabled={load.actionsEnabled}
                locked={locked}
                planType={planType}
                renewalDate={renewalDate}
                canSuspend={load.canSuspend}
                pollMs={pollMs}
                onDecided={(_id, decision, result) => onDecided(p, decision, result)}
                onApproving={(_id, active) => (active ? keep(p) : release(p.id))}
              />
            ))}
          </Stack>
        )}
      </Box>
      {load.decided.length > 0 && (
        <Box component="section" aria-labelledby="activity-decided-heading">
          <Typography id="activity-decided-heading" variant="h4" component="h2" sx={{ mb: 1.5 }}>
            Decided
          </Typography>
          <TableContainer component={Paper} variant="outlined">
            <Table size="small" aria-label="Decided proposals">
              <TableHead>
                <TableRow>
                  <TableCell component="th" scope="col">Proposal</TableCell>
                  <TableCell component="th" scope="col">Outcome</TableCell>
                  <TableCell component="th" scope="col">Decided by</TableCell>
                  <TableCell component="th" scope="col">When</TableCell>
                  <TableCell component="th" scope="col">Reason</TableCell>
                </TableRow>
              </TableHead>
              <TableBody>
                {load.decided.filter((p) => p.state !== "APPROVED" || (!kept.some((k) => k.id === p.id) && !answered.includes(p.id))).map((p) => (
                  <TableRow key={p.id}>
                    <TableCell>
                      {proposalTitle(p.kind, p.skuName, p.reviewOf ?? null)}
                      {p.primaryEmail && (
                        <Typography component="span" variant="caption" sx={{ display: "block", color: "text.secondary", overflowWrap: "anywhere" }}>
                          {p.primaryEmail}
                        </Typography>
                      )}
                    </TableCell>
                    <TableCell>
                      {proposalOutcomeText(p)}
                      {p.state === "APPROVED" && (
                        <PendingNote
                          proposal={p}
                          canSuspend={load.canSuspend}
                          actionsEnabled={load.actionsEnabled}
                          onChanged={(line) => {
                            if (line) setSaid((all) => [...all.filter((x) => x.id !== line.id), line]);
                            if (line?.severity === "success") setAnswered((ids) => [...ids, p.id]);
                            setAttempt((n) => n + 1);
                          }}
                        />
                      )}
                    </TableCell>
                    <TableCell sx={{ overflowWrap: "anywhere" }}>{p.decidedBy ?? (p.state === "EXPIRED" ? "No one answered" : "Not recorded")}</TableCell>
                    <TableCell sx={{ whiteSpace: "nowrap", color: "text.secondary" }}>{formatShortDateTime(settledAt(p))}</TableCell>
                    <TableCell sx={{ color: p.declineReason ? "text.primary" : "text.secondary" }}>{p.declineReason ?? "None given"}</TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </TableContainer>
        </Box>
      )}
    </Stack>
  );
}

/** An approval still pending, in the decided table: why it waits, what fixes that, and the way to stop it. */
function PendingNote({
  proposal: p,
  canSuspend,
  actionsEnabled,
  onChanged,
}: {
  proposal: ProposalDto;
  canSuspend: boolean;
  actionsEnabled: boolean;
  onChanged: (line: Said | null) => void;
}) {
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState<Extract<WithdrawOutcome, { kind: "failed" }> | null>(null);
  const result = approvedResult(p, canSuspend);
  const link = approveResultLink(result, grantUrlFor(p.id));

  async function withdraw() {
    setBusy(true);
    setFailure(null);
    const outcome = await withdrawApproval(p.id);
    setBusy(false);
    if (outcome.kind === "failed") {
      setFailure(outcome);
      return;
    }
    if (outcome.kind === "tooLate") onChanged({ id: p.id, text: WITHDRAW_TOO_LATE, severity: "info", about: p.primaryEmail });
    else onChanged(saidOf(p, "DECLINE", WITHDRAWN));
  }

  // Scheduled actions spec §5.4: an approval with a date carries its chip; the date is changed on its card (Home, by its link),
  // which offers it only while actions are on (review item 7). One whose call has started is under way: no chip (review item 1).
  const schedule = waitsForDate(p) ? (p.schedule ?? null) : null;
  return (
    <Box sx={{ mt: 0.25, maxWidth: 320 }}>
      {schedule && <Chip size="small" color="primary" variant="outlined" label={scheduledChip(schedule.scheduledFor)} sx={{ mt: 0.25, mb: 0.5 }} />}
      <Typography component="span" variant="caption" sx={{ display: "block", color: "text.secondary" }}>
        {approveResultText(result, p.kind)}
      </Typography>
      {schedule && actionsEnabled && (
        <Link component={RouterLink} to={`/home?proposal=${encodeURIComponent(p.id)}`} variant="caption" sx={{ display: "inline-block", mt: 0.25 }}>
          {CHANGE_ON_HOME}
        </Link>
      )}
      <Stack direction="row" spacing={1} useFlexGap sx={{ flexWrap: "wrap", mt: 0.5 }}>
        {link && (
          <Button size="small" variant="outlined" href={link.href}>
            {link.label}
          </Button>
        )}
        {p.withdrawable === true && (
          <Button size="small" variant="outlined" disabled={busy} aria-label={`Withdraw approval${p.primaryEmail ? `, ${p.primaryEmail}` : ""}`} onClick={() => void withdraw()}>
            Withdraw approval
          </Button>
        )}
      </Stack>
      {failure && (
        <Alert severity={failure.severity} variant="outlined" role="alert" sx={{ mt: 1 }} action={failure.signIn ? <SignInAgainLink /> : undefined}>
          {failure.text}
        </Alert>
      )}
    </Box>
  );
}

function RetryAlert({ text, onRetry }: { text: string; onRetry: () => void }) {
  return (
    <Alert
      severity="error"
      variant="outlined"
      action={
        <Button color="inherit" size="small" onClick={onRetry}>
          Retry
        </Button>
      }
    >
      {text}
    </Alert>
  );
}
