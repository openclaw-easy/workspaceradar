/**
 * The agent's part of Home (agent spec §5.2): what it would say about the scan the dashboard
 * shows, what it proposes, what changed, what is worth watching, and the weekly briefing switch.
 * It loads on its own, once the scan has finished, so the dashboard never waits for it.
 *
 * Every count and figure here is a DTO field (Rule 9). The lead's text is shown as written,
 * since the model may have written it, and nothing is read back out of it: the chip beside it
 * is `HomeDto.number`, the card figures are the proposals' own, and the release total is
 * `releaseMonthlyMinor`. A figure says when the plan lets the admin have it (CLAUDE.md §6 risk 1)
 * and whether it rests on a list price (Rule 3).
 *
 * A 404 means the agent is off on the server (`AgentApiGuard`), so the panel renders nothing and
 * the dashboard is what it always was.
 */
import ScheduleRoundedIcon from "@mui/icons-material/ScheduleRounded";
import { Alert, Box, Button, Card, Chip, Link, Skeleton, Stack, Typography } from "@mui/material";
import { useEffect, useRef, useState } from "react";
import { Link as RouterLink } from "react-router";
import { fetchJson } from "../api/client";
import type { HomeDto, PlanType, ProposalDecision, ProposalDto, ScanStatus } from "../api/types";
import { formatLongDate } from "../format/date";
import { useBilling } from "../hooks/useBilling";
import { useGrantNotice } from "../hooks/useGrantNotice";
import { type ApproveResult, approveResultLink, approveResultText, approveSeverity } from "../lib/actions";
import { isLocked } from "../lib/billing";
import { DECIDED_TEXT, figureText, planRealisable } from "../lib/agent";
import { wrappingChip } from "../styles/wrappingChip";
import { AgentLines, FindingChips } from "./AgentLines";
import { useApproveAll } from "./ApproveAll";
import BriefingSwitch from "./BriefingSwitch";
import ProposalCard from "./ProposalCard";
import RecentActions from "./RecentActions";

export interface AgentPanelProps {
  /** The scan the dashboard shows; Home speaks from it. */
  jobId: string | null;
  status: ScanStatus | null;
  /** `?proposal=`: the card to bring into view, e.g. from an email's link. */
  openProposalId?: string | null;
  /** The plan the admin declared (`SessionDto`): the approve dialogs say what a release does to the bill on it. */
  planType: PlanType;
  renewalDate: string | null;
  /** How often to ask whether Google has answered an approval, in ms. */
  pollMs?: number;
}

/** What the admin reads after answering a proposal, how it is flagged, and the one thing to do about it. */
type Said = { text: string; severity: "success" | "warning" | "error" | "info"; link?: { href: string; label: string } | null };

type View = { kind: "ok"; home: HomeDto } | { kind: "off" } | { kind: "error" };

/** The page size `/proposals` allows at most: enough to find one proposal by its link. */
const LOOKUP_SIZE = 200;

export default function AgentPanel({ jobId, status, openProposalId = null, planType, renewalDate, pollMs = 2000 }: AgentPanelProps) {
  const ready = jobId !== null && (status === "COMPLETE" || status === "PARTIAL");
  // Keyed by the job it was loaded for, so a new scan reads as loading during render.
  const [loaded, setLoaded] = useState<{ jobId: string; view: View } | null>(null);
  const [attempt, setAttempt] = useState(0);
  const [decided, setDecided] = useState<{ ids: string[]; last: Said | null }>({ ids: [], last: null });
  // Cards Home no longer lists but that still have something to say, from a copy of their
  // proposal: one being approved (no longer open, so a refresh drops it, while it waits for
  // Google), and one held (the permission, the rate limit, a stale scan), whose card says why and
  // carries the button that fixes it.
  const [kept, setKept] = useState<ProposalDto[]>([]);
  const grantNotice = useGrantNotice();

  useEffect(() => {
    if (!ready || jobId === null) return;
    let cancelled = false;
    fetchJson<HomeDto>(`/api/v1/agent/home?jobId=${encodeURIComponent(jobId)}`).then((result) => {
      if (cancelled) return;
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

  if (!ready) return null;
  if (!loaded || loaded.jobId !== jobId) {
    return <Skeleton variant="rounded" height={180} sx={{ mb: 2.5 }} aria-label="Loading what your agent found" />;
  }
  const view = loaded.view;
  if (view.kind === "off") return null;
  if (view.kind === "error") {
    return (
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
    );
  }

  const home = view.home;
  const refresh = () => setAttempt((n) => n + 1);
  const keep = (p: ProposalDto) => setKept((k) => (k.some((x) => x.id === p.id) ? k : [...k, p]));
  const release = (id: string) => setKept((k) => k.filter((x) => x.id !== id));
  const onApproving = (p: ProposalDto, active: boolean) => (active ? keep(p) : release(p.id));
  const onDecided = (p: ProposalDto, decision: ProposalDecision, result?: ApproveResult) => {
    refresh();
    if (decision === "APPROVE" && result && result.holdReason !== null) {
      keep(p);
      return;
    }
    release(p.id);
    // A result that is not a hold never needs the grant link (that is a hold), so only "Reconnect" can come of it.
    const said: Said =
      decision === "APPROVE" && result
        ? { text: approveResultText(result, p.kind), severity: approveSeverity(result), link: approveResultLink(result, null) }
        : { text: DECIDED_TEXT[decision], severity: "success" };
    setDecided((d) => ({ ids: [...d.ids, p.id], last: said }));
  };

  return (
    <Box component="section" aria-label={`What ${home.agentName} found`} sx={{ mb: 3 }}>
      {grantNotice && (
        <Alert severity={grantNotice.severity} variant="outlined" role="status" sx={{ mb: 2 }}>
          {grantNotice.text}
        </Alert>
      )}
      <Lead home={home} />
      <Proposals
        home={home}
        jobId={jobId}
        decided={decided}
        kept={kept}
        openProposalId={openProposalId}
        planType={planType}
        renewalDate={renewalDate}
        pollMs={pollMs}
        onDecided={onDecided}
        onApproving={onApproving}
        onFinished={refresh}
      />
      {home.recentActions.length > 0 && <RecentActions actions={home.recentActions} onUndone={refresh} pollMs={pollMs} />}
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
  if (!home.lead && !chip && !home.scanOn && !home.stale) return null;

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
        {chip && <Chip size="small" color="primary" label={chip} sx={{ ...wrappingChip, fontWeight: 600 }} />}
        {home.lead && (
          <Chip size="small" variant="outlined" label={home.lead.writtenBy === "AI" ? "Written by AI" : "Summary"} />
        )}
        {home.scanOn && (
          <Typography component="span" variant="caption" sx={{ color: "text.secondary" }}>
            From the scan of {formatLongDate(home.scanOn)}
          </Typography>
        )}
      </Stack>
      {home.lead?.writtenBy === "AI" && (
        <Typography component="p" variant="caption" sx={{ color: "text.secondary", mt: 0.75 }}>
          The words are AI's; every figure is counted from your scan.
        </Typography>
      )}
      {home.stale && (
        <Stack direction="row" spacing={0.75} sx={{ mt: 1, alignItems: "center", color: "warning.main" }}>
          <ScheduleRoundedIcon fontSize="small" aria-hidden />
          <Typography component="p" variant="body2" sx={{ color: "inherit", fontWeight: 500 }}>
            {staleText}
          </Typography>
        </Stack>
      )}
    </Card>
  );
}

type LinkedProposal = { kind: "idle" } | { kind: "found"; proposal: ProposalDto } | { kind: "gone" };

function Proposals({
  home,
  jobId,
  decided,
  kept,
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
  decided: { ids: string[]; last: Said | null };
  kept: ProposalDto[];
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
    available: home.actionsEnabled && home.releaseCount >= 2,
    currency: home.currency,
    planType,
    locked,
    pollMs,
    onFinished,
  });
  const onHome = openProposalId !== null && home.proposals.some((p) => p.id === openProposalId);
  const [linked, setLinked] = useState<{ id: string; state: LinkedProposal } | null>(null);
  const focusedFor = useRef<string | null>(null);
  const statusRef = useRef<HTMLDivElement>(null);

  // The card that had focus is gone once answered: focus moves to what happened, not to <body>.
  useEffect(() => {
    if (decided.ids.length > 0) statusRef.current?.focus();
  }, [decided.ids.length]);

  // A proposal not among Home's top ones: look it up among every open proposal, once.
  useEffect(() => {
    if (openProposalId === null || onHome) return;
    let cancelled = false;
    fetchJson<ProposalDto[]>(`/api/v1/agent/proposals?state=PROPOSED&size=${LOOKUP_SIZE}`).then((result) => {
      if (cancelled) return;
      const found = result.kind === "ok" ? result.value.find((p) => p.id === openProposalId) : undefined;
      setLinked({ id: openProposalId, state: found ? { kind: "found", proposal: found } : { kind: "gone" } });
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

  const listed = home.proposals.filter((p) => !decided.ids.includes(p.id) && p.id !== extra?.id);
  const shown = [...listed, ...kept.filter((k) => !listed.some((p) => p.id === k.id) && k.id !== extra?.id)];
  const total =
    home.releaseCount > 0 && home.releaseMonthlyMinor !== null && home.number
      ? figureText({
          monthlyMinor: home.releaseMonthlyMinor,
          currency: home.currency,
          realisable: planRealisable(home.number.planType),
          provenance: home.releaseEstimated ? "LIST_PRICE_ESTIMATE" : "ADMIN_DECLARED",
        })
      : null;
  const card = (p: ProposalDto) => (
    <ProposalCard
      key={p.id}
      proposal={p}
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
      {total && (
        <Typography component="p" variant="body2" sx={{ mt: 0.5, fontWeight: 500 }}>
          {home.releaseCount} {home.releaseCount === 1 ? "release" : "releases"}, worth {total}
        </Typography>
      )}
      {(shown.length > 0 || extra) && (
        <Typography component="p" variant="body2" sx={{ color: "text.secondary", mt: 0.25 }}>
          Nothing changes in your domain until you approve it.
        </Typography>
      )}
      {decided.last && (
        <Alert
          ref={statusRef}
          tabIndex={-1}
          severity={decided.last.severity}
          variant="outlined"
          role="status"
          sx={{ mt: 1.5, outline: "none" }}
          action={
            decided.last.link ? (
              <Button color="inherit" size="small" href={decided.last.link.href}>
                {decided.last.link.label}
              </Button>
            ) : undefined
          }
        >
          {decided.last.text}
        </Alert>
      )}
      {linkedState.kind === "gone" && (
        <Alert severity="info" variant="outlined" sx={{ mt: 1.5 }}>
          That proposal is no longer open: it was decided, snoozed or has expired.
        </Alert>
      )}
      <Stack spacing={1.5} sx={{ mt: 1.5 }}>
        {extra && (
          <Box>
            <Typography component="p" variant="body2" sx={{ fontWeight: 600, mb: 0.75 }}>
              The proposal you opened:
            </Typography>
            {card(extra)}
          </Box>
        )}
        {shown.map(card)}
        {shown.length === 0 && !extra && (
          <Typography component="p" sx={{ color: "text.secondary" }}>
            Nothing to propose right now.
          </Typography>
        )}
      </Stack>
    </Box>
  );
}
