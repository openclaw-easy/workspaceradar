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
 */
import { useEffect, useRef, useState } from "react";
import { fetchJson } from "../api/client";
import type { Currency, ScanCreatedDto, SavingsDto } from "../api/types";
import { usePrefersReducedMotion } from "../hooks/usePrefersReducedMotion";
import { useScanPoll } from "../hooks/useScanPoll";
import Reconciliation from "./Reconciliation";
import "./Dashboard.css";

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
}

function Dashboard({ jobId: jobIdProp, sessionCurrency, onDeclarePlan, onShowMissedSeats }: DashboardProps) {
  const [ownJobId, setOwnJobId] = useState<string | null>(null);
  const [creationFailed, setCreationFailed] = useState(false);
  const jobId = jobIdProp ?? ownJobId;

  useEffect(() => {
    if (jobIdProp !== undefined) return;
    let cancelled = false;

    fetchJson<ScanCreatedDto>("/api/v1/scans", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({}),
    }).then((result) => {
      if (cancelled) return;
      if (result.kind === "ok" && result.value?.jobId) {
        setOwnJobId(result.value.jobId);
      } else {
        setCreationFailed(true);
      }
    });

    return () => {
      cancelled = true;
    };
  }, [jobIdProp]);

  const poll = useScanPoll(jobId);
  const status = poll.data?.status ?? null;

  const [savings, setSavings] = useState<SavingsDto | null>(null);
  const [savingsError, setSavingsError] = useState(false);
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
        setSavingsError(true);
      }
    });
  }, [jobId, status]);

  const prefersReducedMotion = usePrefersReducedMotion();

  if (creationFailed) {
    return (
      <main className="dashboard">
        <p className="dashboard__notice" role="alert">
          We could not start a scan. Reload the page to try again.
        </p>
      </main>
    );
  }

  // Checked before the "still loading" branch: the whole point of the client-side deadline
  // (Review Focus 5) is that it must fire even when `status` has never left `null` because
  // every poll failed transiently for the full ten minutes -- the earlier ordering made this
  // branch unreachable in exactly the case it exists for.
  if (poll.error === "timeout") {
    return (
      <main className="dashboard">
        <p className="dashboard__notice" role="alert">
          This scan isn't responding. Try again in a few minutes.
        </p>
      </main>
    );
  }

  if (poll.error === "unauthenticated") {
    return (
      <main className="dashboard">
        <p className="dashboard__notice" role="alert">
          Your session expired. Reconnect to pick up where you left off.
        </p>
        <a className="dashboard__reconnect" href="/oauth2/authorize">
          Connect Google Workspace
        </a>
      </main>
    );
  }

  // `notFound` is terminal in the hook -- it calls `stop()`, so no request is ever in flight
  // again. Without its own branch it would fall through to "Reading your directory…" and stay
  // there forever, which is the same dead end the timeout branch exists to prevent. `network`
  // deliberately has no branch: the hook keeps polling through it, so the loading copy below is
  // still telling the truth until the deadline fires.
  if (poll.error === "notFound") {
    return (
      <main className="dashboard">
        <p className="dashboard__notice" role="alert">
          We can't find that scan any more. Reload the page to start a new one.
        </p>
      </main>
    );
  }

  if (jobId === null || status === null || status === "QUEUED") {
    return (
      <main className="dashboard">
        <p className="dashboard__notice">Reading your directory…</p>
      </main>
    );
  }

  if (status === "FAILED") {
    const errorCode = poll.data?.errorCode ?? null;
    return (
      <main className="dashboard">
        <p className="dashboard__notice" role="alert">
          {errorCode === "SCAN_ABANDONED"
            ? "This scan stopped before it finished. Start another."
            : "Google hasn't published usage data for the last few days, so we stopped rather than guess. Try again tomorrow."}
        </p>
      </main>
    );
  }

  if (savingsError) {
    return (
      <main className="dashboard">
        <p className="dashboard__notice" role="alert">
          The scan finished, but we couldn't load its figures. Reload to try again.
        </p>
      </main>
    );
  }

  return (
    <main className="dashboard">
      <Reconciliation
        committedMonthly={poll.data?.committedMonthly ?? null}
        savings={savings}
        sessionCurrency={sessionCurrency}
        animateDormant={!prefersReducedMotion}
        onDeclarePlan={onDeclarePlan}
        onShowMissedSeats={onShowMissedSeats}
      />
      {status === "ROSTER_READY" && (
        <p className="dashboard__stage-note">
          Checking which seats have actually been used. This part takes a minute.
        </p>
      )}
    </main>
  );
}

export default Dashboard;
