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
 */
import { useEffect, useRef, useState } from "react";
import { fetchJson } from "../api/client";
import type { ScanCreatedDto, SavingsDto } from "../api/types";
import { usePrefersReducedMotion } from "../hooks/usePrefersReducedMotion";
import { useScanPoll } from "../hooks/useScanPoll";
import Reconciliation from "./Reconciliation";
import "./Dashboard.css";

export interface DashboardProps {
  jobId?: string;
}

function Dashboard({ jobId: jobIdProp }: DashboardProps) {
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
  const savingsFetchedForJob = useRef<string | null>(null);

  useEffect(() => {
    if (jobId === null || status === null) return;
    if (status !== "COMPLETE" && status !== "PARTIAL") return;
    if (savingsFetchedForJob.current === jobId) return;
    savingsFetchedForJob.current = jobId;

    fetchJson<SavingsDto>(`/api/v1/scans/${jobId}/savings`).then((result) => {
      if (result.kind === "ok") setSavings(result.value);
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

  if (jobId === null || status === null) {
    return (
      <main className="dashboard">
        <p className="dashboard__notice">Reading your directory…</p>
      </main>
    );
  }

  if (poll.error === "timeout") {
    return (
      <main className="dashboard">
        <p className="dashboard__notice" role="alert">
          This scan isn't responding. Try again in a few minutes.
        </p>
      </main>
    );
  }

  if (status === "QUEUED") {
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

  return (
    <main className="dashboard">
      <Reconciliation
        committedMonthly={poll.data?.committedMonthly ?? null}
        savings={savings}
        animateDormant={!prefersReducedMotion}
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
