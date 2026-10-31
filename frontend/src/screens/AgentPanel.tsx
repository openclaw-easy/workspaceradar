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
import type { HomeDto, ProposalDecision, ProposalDto, ScanStatus } from "../api/types";
import { formatLongDate } from "../format/date";
import { useBilling } from "../hooks/useBilling";
import { isLocked } from "../lib/billing";
import { DECIDED_TEXT, figureText, planRealisable } from "../lib/agent";
import { AgentLines, FindingChips } from "./AgentLines";
import BriefingSwitch from "./BriefingSwitch";
import ProposalCard from "./ProposalCard";

export interface AgentPanelProps {
  /** The scan the dashboard shows; Home speaks from it. */
  jobId: string | null;
  status: ScanStatus | null;
  /** `?proposal=`: the card to bring into view, e.g. from an email's link. */
  openProposalId?: string | null;
}

type View = { kind: "ok"; home: HomeDto } | { kind: "off" } | { kind: "error" };

/** The page size `/proposals` allows at most: enough to find one proposal by its link. */
const LOOKUP_SIZE = 200;

export default function AgentPanel({ jobId, status, openProposalId = null }: AgentPanelProps) {
  const ready = jobId !== null && (status === "COMPLETE" || status === "PARTIAL");
  // Keyed by the job it was loaded for, so a new scan reads as loading during render.
  const [loaded, setLoaded] = useState<{ jobId: string; view: View } | null>(null);
  const [attempt, setAttempt] = useState(0);
  const [decided, setDecided] = useState<{ ids: string[]; last: ProposalDecision | null }>({ ids: [], last: null });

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
  const onDecided = (id: string, decision: ProposalDecision) => {
    setDecided((d) => ({ ids: [...d.ids, id], last: decision }));
    setAttempt((n) => n + 1);
  };

  return (
    <Box component="section" aria-label={`What ${home.agentName} found`} sx={{ mb: 3 }}>
      <Lead home={home} />
      <Proposals home={home} jobId={jobId} decided={decided} openProposalId={openProposalId} onDecided={onDecided} />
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
        {chip && <Chip size="small" color="primary" label={chip} sx={{ fontWeight: 600 }} />}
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
  openProposalId,
  onDecided,
}: {
  home: HomeDto;
  jobId: string | null;
  decided: { ids: string[]; last: ProposalDecision | null };
  openProposalId: string | null;
  onDecided: (id: string, decision: ProposalDecision) => void;
}) {
  const { billing } = useBilling();
  const locked = isLocked(billing);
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

  const shown = home.proposals.filter((p) => !decided.ids.includes(p.id) && p.id !== extra?.id);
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
      planType={home.number?.planType ?? "UNKNOWN"}
      renewalDate={home.number?.renewalDate ?? null}
      canSuspend={home.canSuspend}
      onDecided={onDecided}
    />
  );

  return (
    <Box component="section" aria-labelledby="agent-proposals-heading" sx={{ mb: 3 }}>
      <Stack direction="row" spacing={2} sx={{ alignItems: "baseline", justifyContent: "space-between", flexWrap: "wrap" }}>
        <Typography id="agent-proposals-heading" variant="h3" component="h2">
          What I propose
        </Typography>
        {home.proposalCount > shown.length + (extra ? 1 : 0) && (
          <Link component={RouterLink} to="/activity?tab=proposals" variant="body2">
            See all {home.proposalCount}
          </Link>
        )}
      </Stack>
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
        <Alert ref={statusRef} tabIndex={-1} severity="success" variant="outlined" role="status" sx={{ mt: 1.5, outline: "none" }}>
          {DECIDED_TEXT[decided.last]}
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
