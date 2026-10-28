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
import {
  Alert,
  Box,
  Button,
  Card,
  Chip,
  FormControlLabel,
  Link,
  Skeleton,
  Stack,
  Switch,
  Typography,
} from "@mui/material";
import { useEffect, useRef, useState } from "react";
import { Link as RouterLink } from "react-router";
import { fetchJson } from "../api/client";
import type {
  ChangeLineDto,
  Currency,
  FindingKind,
  HomeDto,
  ProposalDecision,
  ProposalDto,
  RoutineDto,
  ScanStatus,
  WatchLineDto,
} from "../api/types";
import { formatLongDate } from "../format/date";
import { formatMoney } from "../format/money";
import { useBilling } from "../hooks/useBilling";
import { isLocked, PAID_PLAN_NAME } from "../lib/billing";
import {
  changeHref,
  changeLabel,
  figureText,
  findingCountLabel,
  findingHref,
  nextRunText,
  planRealisable,
  watchHref,
  watchLabel,
} from "../lib/agent";
import { PaidButton } from "./PaidFeature";
import ProposalCard from "./ProposalCard";

export interface AgentPanelProps {
  /** The scan the dashboard shows; Home speaks from it. */
  jobId: string | null;
  status: ScanStatus | null;
  /** `?proposal=`: the card to bring into view, e.g. from an email's link. */
  openProposalId?: string | null;
}

type View = { kind: "ok"; home: HomeDto } | { kind: "off" } | { kind: "error" };

/** The order finding chips appear in: money first, then hygiene, then the roster's movements. */
const FINDING_ORDER: FindingKind[] = [
  "DORMANT_SEAT",
  "SUSPENDED_STILL_LICENSED",
  "NEVER_USED_LICENCE",
  "AT_RISK_BEFORE_RENEWAL",
  "UNUSED_AI_ADDON",
  "UNASSIGNED_SEAT",
  "SHARED_MAILBOX_ON_PAID_SEAT",
  "EDITION_OVERSIZED",
  "MAIL_FORWARDED_OUTSIDE",
  "NO_2SV",
  "ADMIN_ROLE",
  "THIRD_PARTY_APP",
  "NEW_USER",
  "USER_GONE",
];

const DECIDED_TEXT: Record<ProposalDecision, string> = {
  APPROVE: "Approved.",
  DECLINE: "Declined. I'll keep that in mind.",
  SNOOZE: "Snoozed for 7 days.",
  DONE: "Marked as done. The next scan will check it.",
};

/** The page size `/proposals` allows at most: enough to find one proposal by its link. */
const LOOKUP_SIZE = 200;

const amount = (minor: number, currency: Currency) => `${formatMoney({ minorUnits: minor, currency })} ${currency} a month`;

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
      <Lines home={home} />
      <FindingChips counts={home.findingCounts} />
      <BriefingSwitch routine={home.routines.find((r) => r.kind === "WEEKLY_BRIEFING") ?? null} />
    </Box>
  );
}

/** The agent's opening paragraph, what wrote it, the scan it speaks from, and the idle figure. */
function Lead({ home }: { home: HomeDto }) {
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
  const chip = [seats, figure].filter(Boolean).join(" · ");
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
            Weekly rescans are paused; run a scan to refresh.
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
    <ProposalCard key={p.id} proposal={p} jobId={jobId ?? undefined} actionsEnabled={home.actionsEnabled} locked={locked} onDecided={onDecided} />
  );

  return (
    <Box component="section" aria-labelledby="agent-proposals-heading" sx={{ mb: 3 }}>
      <Stack direction="row" spacing={2} sx={{ alignItems: "baseline", justifyContent: "space-between", flexWrap: "wrap" }}>
        <Typography id="agent-proposals-heading" variant="h3" component="h2">
          What I propose
        </Typography>
        {home.proposalCount > shown.length + (extra ? 1 : 0) && (
          <Link component={RouterLink} to="/people" variant="body2">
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
        <Alert severity="success" variant="outlined" role="status" sx={{ mt: 1.5 }}>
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

function lineFigure(l: ChangeLineDto | WatchLineDto): string {
  if (l.monthlyMinor === null || l.currency === null) return "";
  return ` — ${amount(l.monthlyMinor, l.currency)}${l.estimated ? " (estimate)" : ""}`;
}

function LineList({ id, title, items }: { id: string; title: string; items: Array<{ key: string; text: string; href: string | null }> }) {
  if (items.length === 0) return null;
  return (
    <Box component="section" aria-labelledby={id} sx={{ mb: 2.5 }}>
      <Typography id={id} variant="h4" component="h2" sx={{ mb: 0.75 }}>
        {title}
      </Typography>
      <Box component="ul" sx={{ m: 0, pl: 2.5, "& li": { mb: 0.5 } }}>
        {items.map((item) => (
          <Typography key={item.key} component="li" variant="body2">
            {item.href ? (
              <Link component={RouterLink} to={item.href}>
                {item.text}
              </Link>
            ) : (
              item.text
            )}
          </Typography>
        ))}
      </Box>
    </Box>
  );
}

function Lines({ home }: { home: HomeDto }) {
  const changes = home.changes.map((c) => ({ key: c.kind, text: changeLabel(c.kind, c.count) + lineFigure(c), href: changeHref(c.kind) }));
  const watch = home.watch.map((w) => ({
    key: w.kind,
    text:
      watchLabel(w.kind, w.count) +
      lineFigure(w) +
      (w.daysToRenewal !== null ? `${w.monthlyMinor !== null ? "," : " —"} renewal in ${w.daysToRenewal} ${w.daysToRenewal === 1 ? "day" : "days"}` : ""),
    href: watchHref(w.kind),
  }));
  if (changes.length === 0 && watch.length === 0) return null;
  return (
    <Box sx={{ display: "grid", gap: { md: 3 }, gridTemplateColumns: { xs: "1fr", md: "1fr 1fr" } }}>
      <LineList id="agent-changes-heading" title="What changed" items={changes} />
      <LineList id="agent-watch-heading" title="Worth watching" items={watch} />
    </Box>
  );
}

function FindingChips({ counts }: { counts: HomeDto["findingCounts"] }) {
  const kinds = FINDING_ORDER.filter((k) => (counts[k] ?? 0) > 0);
  if (kinds.length === 0) return null;
  return (
    <Box component="section" aria-labelledby="agent-findings-heading" sx={{ mb: 2.5 }}>
      <Typography id="agent-findings-heading" variant="h4" component="h2" sx={{ mb: 0.75 }}>
        Open findings
      </Typography>
      <Stack direction="row" spacing={0.75} useFlexGap sx={{ flexWrap: "wrap" }}>
        {kinds.map((k) => {
          const label = findingCountLabel(k, counts[k]!);
          const href = findingHref(k);
          return href ? (
            <Chip key={k} size="small" variant="outlined" clickable component={RouterLink} to={href} label={label} />
          ) : (
            <Chip key={k} size="small" variant="outlined" label={label} />
          );
        })}
      </Stack>
    </Box>
  );
}

/** Why switching the briefing failed, in words the admin can act on. */
function switchFailureText(status: number, reason: string | undefined): string {
  if (status === 402) return `The weekly briefing is part of ${PAID_PLAN_NAME}.`;
  if (reason === "SIGN_IN_AGAIN") return "Sign in again to turn this on: we need to know where to send it.";
  return "That didn't save. Try again in a minute.";
}

/** The weekly briefing, on or off, inline. Switching on is paid; switching off never is. */
function BriefingSwitch({ routine: initial }: { routine: RoutineDto | null }) {
  const { billing, refresh } = useBilling();
  const locked = isLocked(billing);
  const [routine, setRoutine] = useState(initial);
  const [saving, setSaving] = useState(false);
  const [failure, setFailure] = useState<string | null>(null);
  if (!routine) return null;

  async function toggle(enabled: boolean) {
    setSaving(true);
    setFailure(null);
    const result = await fetchJson<RoutineDto>(`/api/v1/agent/routines/${routine!.kind}`, {
      method: "PUT",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ enabled }),
    });
    setSaving(false);
    if (result.kind === "ok" && result.value) {
      setRoutine(result.value);
      return;
    }
    if (result.kind === "error" && result.status === 402) void refresh();
    setFailure(result.kind === "error" ? switchFailureText(result.status, result.reason) : switchFailureText(0, undefined));
  }

  const when = routine.enabled ? nextRunText(routine) : null;
  const to = routine.recipient ? `, to ${routine.recipient}` : "";
  const unavailable = !routine.available && routine.unavailableReason !== "PAID_FEATURE";

  return (
    <Card variant="outlined" component="section" aria-label="Weekly briefing" sx={{ p: { xs: 1.5, md: 2 }, mb: 1 }}>
      <Stack direction={{ xs: "column", sm: "row" }} spacing={1} sx={{ alignItems: { sm: "center" }, justifyContent: "space-between" }}>
        <Box>
          {locked && !routine.enabled ? (
            <Typography component="p" sx={{ fontWeight: 600 }}>
              Weekly briefing
            </Typography>
          ) : (
            <FormControlLabel
              sx={{ m: 0 }}
              control={
                <Switch
                  checked={routine.enabled}
                  disabled={saving || (unavailable && !routine.enabled)}
                  onChange={(e) => void toggle(e.target.checked)}
                  slotProps={{ input: { role: "switch" } }}
                />
              }
              label={<Typography sx={{ fontWeight: 600 }}>Weekly briefing</Typography>}
            />
          )}
          <Typography component="p" variant="body2" sx={{ color: "text.secondary" }}>
            {when ? `${when}${to}` : "One email a week: the number, what changed and what I propose."}
          </Typography>
        </Box>
        {locked && !routine.enabled && <PaidButton label="Turn on" variant="outlined" size="small" />}
      </Stack>
      {failure && (
        <Alert severity={failure.startsWith("The weekly") ? "info" : "error"} variant="outlined" sx={{ mt: 1 }} role="alert">
          {failure}
        </Alert>
      )}
    </Card>
  );
}
