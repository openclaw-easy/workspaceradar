/**
 * Dashboard -- the screen an authenticated admin lands on (Task 22, batch-3 plan). Orchestrates
 * three things: the scan poller (`useScanPoll`), the one-shot savings fetch once dormancy
 * completes, and the two-stage paint that hands both to `Reconciliation`.
 *
 * Zero-friction onboarding (CLAUDE.md rule 4) means there is no separate "start scan" click: if
 * no `jobId` is supplied, this component starts one itself on mount. `jobId` is still a prop so
 * tests -- and any future caller that already knows a job id (e.g. a resumed session) -- can
 * drive the poller directly without depending on the creation call too.
 *
 * State-copy source: Task 22 brief's "Copy for the states" table. The `FAILED` line is the one
 * that matters most -- "we stopped rather than guess" is the product's whole thesis in one
 * sentence, and it is used verbatim, never softened. No branch below can reach a money figure
 * while `FAILED`: `Reconciliation` is simply not rendered on that path.
 *
 * Fix round (Task 22, finding 2): the poller can report states this component previously did
 * not handle at all -- every one of them left the screen silently stuck rather than explaining
 * itself, which is the same "never a zero figure" discipline applied to "never a silent hang":
 *  - `poll.error === "timeout"` must be checked BEFORE the "still loading" branch below it, not
 *    after -- if every poll fails transiently for the full ten minutes, `status` never leaves
 *    `null`, and a check ordered the other way around never reaches the timeout copy at all.
 *  - `poll.error === "unauthenticated"` (the session expired mid-poll) gets its own branch with
 *    a way back in, rather than leaving the last-rendered copy on screen forever.
 *  - A failed savings fetch (`savingsError`) gets its own branch too, rather than silently
 *    rendering a reconciliation with only the committed-spend row and no explanation.
 *  - `poll.error === "notFound"` (re-review of the fix round): terminal in the hook, so it too
 *    needs its own branch rather than falling through to the loading copy.
 *  - A 401 on the savings fetch is the same expired session the poller can report, so it gets
 *    the same reconnect prompt rather than the generic "couldn't load its figures", which told
 *    the admin to reload a page that would only fail the same way.
 *
 * Pre-launch audit: three failure states told the admin what to do and gave them nothing to do
 * it with. `AUTH_FAILED` now carries the Connect link; an abandoned scan and the client-side
 * timeout carry "Start a new scan", which sends `force: true` so the button means what it says
 * (a plain start may hand back an earlier scan from the reuse window) and then follows whatever
 * job the server names -- including the same stuck job, when it answers that one is still
 * running, which is why the poll is asked again rather than only re-targeted.
 */
import { useEffect, useRef, useState } from "react";
import { fetchJson, startScan, type StartScanOutcome } from "../api/client";
import { SignInAgainAlert } from "./SignInAgain";
import type { Currency, SavingsDto, ScanStatus } from "../api/types";
import { useBilling } from "../hooks/useBilling";
import { usePrefersReducedMotion } from "../hooks/usePrefersReducedMotion";
import { type UseScanPollResult, useScanPoll } from "../hooks/useScanPoll";
import { freeScanUsedText, isLocked, nextFreeScanText } from "../lib/billing";
import { scanLimitNotice } from "../lib/copy";
import BillingNoticeBanner from "./BillingNoticeBanner";
import BankedSavingsCard from "./BankedSavingsCard";
import BriefCard from "./BriefCard";
import Reconciliation from "./Reconciliation";
import RenewalPlan from "./RenewalPlan";
import SavingsHero from "./SavingsHero";
import UnassignedSeatsCard from "./UnassignedSeatsCard";
import EditionFitCard from "./EditionFitCard";
import SharedMailboxCard from "./SharedMailboxCard";
import { Alert, Box, Button, LinearProgress, Stack, Typography } from "@mui/material";
import type { ReactNode } from "react";

export interface DashboardProps {
  jobId?: string;
  /** The tenant's own currency (`SessionDto.currency`) -- see `Reconciliation`'s doc comment for
   *  why this is threaded all the way down rather than assumed. */
  sessionCurrency: Currency;
  /** Threaded straight through to `Reconciliation.onDeclarePlan` -- `App` binds it to its own
   *  `view` switch, since there is no router to give the invitation a URL. Optional, so a
   *  caller rendering `Dashboard` on its own gets no invitation rather than a dead one. */
  onDeclarePlan?: () => void;
  /** Threaded straight through to `Reconciliation.onShowMissedSeats`. */
  onShowMissedSeats?: () => void;
  /** Threaded straight through to `BriefCard`'s action links -- `App` binds it to its own `view`
   *  switch, since there is no router to give a brief action a URL. */
  onOpenLink?: (view: string, seatsFilter: string | null) => void;
  /** Opens the History screen from the "Saved with WorkspaceRadar" card. */
  onOpenHistory?: () => void;
  /**
   * The caller's own poll of `jobId`, when it already runs one (`App` does, for the other
   * screens). Given, Dashboard uses it and starts no second poller for the same job (audit B26);
   * absent, Dashboard polls for itself, so it still works rendered on its own.
   */
  poll?: UseScanPollResult;
  /**
   * Called with the job "Start a new scan" leads to, by the caller that owns `jobId` and `poll`
   * (`App`), which must then follow it and poll it again -- even when it is the same id. Absent,
   * Dashboard follows the new job with a poll of its own.
   */
  onScanStarted?: (jobId: string) => void;
  /**
   * Rendered first in every state of this screen, above the savings figure or whatever stands in
   * for it: Home's agent panel, because a pending change to the domain (Rule 8) does not wait for
   * a scan to finish. A function is given the job and status this screen is actually showing,
   * which can differ from the caller's when Dashboard polls or restarts a scan on its own.
   */
  agent?: ReactNode | ((scan: { jobId: string | null; status: ScanStatus | null }) => ReactNode);
  /** The page heading, in every state; Home passes the agent's name. */
  heading?: string;
  /** The small line above the heading. */
  overline?: string;
  /** The action brief card; Home hides it when the agent's lead takes its place. */
  showBrief?: boolean;
  /** Rendered directly under the savings figure: Home's profile card. */
  belowNumber?: ReactNode;
}

type CreationFailure = Exclude<StartScanOutcome, { kind: "started" }>;
type RestartState = { kind: "idle" } | { kind: "starting" } | CreationFailure;

function Dashboard({
  jobId: jobIdProp,
  sessionCurrency,
  onDeclarePlan,
  onShowMissedSeats,
  onOpenLink,
  onOpenHistory,
  poll: pollProp,
  onScanStarted,
  agent,
  heading = "Licence savings",
  overline = "Dashboard",
  showBrief = true,
  belowNumber,
}: DashboardProps) {
  const [ownJobId, setOwnJobId] = useState<string | null>(null);
  const [creationFailure, setCreationFailure] = useState<CreationFailure | null>(null);
  // A scan this screen started itself from a failure state, when no caller took it over.
  const [restartedJobId, setRestartedJobId] = useState<string | null>(null);
  const [ownRefresh, setOwnRefresh] = useState(0);
  const [restart, setRestart] = useState<RestartState>({ kind: "idle" });
  const jobId = restartedJobId ?? jobIdProp ?? ownJobId;
  const { billing, openPlan } = useBilling();
  const locked = isLocked(billing);

  useEffect(() => {
    if (jobIdProp !== undefined) return;
    let cancelled = false;

    startScan({}).then((outcome) => {
      if (cancelled) return;
      if (outcome.kind === "started") {
        setOwnJobId(outcome.jobId);
      } else if (outcome.kind === "freeScanUsed" && outcome.latestJobId) {
        // Billing: the free scan of the last 30 days is used; show the latest scan, not an error.
        setOwnJobId(outcome.latestJobId);
      } else {
        setCreationFailure(outcome);
      }
    });

    return () => {
      cancelled = true;
    };
  }, [jobIdProp]);

  const pollOwnedHere = !pollProp || restartedJobId !== null;
  const ownPoll = useScanPoll(pollOwnedHere ? jobId : null, ownRefresh);
  const poll = pollProp && !pollOwnedHere ? pollProp : ownPoll;
  const status = poll.data?.status ?? null;
  const frame = { heading, overline, agent: typeof agent === "function" ? agent({ jobId, status }) : agent };

  async function startNewScan() {
    setRestart({ kind: "starting" });
    const outcome = await startScan({ force: true });
    if (outcome.kind !== "started") {
      setRestart(outcome);
      return;
    }
    setRestart({ kind: "idle" });
    if (onScanStarted) {
      onScanStarted(outcome.jobId);
    } else {
      setRestartedJobId(outcome.jobId);
      setOwnRefresh((n) => n + 1);
    }
  }

  const newScanAction = (
    <Button color="inherit" size="small" onClick={startNewScan} disabled={restart.kind === "starting"}>
      Start a new scan
    </Button>
  );

  const [savings, setSavings] = useState<SavingsDto | null>(null);
  const [savingsError, setSavingsError] = useState<"unauthenticated" | "error" | null>(null);
  const savingsFetchedForJob = useRef<string | null>(null);

  useEffect(() => {
    if (jobId === null || status === null) return;
    if (status !== "COMPLETE" && status !== "PARTIAL") return;
    if (savingsFetchedForJob.current === jobId) return;
    savingsFetchedForJob.current = jobId;

    fetchJson<SavingsDto>(`/api/v1/scans/${jobId}/savings`).then((result) => {
      if (result.kind === "ok") {
        setSavings(result.value);
      } else {
        setSavingsError(result.kind === "unauthenticated" ? "unauthenticated" : "error");
      }
    });
  }, [jobId, status]);

  const prefersReducedMotion = usePrefersReducedMotion();

  if (creationFailure) {
    return (
      <DashboardFrame {...frame}>
        {creationFailure.kind === "signInAgain" ? <SignInAgainAlert /> : <Alert severity="error" variant="outlined">
          {creationFailure.kind === "rateLimited"
            ? scanLimitNotice("daily", creationFailure.retryAfterSeconds)
            : creationFailure.kind === "freeScanUsed"
              ? freeScanUsedText(creationFailure.nextFreeScanAt)
              : "We could not start a scan. Reload the page to try again."}
        </Alert>}
      </DashboardFrame>
    );
  }

  // Checked before the "still loading" branch: the whole point of the client-side deadline
  // (Review Focus 5) is that it must fire even when `status` has never left `null` because
  // every poll failed transiently for the full ten minutes -- the earlier ordering made this
  // branch unreachable in exactly the case it exists for.
  if (poll.error === "timeout") {
    return (
      <DashboardFrame {...frame}>
        <Alert severity="error" variant="outlined" action={newScanAction}>
          This scan isn't responding.
        </Alert>
        <RestartNotice state={restart} onUpgrade={openPlan} />
      </DashboardFrame>
    );
  }

  if (poll.error === "unauthenticated" || savingsError === "unauthenticated") {
    return (
      // Signed out: nothing else on this page can load, and the panel would only say so too.
      <DashboardFrame heading={heading} overline={overline}>
        <Alert
          severity="warning"
          variant="outlined"
          action={
            <Button href="/oauth2/authorize" size="small">
              Connect Google Workspace
            </Button>
          }
        >
          Your session expired. Reconnect to pick up where you left off.
        </Alert>
      </DashboardFrame>
    );
  }

  // `notFound` is terminal in the hook -- it calls `stop()`, so no request is ever in flight
  // again. Without its own branch it would fall through to "Reading your directory…" and stay
  // there forever, which is the same dead end the timeout branch exists to prevent. `network`
  // deliberately has no branch: the hook keeps polling through it, so the loading copy below is
  // still telling the truth until the deadline fires.
  if (poll.error === "notFound") {
    return (
      <DashboardFrame {...frame}>
        <Alert severity="error" variant="outlined">
          We can't find that scan any more. Reload the page to start a new one.
        </Alert>
      </DashboardFrame>
    );
  }

  if (jobId === null || status === null || status === "QUEUED") {
    return (
      <DashboardFrame {...frame}>
        <Stack spacing={1.5} sx={{ maxWidth: 420 }}>
          <Typography component="p">Reading your directory…</Typography>
          <LinearProgress aria-hidden />
        </Stack>
      </DashboardFrame>
    );
  }

  if (status === "FAILED") {
    const errorCode = poll.data?.errorCode ?? null;
    const action =
      errorCode === "AUTH_FAILED" ? (
        <Button href="/oauth2/authorize" color="inherit" size="small">
          Connect Google Workspace
        </Button>
      ) : errorCode === "SCAN_ABANDONED" ? (
        newScanAction
      ) : undefined;
    return (
      <DashboardFrame {...frame}>
        <Alert severity="error" variant="outlined" action={action}>
          {failureCopy(errorCode)}
        </Alert>
        <RestartNotice state={restart} onUpgrade={openPlan} />
      </DashboardFrame>
    );
  }

  if (savingsError === "error") {
    return (
      <DashboardFrame {...frame}>
        <Alert severity="error" variant="outlined">
          The scan finished, but we couldn't load its figures. Reload to try again.
        </Alert>
      </DashboardFrame>
    );
  }

  return (
    <DashboardFrame {...frame}>
      {/* The figure first (CLAUDE.md §4): what the admin came for, then what to do about it. */}
      {savings !== null && (
        <SavingsHero
          savings={savings}
          committedMonthly={poll.data?.committedMonthly ?? null}
          thresholdDays={poll.data?.thresholdDays ?? null}
          onReviewSeats={onOpenLink ? () => onOpenLink("seats", "DORMANT") : undefined}
          // The figure, with its qualifiers, for whoever approves the cut -- they never log in
          // (docs/superpowers/specs/2026-09-28-savings-report-pdf-design.md).
          reportHref={jobId !== null && !locked ? `/api/v1/scans/${jobId}/report.pdf` : undefined}
          reportLocked={locked}
        />
      )}
      {belowNumber}
      {/* Billing (spec §5): after the number, never before it. */}
      {locked && billing?.nextFreeScanAt && (
        <Alert
          severity="info"
          variant="outlined"
          sx={{ mb: 2.5 }}
          action={
            <Button color="inherit" size="small" onClick={openPlan}>
              Upgrade
            </Button>
          }
        >
          {nextFreeScanText(billing.nextFreeScanAt)}
        </Alert>
      )}
      {showBrief && jobId !== null && (status === "COMPLETE" || status === "PARTIAL") && (
        <BriefCard jobId={jobId} onOpenLink={onOpenLink} />
      )}
      {/* What earlier scans' advice has already saved: tenant-wide, so independent of this job. */}
      {!locked && (status === "COMPLETE" || status === "PARTIAL") && (
        <BankedSavingsCard onOpenHistory={onOpenHistory} onDeclarePlan={onDeclarePlan} />
      )}
      {/* Licences on the invoice that sit on no one: a separate figure, never added to the idle seats. */}
      {(status === "COMPLETE" || status === "PARTIAL") && <UnassignedSeatsCard onOpenSettings={onDeclarePlan} />}
      {/* A whole-domain edition change: its own figure, never added to the idle seats. */}
      {jobId !== null && (status === "COMPLETE" || status === "PARTIAL") && <EditionFitCard jobId={jobId} />}
      {jobId !== null && (status === "COMPLETE" || status === "PARTIAL") && <SharedMailboxCard jobId={jobId} />}
      {savings !== null && (
        <Typography variant="h3" component="h2" sx={{ mt: 1, mb: 1.5 }}>
          How we got this figure
        </Typography>
      )}
      <Reconciliation
        committedMonthly={poll.data?.committedMonthly ?? null}
        unpricedSeatCount={poll.data?.unpricedSeatCount ?? null}
        savings={savings}
        sessionCurrency={sessionCurrency}
        animateDormant={!prefersReducedMotion}
        onDeclarePlan={onDeclarePlan}
        onShowMissedSeats={onShowMissedSeats}
      />
      {/* Annual-commitment tenants only: the plan for their renewal (docs/FEATURES.md, feature 3). */}
      {jobId !== null && savings?.planType === "ANNUAL_COMMITMENT" && (
        <RenewalPlan jobId={jobId} onDeclarePlan={onDeclarePlan} currency={sessionCurrency} />
      )}
      {status === "ROSTER_READY" && (
        <Stack spacing={1} sx={{ mt: 2.5 }}>
          <Typography component="p" variant="body2" sx={{ color: "text.secondary" }}>
            Checking which seats have actually been used. This part takes a minute.
          </Typography>
          <LinearProgress aria-hidden sx={{ borderRadius: 1 }} />
        </Stack>
      )}
    </DashboardFrame>
  );
}

/**
 * Every dashboard state shares the same page heading, so the admin always knows where they are
 * -- including in the loading and error states, which used to render a bare sentence.
 */
function DashboardFrame({ heading, overline, agent, children }: { heading: string; overline: string; agent?: ReactNode; children: ReactNode }) {
  return (
    <Box component="main">
      <Box sx={{ mb: { xs: 2.5, md: 3.5 } }}>
        <Typography variant="overline" component="p" sx={{ color: "primary.main" }}>
          {overline}
        </Typography>
        <Typography variant="h2" component="h1">
          {heading}
        </Typography>
      </Box>
      {/* The 30 days' notice reaches every admin, in every state of the dashboard. */}
      <BillingNoticeBanner />
      {/* Home: the agent's lead and proposals, then the figure they speak from. */}
      {agent}
      {children}
    </Box>
  );
}

/** What became of "Start a new scan", when it did not simply lead to the new scan. */
function RestartNotice({ state, onUpgrade }: { state: RestartState; onUpgrade: () => void }) {
  if (state.kind === "freeScanUsed") {
    return (
      <Alert
        severity="info"
        variant="outlined"
        sx={{ mt: 1.5 }}
        action={
          <Button color="inherit" size="small" onClick={onUpgrade}>
            Upgrade
          </Button>
        }
      >
        {freeScanUsedText(state.nextFreeScanAt)}
      </Alert>
    );
  }
  if (state.kind === "rateLimited") {
    return (
      <Alert severity="info" variant="outlined" sx={{ mt: 1.5 }}>
        {scanLimitNotice("any", state.retryAfterSeconds)}
      </Alert>
    );
  }
  if (state.kind === "signInAgain") return <SignInAgainAlert sx={{ mt: 1.5 }} />;
  if (state.kind === "failed") {
    return (
      <Alert severity="error" variant="outlined" sx={{ mt: 1.5 }}>
        We couldn't start a new scan. Try again in a minute.
      </Alert>
    );
  }
  return null;
}

/** Why a scan failed, per error code: each needs a different next step from the admin. */
function failureCopy(errorCode: string | null): string {
  switch (errorCode) {
    case "NO_USAGE_DATA":
      return "Google hasn't published usage data for the last few days, so we stopped rather than guess. Try again tomorrow.";
    case "SCAN_ABANDONED":
      return "This scan stopped before it finished.";
    case "AUTH_FAILED":
      return "Google no longer accepts our access to your domain — the app may have been removed in your Admin console, or the admin who connected it is no longer a super admin. Connect again, as a super admin, to scan.";
    case "SCAN_SUPERSEDED":
      return "This scheduled scan was replaced by the scan you started, before it ran.";
    default:
      return "Something went wrong on our side while scanning, so we stopped rather than show a figure we can't stand behind. Try again in a few minutes.";
  }
}

export default Dashboard;
