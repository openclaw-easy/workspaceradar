import { useEffect, useState } from "react";
import { fetchJson } from "../api/client";
import type { ScanStatusDto } from "../api/types";

/**
 * `useScanPoll(jobId)` -- polls `GET /api/v1/scans/{id}` every `POLL_INTERVAL_MS` while the
 * job's status is non-terminal, and stops on `COMPLETE`, `PARTIAL` or `FAILED` (Task 22 brief).
 *
 * Review Focus 5: the backend has a stale-job reaper (`StaleJobReaper`), but this hook does not
 * rely on it. `DEADLINE_MS` is a client-side ceiling of its own -- if the status never reaches a
 * terminal value within ten minutes, polling stops on its own and `error` becomes `"timeout"`,
 * so the UI can say "this scan isn't responding" instead of spinning forever waiting on a
 * server-side cleanup job that might be delayed, down, or simply slower than this admin is
 * willing to wait.
 *
 * Polls never overlap. The next request is scheduled `POLL_INTERVAL_MS` after the current one
 * settles, not on a fixed interval: `setInterval` fired regardless of whether the last response
 * had arrived, so a slow reply could land after a newer one and move the status backwards (a
 * late `QUEUED` overwriting `ROSTER_READY`). A response that arrives after unmount or after
 * `jobId` changes is dropped by the same `cancelled` flag that stops the chain.
 *
 * `refreshKey` asks again. Polling stops for good at a terminal status, but a finished scan's
 * figures can still change: a currency or price change in Settings reprices every kept scan
 * server-side (`SavingsRecomputeService`), and `committedMonthly` comes from this endpoint. The
 * caller bumps the key after such a save, and the same job is polled again from the start.
 */

const POLL_INTERVAL_MS = 2000;
const DEADLINE_MS = 10 * 60 * 1000;

const TERMINAL_STATUSES: ReadonlySet<ScanStatusDto["status"]> = new Set([
  "COMPLETE",
  "PARTIAL",
  "FAILED",
]);

export type ScanPollError = "timeout" | "unauthenticated" | "notFound" | "network" | null;

export interface UseScanPollResult {
  data: ScanStatusDto | null;
  error: ScanPollError;
}

export function useScanPoll(jobId: string | null, refreshKey = 0): UseScanPollResult {
  // Each answer is kept with the request it answers and read back only while that request is
  // still the current one, so nothing is reset by hand (a synchronous `setState` in the effect)
  // when `jobId` or `refreshKey` changes. Data is keyed on the job alone: a refresh of the same
  // scan keeps its known figures on screen until the new ones arrive, but a new job ("Start a
  // new scan") never shows the previous job's FAILED status, even before its first answer. An
  // error is keyed on the request, so a timeout clears the moment the job is asked about again.
  const [answer, setAnswer] = useState<{ jobId: string; data: ScanStatusDto } | null>(null);
  const [failure, setFailure] = useState<{ request: string; error: ScanPollError } | null>(null);
  const request = `${jobId}#${refreshKey}`;

  useEffect(() => {
    if (jobId === null) return;
    const thisJob = jobId;

    let cancelled = false;
    let nextPollId: ReturnType<typeof setTimeout> | undefined;

    function stop() {
      cancelled = true;
      clearTimeout(deadlineId);
      if (nextPollId !== undefined) clearTimeout(nextPollId);
    }

    function setError(error: ScanPollError) {
      setFailure({ request, error });
    }

    /** Runs one poll, then -- unless it stopped the chain -- schedules the next. */
    async function pollThenSchedule() {
      await poll();
      if (cancelled) return;
      nextPollId = setTimeout(pollThenSchedule, POLL_INTERVAL_MS);
    }

    const deadlineId = setTimeout(() => {
      if (cancelled) return;
      stop();
      setError("timeout");
    }, DEADLINE_MS);

    async function poll() {
      const result = await fetchJson<ScanStatusDto>(`/api/v1/scans/${thisJob}`);
      if (cancelled) return;

      if (result.kind === "ok") {
        setAnswer({ jobId: thisJob, data: result.value });
        setError(null);
        if (TERMINAL_STATUSES.has(result.value.status)) stop();
        return;
      }

      if (result.kind === "unauthenticated") {
        stop();
        setError("unauthenticated");
        return;
      }

      if (result.kind === "notFound") {
        stop();
        setError("notFound");
        return;
      }

      // A transient "error"/"scanFailed" result (a proxy hiccup, a malformed body) does not
      // stop polling -- keep trying until either a real answer arrives or the deadline above
      // fires. `scanFailed` should never actually occur on this endpoint (ScanController
      // returns FAILED as a normal 200 body, not a 409 -- only the savings/seats endpoints
      // throw `ScanFailedException`), but it is handled the same defensive way regardless.
      setError("network");
    }

    void pollThenSchedule();

    return stop;
  }, [jobId, request]);

  return {
    data: answer !== null && answer.jobId === jobId ? answer.data : null,
    error: failure !== null && failure.request === request ? failure.error : null,
  };
}
