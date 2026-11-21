/**
 * The agent's part of Home (agent spec §5.2): what it would say about the scan the dashboard
 * shows, what it proposes, what changed, what is worth watching, and the weekly briefing switch.
 * Ask Radar (spec 2026-11-20) sits under the lead: the questions an admin asks next.
 * It loads on its own, once the scan has finished, so the dashboard never waits for it.
 *
 * One part does not wait: approvals still pending (and those scheduled for a later date, in their own
 * section, scheduled actions spec §5.3), and the notice from Google's permission screen.
 * A pending change to the domain is always on the page (Rule 8), whatever became of the latest
 * scan, and a hold that says "run a scan" must not hide the card it is about. Until Home can be
 * read, `/agent/settings` says what those cards need.
 *
 * Every count and figure here is a DTO field (Rule 9). The lead's text is shown as written,
 * since the model may have written it, and nothing is read back out of it: the chip beside it
 * is `HomeDto.number`, the card figures are the proposals' own, and the release total is
 * `releaseMonthlyMinor` (Workspace releases; add-on releases are `addOnReleaseMonthlyMinor`, ruling 197). A figure says when the plan lets the admin have it (CLAUDE.md §6 risk 1)
 * and whether it rests on a list price (Rule 3).
 *
 * A 404 means the agent is off on the server (`AgentApiGuard`), so the panel renders nothing and
 * the dashboard is what it always was.
 */
import ScheduleRoundedIcon from "@mui/icons-material/ScheduleRounded";
import { Alert, Box, Button, Card, Chip, Link, Skeleton, Stack, Typography } from "@mui/material";
import { type ReactNode, useEffect, useRef, useState } from "react";
import { Link as RouterLink } from "react-router";
import { fetchJson, type FetchResult } from "../api/client";
import type { AgentSettingsDto, HomeDto, PlanType, ProposalDecision, ProposalDto, RoutineDto, ScanStatus } from "../api/types";
import { formatLongDate } from "../format/date";
import { useBilling } from "../hooks/useBilling";
import { useGrantNotice } from "../hooks/useGrantNotice";
import {
  APPROVALS_RUNNING_NOW,
  type ApproveResult,
  approveResultLink,
  approveResultText,
  approveSeverity,
  grantRetryUrl,
  isScheduled,
  keepsCard,
  waitsForDate,
  proposalResult,
  type Said,
  saidOf,
} from "../lib/actions";
import { isLocked } from "../lib/billing";
import { figureText, planRealisable } from "../lib/agent";
import { SCHEDULED_HEADING, SCHEDULED_INTRO } from "../lib/scheduleCopy";
import { wrappingChip } from "../styles/wrappingChip";
import { AgentLines, FindingChips } from "./AgentLines";
import { useApproveAll } from "./ApproveAll";
import AskRadar from "./AskRadar";
import BriefingSwitch from "./BriefingSwitch";
import ProposalCard from "./ProposalCard";
import RecentActions from "./RecentActions";
import SaidList from "./SaidList";
import { toneText } from "../theme";

export interface AgentPanelProps {
  /** The scan the dashboard shows; Home speaks from it. */
  jobId: string | null;
  status: ScanStatus | null;
  /** `?proposal=`: the card to bring into view, e.g. from an email's link. */
  openProposalId?: string | null;
  /** The plan the admin declared (`SessionDto`): the approve dialogs say what a release does to the bill on it. */
  planType: PlanType;
  renewalDate: string | null;
  /** Told the routines each time Home is read, so Home can show the upgrade notice under the figure without a second read. */
  onRoutines?: (routines: RoutineDto[]) => void;
  /** How often to ask whether Google has answered an approval, in ms. */
  pollMs?: number;
}

type View = { kind: "ok"; home: HomeDto } | { kind: "off" } | { kind: "error" };

/** The page size `/proposals` allows at most. */
const APPROVED_SIZE = 200;
/** Pages read at most: a domain has at most 200 waiting for a date, and approve all takes 200 at a time (ruling 661). */
const APPROVED_MAX_PAGES = 10;

/**
 * Every approval still pending, page by page until a short page (ruling 661): with more than one page's worth, the oldest would
 * otherwise drop off Home, a scheduled one among them, and a pending change to the domain must always be on the page (Rule 8).
 * A page that fails fails the read, so what is on screen is kept rather than replaced by a partial list.
 */
async function readApproved(): Promise<FetchResult<ProposalDto[]>> {
  const all: ProposalDto[] = [];
  for (let page = 0; page < APPROVED_MAX_PAGES; page++) {
    const result = await fetchJson<ProposalDto[]>(`/api/v1/agent/proposals?state=APPROVED&page=${page}&size=${APPROVED_SIZE}`);
    if (result.kind !== "ok" || !result.value) return page === 0 || result.kind === "error" ? result : { kind: "error", status: 0 };
    all.push(...result.value);
    if (result.value.length < APPROVED_SIZE) break;
  }
  // A row approved or run between two pages can be on both: the first copy is kept.
  const seen = new Set<string>();
  const unique = all.filter((p) => {
    if (seen.has(p.id)) return false;
    seen.add(p.id);
    return true;
  });
  return { kind: "ok", value: unique };
}
/** Approvals shown before "Show all": a bulk approval can leave dozens waiting on the daily rate. */
const APPROVED_SHOWN = 10;

/** The approvals still pending against the domain (Rule 8): read every time Home is, since `HomeDto` lists only open proposals. */
type Approved = { items: ProposalDto[]; failed: boolean };

export default function AgentPanel({ jobId, status, openProposalId = null, planType, renewalDate, onRoutines, pollMs = 2000 }: AgentPanelProps) {
  const ready = jobId !== null && (status === "COMPLETE" || status === "PARTIAL");
  // Keyed by the job it was loaded for, so a new scan reads as loading during render.
  const [loaded, setLoaded] = useState<{ jobId: string; view: View } | null>(null);
  const [attempt, setAttempt] = useState(0);
  const [decided, setDecided] = useState<{ ids: string[]; said: Said[] }>({ ids: [], said: [] });
  const [approved, setApproved] = useState<Approved>({ items: [], failed: false });
  // Cards Home no longer lists but that still have something to say, from a copy of their
  // proposal: one being approved (no longer open, so a refresh drops it, while it waits for
  // Google), and one held (the permission, the rate limit, a stale scan), whose card says why and
  // carries the button that fixes it.
  const [kept, setKept] = useState<ProposalDto[]>([]);
  const grantNotice = useGrantNotice();
  // Home can't be read (no finished scan, or the read failed), so the pending cards ask here.
  const homeUnavailable = !ready || (loaded?.jobId === jobId && loaded.view.kind === "error");
  const onRoutinesRef = useRef(onRoutines);
  useEffect(() => {
    onRoutinesRef.current = onRoutines;
  });
  const [settings, setSettings] = useState<{ actionsEnabled: boolean; canSuspend: boolean } | null>(null);

  useEffect(() => {
    if (!ready || jobId === null) return;
    let cancelled = false;
    fetchJson<HomeDto>(`/api/v1/agent/home?jobId=${encodeURIComponent(jobId)}`).then((result) => {
      if (cancelled) return;
      if (result.kind === "ok" && result.value) onRoutinesRef.current?.(result.value.routines);
      setLoaded((previous) => {
        const view: View =
          result.kind === "ok" ? { kind: "ok", home: result.value } : result.kind === "notFound" ? { kind: "off" } : { kind: "error" };
        // A refresh after a decision that fails keeps what is on screen rather than replacing it with an error.
        if (view.kind === "error" && previous?.jobId === jobId && previous.view.kind === "ok") return previous;
        return { jobId, view };
      });
    });
    return () => {
      cancelled = true;
    };
  }, [ready, jobId, attempt]);

  useEffect(() => {
    let cancelled = false;
    readApproved().then((result) => {
      if (cancelled) return;
      if (result.kind === "ok" && result.value) setApproved({ items: result.value.filter((p) => p.state === "APPROVED"), failed: false });
      // A 404 is the agent being off, which the panel shows by showing nothing.
      else if (result.kind === "notFound") setApproved({ items: [], failed: false });
      // Keep what is on screen; only never having read them is worth saying so.
      else setApproved((a) => ({ items: a.items, failed: true }));
    });
    return () => {
      cancelled = true;
    };
  }, [ready, jobId, attempt]);

  useEffect(() => {
    if (!homeUnavailable) return;
    let cancelled = false;
    fetchJson<AgentSettingsDto>("/api/v1/agent/settings").then((result) => {
      if (cancelled) return;
      // Unread, a hold for the permission still offers the way to grant it, as the row says.
      setSettings(result.kind === "ok" && result.value ? result.value : { actionsEnabled: false, canSuspend: false });
    });
    return () => {
      cancelled = true;
    };
  }, [homeUnavailable, attempt]);

  const refresh = () => setAttempt((n) => n + 1);
  const keep = (p: ProposalDto) => setKept((k) => (k.some((x) => x.id === p.id) ? k : [...k, p]));
  const release = (id: string) => setKept((k) => k.filter((x) => x.id !== id));
  const onApproving = (p: ProposalDto, active: boolean) => (active ? keep(p) : release(p.id));
  const onDecided = (p: ProposalDto, decision: ProposalDecision, result?: ApproveResult) => {
    refresh();
    if (keepsCard(decision, result)) {
      // A card read as approved stands in `approved`; only one that was open needs a copy to stay.
      if (p.state === "PROPOSED") keep(p);
      return;
    }
    release(p.id);
    const said = saidOf(p, decision, result);
    // Approved for a later date: said here, and listed under Scheduled once Home is read again, so its id is not hidden.
    const hide = !isScheduled(result);
    setDecided((d) => ({ ids: hide ? [...d.ids, p.id] : d.ids.filter((id) => id !== p.id), said: [...d.said.filter((x) => x.id !== p.id), said] }));
  };
  // Worth saying only if something can actually run on it: a hold for the rate, or a stale scan, still waits.
  // One waiting for its date does not run now (spec §3.1); one held for the permission is already due.
  const canRunNow = approved.items.some((p) => (p.holdReason === null && !waitsForDate(p)) || p.holdReason === "SCOPE_REQUIRED");

  const notice = grantNotice && (
    <Alert
      severity={grantNotice.severity}
      variant="outlined"
      role="status"
      sx={{ mb: 2 }}
      action={
        grantNotice.severity === "error" ? (
          <Button color="inherit" size="small" href={grantRetryUrl(openProposalId)}>
            Allow in Google
          </Button>
        ) : undefined
      }
    >
      {grantNotice.text}
      {grantNotice.severity === "success" && canRunNow ? ` ${APPROVALS_RUNNING_NOW}` : ""}
    </Alert>
  );

  if (homeUnavailable) {
    return (
      <>
        {notice}
        {settings && (
          <PendingOnly
            approved={approved}
            decided={decided}
            settings={settings}
            jobId={jobId}
            openProposalId={openProposalId}
            planType={planType}
            renewalDate={renewalDate}
            pollMs={pollMs}
            onDecided={onDecided}
          />
        )}
        {ready && (
          <Alert
            severity="error"
            variant="outlined"
            sx={{ mb: 2.5 }}
            action={
              <Button
                color="inherit"
                size="small"
                onClick={() => {
                  setLoaded(null);
                  setAttempt((n) => n + 1);
                }}
              >
                Retry
              </Button>
            }
          >
            What your agent found didn't load.
          </Alert>
        )}
      </>
    );
  }
  if (!loaded || loaded.jobId !== jobId) {
    return <Skeleton variant="rounded" height={180} sx={{ mb: 2.5 }} aria-label="Loading what your agent found" />;
  }
  const view = loaded.view;
  if (view.kind !== "ok") return null;

  const home = view.home;

  return (
    <Box component="section" aria-label={`What ${home.agentName} found`} sx={{ mb: 3 }}>
      {notice}
      <Lead home={home} />
      {home.jobId !== null && home.ask && home.ask.length > 0 && (
        <AskRadar
          questions={home.ask}
          jobId={home.jobId}
          agentName={home.agentName}
          currency={home.currency}
          planType={planType}
          pollMs={pollMs}
          onChanged={refresh}
        />
      )}
      <Proposals
        home={home}
        jobId={jobId}
        decided={decided}
        kept={kept}
        approved={approved}
        openProposalId={openProposalId}
        planType={planType}
        renewalDate={renewalDate}
        pollMs={pollMs}
        onDecided={onDecided}
        onApproving={onApproving}
        onFinished={refresh}
      />
      <RecentActions actions={home.recentActions} onUndone={refresh} pollMs={pollMs} />
      <AgentLines home={home} />
      <FindingChips counts={home.findingCounts} />
      <BriefingSwitch routine={home.routines.find((r) => r.kind === "WEEKLY_BRIEFING") ?? null} timeZone={home.timeZone} />
    </Box>
  );
}

/** The agent's opening paragraph, what wrote it, the scan it speaks from, and the idle figure. */
function Lead({ home }: { home: HomeDto }) {
  const { billing } = useBilling();
  // A free domain has no weekly rescans to pause: it is told only how old its scan is.
  const staleText = isLocked(billing)
    ? `The latest scan is ${home.scanOn ? `from ${formatLongDate(home.scanOn)}` : "old"}. Run a scan to refresh.`
    : "Weekly rescans are paused; run a scan to refresh.";
  const n = home.number;
  const figure =
    n && n.monthlyMinor !== null
      ? figureText({
          monthlyMinor: n.monthlyMinor,
          currency: n.currency,
          realisable: planRealisable(n.planType),
          provenance: n.estimated ? "LIST_PRICE_ESTIMATE" : "ADMIN_DECLARED",
        })
      : null;
  const seats = n ? `${n.count} idle ${n.count === 1 ? "seat" : "seats"}` : null;
  // Seats the figure leaves out because no price is known for their licence: said, never hidden.
  const unpriced = n && n.unpricedCount > 0 ? ` (${n.unpricedCount} unpriced)` : "";
  const chip = [seats, figure].filter(Boolean).join(" · ") + (seats ? unpriced : "");
  // A partial scan judged fewer seats. With nothing else to say the lead is this sentence already; never twice.
  const coverageNote = home.coverageNote && !home.lead?.text.includes(home.coverageNote) ? home.coverageNote : null;
  if (!home.lead && !chip && !home.scanOn && !home.stale && !coverageNote) return null;

  return (
    <Card
      variant="outlined"
      sx={{ p: { xs: 2, md: 3 }, mb: 2.5, bgcolor: "brand.soft", borderColor: "primary.light" }}
    >
      {home.lead && (
        <>
          <Typography variant="h3" component="h2" sx={{ mb: 1 }}>
            {home.lead.headline}
          </Typography>
          <Typography component="p" sx={{ maxWidth: "75ch" }}>
            {home.lead.text}
          </Typography>
        </>
      )}
      <Stack direction="row" spacing={1} useFlexGap sx={{ mt: home.lead ? 1.5 : 0, flexWrap: "wrap", alignItems: "center" }}>
        {/* Outlined, not filled: the dark scheme's primary fill is a bright lavender that outshone the lead it sums up. */}
        {chip && <Chip size="small" color="primary" variant="outlined" label={chip} sx={{ ...wrappingChip, fontWeight: 600 }} />}
        {home.lead && (
          <Chip size="small" variant="outlined" label={home.lead.writtenBy === "AI" ? "Written by AI" : "Summary"} />
        )}
        {home.scanOn && (
          <Typography component="span" variant="caption" sx={{ color: "text.secondary" }}>
            From the scan of {formatLongDate(home.scanOn)}
          </Typography>
        )}
      </Stack>
      {coverageNote && (
        <Typography component="p" variant="body2" sx={{ mt: 1, maxWidth: "75ch" }}>
          {coverageNote}
        </Typography>
      )}
      {home.lead?.writtenBy === "AI" && (
        <Typography component="p" variant="caption" sx={{ color: "text.secondary", mt: 0.75 }}>
          The words are AI's; every figure is counted from your scan.
        </Typography>
      )}
      {home.stale && (
        <Stack direction="row" spacing={0.75} sx={{ mt: 1, alignItems: "center", color: toneText("warning") }}>
          <ScheduleRoundedIcon fontSize="small" aria-hidden />
          <Typography component="p" variant="body2" sx={{ color: "inherit", fontWeight: 500 }}>
            {staleText}
          </Typography>
        </Stack>
      )}
    </Card>
  );
}

/**
 * What `?proposal=` turned out to be: a card to show (open, or approved and pending), an outcome to
 * state (it ran), no longer anything to act on, or a read that failed, which says nothing about it.
 */
type LinkedProposal =
  | { kind: "idle" }
  | { kind: "found"; proposal: ProposalDto }
  | { kind: "ended"; proposal: ProposalDto }
  | { kind: "gone" }
  | { kind: "unread" };

function linkedFrom(p: ProposalDto, now: number): LinkedProposal {
  switch (p.state) {
    case "PROPOSED": {
      const asleep = p.snoozedUntil !== null && new Date(p.snoozedUntil).getTime() > now;
      return asleep || new Date(p.expiresAt).getTime() <= now ? { kind: "gone" } : { kind: "found", proposal: p };
    }
    case "APPROVED":
      return { kind: "found", proposal: p };
    case "DECLINED":
    case "EXPIRED":
      return { kind: "gone" };
    default:
      return { kind: "ended", proposal: p };
  }
}

/** A pending card's key: a new hold or a new date is a new reading, so the card opens again on what it now stands at. */
function pendingKey(p: ProposalDto): string {
  return `${p.id}:${p.holdReason}:${p.schedule?.scheduledAt ?? ""}`;
}

/** Spec §5.3: held ones first (each says what to do), then the soonest; rows due together in the order they were approved. */
function scheduledOrder(a: ProposalDto, b: ProposalDto): number {
  const held = Number(b.holdReason !== null) - Number(a.holdReason !== null);
  if (held !== 0) return held;
  const due = (a.schedule?.dueAt ?? "").localeCompare(b.schedule?.dueAt ?? "");
  return due !== 0 ? due : (a.decidedAt ?? "").localeCompare(b.decidedAt ?? "");
}

/**
 * Spec §5.3: approvals with a date, neither run nor skipped, after the pending approvals: up to ten and then "Show all". Home
 * reads them with the other approvals and splits them by `schedule` (ruling 615).
 */
function ScheduledSection({ scheduled, first = null, card }: { scheduled: ProposalDto[]; first?: string | null; card: (p: ProposalDto) => ReactNode }) {
  const [showAll, setShowAll] = useState(false);
  if (scheduled.length === 0) return null;
  const sorted = [...scheduled].sort(scheduledOrder);
  // The one a link opened first, so it is never behind "Show all".
  const ordered = [...sorted.filter((p) => p.id === first), ...sorted.filter((p) => p.id !== first)];
  const shown = showAll ? ordered : ordered.slice(0, APPROVED_SHOWN);
  return (
    <Box component="section" aria-labelledby="agent-scheduled-heading" sx={{ mb: 3 }}>
      <Typography id="agent-scheduled-heading" variant="h3" component="h2">
        {SCHEDULED_HEADING}
      </Typography>
      <Typography component="p" variant="body2" sx={{ color: "text.secondary", mt: 0.25 }}>
        {SCHEDULED_INTRO}
      </Typography>
      <Stack spacing={1.5} sx={{ mt: 1.5 }}>
        {shown.map((p) => card(p))}
      </Stack>
      {ordered.length > shown.length && (
        <Button size="small" sx={{ mt: 1 }} onClick={() => setShowAll(true)}>
          Show all {ordered.length}
        </Button>
      )}
    </Box>
  );
}

/** What is approved and has not finished, in whichever state of the page: its own section, up to ten and then "Show all". */
function ApprovedSection({ pending, failed, card }: { pending: ProposalDto[]; failed: boolean; card: (p: ProposalDto) => ReactNode }) {
  const [showAll, setShowAll] = useState(false);
  const shown = showAll ? pending : pending.slice(0, APPROVED_SHOWN);
  if (pending.length === 0 && !failed) return null;
  return (
    <Box component="section" aria-labelledby="agent-approved-heading" sx={{ mb: 3 }}>
      <Typography id="agent-approved-heading" variant="h3" component="h2">
        Approved, not finished
      </Typography>
      <Typography component="p" variant="body2" sx={{ color: "text.secondary", mt: 0.25 }}>
        You approved these and they have not finished. You can withdraw one until its change starts.
      </Typography>
      {failed && (
        <Alert severity="warning" variant="outlined" role="status" sx={{ mt: 1.5 }}>
          Your approved changes didn't load, so some may be missing here. They are listed under{" "}
          <Link component={RouterLink} to="/activity?tab=proposals">
            Activity
          </Link>
          .
        </Alert>
      )}
      <Stack spacing={1.5} sx={{ mt: 1.5 }}>
        {shown.map((p) => card(p))}
      </Stack>
      {pending.length > shown.length && (
        <Button size="small" sx={{ mt: 1 }} onClick={() => setShowAll(true)}>
          Show all {pending.length}
        </Button>
      )}
    </Box>
  );
}

/**
 * The page before Home can be read: only what is pending, and what the admin just did to it. A
 * card opened by its link (back from Google's permission screen) waits for how it ends, and takes
 * focus, as it would on a finished scan.
 */
function PendingOnly({
  approved,
  decided,
  settings,
  jobId,
  openProposalId,
  planType,
  renewalDate,
  pollMs,
  onDecided,
}: {
  approved: Approved;
  decided: { ids: string[]; said: Said[] };
  settings: { actionsEnabled: boolean; canSuspend: boolean };
  jobId: string | null;
  openProposalId: string | null;
  planType: PlanType;
  renewalDate: string | null;
  pollMs: number;
  onDecided: (p: ProposalDto, decision: ProposalDecision, result?: ApproveResult) => void;
}) {
  const { billing } = useBilling();
  const locked = isLocked(billing);
  const all = approved.items.filter((p) => !decided.ids.includes(p.id));
  const pending = all.filter((p) => !waitsForDate(p));
  const scheduled = all.filter(waitsForDate);
  // The opened one first, so it is never behind "Show all".
  const ordered = [...pending.filter((p) => p.id === openProposalId), ...pending.filter((p) => p.id !== openProposalId)];
  const openedShown = all.some((p) => p.id === openProposalId);
  const focusedFor = useRef<string | null>(null);

  useEffect(() => {
    if (openProposalId === null || !openedShown || focusedFor.current === openProposalId) return;
    const el = document.getElementById(`proposal-${openProposalId}`);
    if (!el) return;
    focusedFor.current = openProposalId;
    el.scrollIntoView?.({ block: "center", behavior: "smooth" });
    el.focus({ preventScroll: true });
  }, [openProposalId, openedShown]);

  const card = (p: ProposalDto) => (
    <ProposalCard
      key={pendingKey(p)}
      proposal={p}
      resume={p.id === openProposalId}
      jobId={jobId ?? undefined}
      actionsEnabled={settings.actionsEnabled}
      locked={locked}
      planType={planType}
      renewalDate={renewalDate}
      canSuspend={settings.canSuspend}
      pollMs={pollMs}
      onDecided={(_id, decision, result) => onDecided(p, decision, result)}
    />
  );

  return (
    <>
      <SaidList said={decided.said} sx={{ mb: 2 }} />
      <ApprovedSection pending={ordered} failed={approved.failed} card={card} />
      <ScheduledSection scheduled={scheduled} first={openProposalId} card={card} />
    </>
  );
}

function Proposals({
  home,
  jobId,
  decided,
  kept,
  approved,
  openProposalId,
  planType,
  renewalDate,
  pollMs,
  onDecided,
  onApproving,
  onFinished,
}: {
  home: HomeDto;
  jobId: string | null;
  decided: { ids: string[]; said: Said[] };
  kept: ProposalDto[];
  approved: Approved;
  openProposalId: string | null;
  planType: PlanType;
  renewalDate: string | null;
  pollMs: number;
  onDecided: (p: ProposalDto, decision: ProposalDecision, result?: ApproveResult) => void;
  onApproving: (p: ProposalDto, active: boolean) => void;
  onFinished: () => void;
}) {
  const { billing } = useBilling();
  const locked = isLocked(billing);
  const approveAll = useApproveAll({
    available: home.actionsEnabled && home.openReleaseCount >= 2,
    currency: home.currency,
    planType,
    locked,
    pollMs,
    onFinished,
    renewalDate,
  });
  const onHome = openProposalId !== null && home.proposals.some((p) => p.id === openProposalId);
  const [linked, setLinked] = useState<{ id: string; state: LinkedProposal } | null>(null);
  const focusedFor = useRef<string | null>(null);

  // A proposal not among Home's top ones: read it by its id, once.
  useEffect(() => {
    if (openProposalId === null || onHome) return;
    let cancelled = false;
    fetchJson<ProposalDto>(`/api/v1/agent/proposals/${encodeURIComponent(openProposalId)}`).then((result) => {
      if (cancelled) return;
      const state: LinkedProposal =
        result.kind === "ok" && result.value ? linkedFrom(result.value, Date.now()) : result.kind === "notFound" ? { kind: "gone" } : { kind: "unread" };
      setLinked({ id: openProposalId, state });
    });
    return () => {
      cancelled = true;
    };
    // `onHome` is read once per id: a later refresh that drops the card must not trigger a lookup.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [openProposalId]);

  const linkedState = linked && linked.id === openProposalId ? linked.state : { kind: "idle" as const };
  const extra = linkedState.kind === "found" && !decided.ids.includes(linkedState.proposal.id) ? linkedState.proposal : null;
  const targetShown = onHome || extra !== null;

  useEffect(() => {
    if (openProposalId === null || !targetShown || focusedFor.current === openProposalId) return;
    const el = document.getElementById(`proposal-${openProposalId}`);
    if (!el) return;
    focusedFor.current = openProposalId;
    el.scrollIntoView?.({ block: "center", behavior: "smooth" });
    el.focus({ preventScroll: true });
  }, [openProposalId, targetShown]);

  // Review item 3: a proposal the approved read already has waiting for its date is listed under Scheduled only, even while Home's
  // own read still lists it as open, so no card (and no element id) is shown twice.
  const scheduledIds = new Set(approved.items.filter(waitsForDate).map((p) => p.id));
  const listed = home.proposals.filter((p) => !decided.ids.includes(p.id) && p.id !== extra?.id && !scheduledIds.has(p.id));
  const shown = [...listed, ...kept.filter((k) => !listed.some((p) => p.id === k.id) && k.id !== extra?.id && !scheduledIds.has(k.id))];
  // A card with a copy of its own already says all this, and holds a poll that must not be remounted.
  const waitingNow = approved.items.filter((p) => !decided.ids.includes(p.id) && !kept.some((k) => k.id === p.id) && p.id !== extra?.id);
  const pending = waitingNow.filter((p) => !waitsForDate(p));
  const scheduled = waitingNow.filter(waitsForDate);
  const total =
    home.releaseCount > 0 && home.releaseMonthlyMinor !== null && home.number
      ? figureText({
          monthlyMinor: home.releaseMonthlyMinor,
          currency: home.currency,
          realisable: planRealisable(home.number.planType),
          provenance: home.releaseEstimated ? "LIST_PRICE_ESTIMATE" : "ADMIN_DECLARED",
        })
      : null;
  // Ruling 197: add-on releases are on plans of their own, so the plan's total leaves them out and they are stated apart.
  const addOnCount = home.addOnReleaseCount ?? 0;
  const addOnTotal =
    addOnCount > 0 && home.addOnReleaseMonthlyMinor != null && home.number
      ? figureText({
          monthlyMinor: home.addOnReleaseMonthlyMinor,
          currency: home.currency,
          realisable: "UNKNOWN_PLAN",
          provenance: home.addOnReleaseEstimated ? "LIST_PRICE_ESTIMATE" : "ADMIN_DECLARED",
          addOn: true,
          addOnCount,
        })
      : null;
  const releaseLine = [
    total && `${home.releaseCount} ${home.releaseCount === 1 ? "release" : "releases"}, worth ${total}`,
    addOnTotal && `${addOnCount} add-on ${addOnCount === 1 ? "release" : "releases"}, worth ${addOnTotal}`,
  ]
    .filter(Boolean)
    .join("; ");
  const card = (p: ProposalDto, opened = false) => (
    <ProposalCard
      // Keyed on the hold for a pending card, since it opens on what it stands at: a new hold is a new reading.
      key={p.state === "APPROVED" ? pendingKey(p) : p.id}
      proposal={p}
      resume={opened}
      jobId={jobId ?? undefined}
      actionsEnabled={home.actionsEnabled}
      locked={locked}
      planType={planType}
      renewalDate={renewalDate}
      canSuspend={home.canSuspend}
      pollMs={pollMs}
      onDecided={(_id, decision, result) => onDecided(p, decision, result)}
      onApproving={(_id, active) => onApproving(p, active)}
    />
  );

  return (
    <>
    <ApprovedSection pending={pending} failed={approved.failed} card={card} />
    <ScheduledSection scheduled={scheduled} card={card} />
    <Box component="section" aria-labelledby="agent-proposals-heading" sx={{ mb: 3 }}>
      <Stack direction="row" spacing={2} sx={{ alignItems: "baseline", justifyContent: "space-between", flexWrap: "wrap" }}>
        <Typography id="agent-proposals-heading" variant="h3" component="h2">
          What I propose
        </Typography>
        <Stack direction="row" spacing={2} sx={{ alignItems: "center" }}>
          {approveAll.button}
          {home.proposalCount > listed.length + (extra ? 1 : 0) && (
            <Link component={RouterLink} to="/activity?tab=proposals" variant="body2">
              See all {home.proposalCount}
            </Link>
          )}
        </Stack>
      </Stack>
      {approveAll.notices}
      {releaseLine && (
        <Typography component="p" variant="body2" sx={{ mt: 0.5, fontWeight: 500 }}>
          {releaseLine}
        </Typography>
      )}
      {(shown.length > 0 || extra) && (
        <Typography component="p" variant="body2" sx={{ color: "text.secondary", mt: 0.25 }}>
          Nothing changes in your domain until you approve it.
        </Typography>
      )}
      <SaidList said={decided.said} sx={{ mt: 1.5 }} />
      {linkedState.kind === "ended" && <EndedLink proposal={linkedState.proposal} />}
      {linkedState.kind === "gone" && (
        <Alert severity="info" variant="outlined" sx={{ mt: 1.5 }}>
          That proposal is no longer open: it was decided, snoozed or has expired.
        </Alert>
      )}
      {linkedState.kind === "unread" && (
        <Alert severity="warning" variant="outlined" role="status" sx={{ mt: 1.5 }}>
          That proposal didn't load. Reload the page, or look for it under Activity.
        </Alert>
      )}
      <Stack spacing={1.5} sx={{ mt: 1.5 }}>
        {extra && (
          <Box>
            <Typography component="p" variant="body2" sx={{ fontWeight: 600, mb: 0.75 }}>
              The proposal you opened:
            </Typography>
            {card(extra, extra.state === "APPROVED")}
          </Box>
        )}
        {shown.map((p) => card(p))}
        {shown.length === 0 && !extra && (
          <Typography component="p" sx={{ color: "text.secondary" }}>
            Nothing to propose right now.
          </Typography>
        )}
      </Stack>
    </Box>
    </>
  );
}

/** A linked proposal that has run: what came of it, since no card can say so any more. */
function EndedLink({ proposal }: { proposal: ProposalDto }) {
  const result = proposalResult(proposal);
  const link = approveResultLink(result, null);
  return (
    <Alert
      severity={approveSeverity(result)}
      variant="outlined"
      role="status"
      sx={{ mt: 1.5 }}
      action={
        link ? (
          <Button color="inherit" size="small" href={link.href}>
            {link.label}
          </Button>
        ) : undefined
      }
    >
      {proposal.primaryEmail && (
        <Box component="span" sx={{ display: "block", fontWeight: 600, overflowWrap: "anywhere" }}>
          {proposal.primaryEmail}
        </Box>
      )}
      {approveResultText(result, proposal.kind)}
    </Alert>
  );
}
