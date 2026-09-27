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

export function useScanPoll(jobId: string | null): UseScanPollResult {
  const [data, setData] = useState<ScanStatusDto | null>(null);
  const [error, setError] = useState<ScanPollError>(null);

  useEffect(() => {
    // No reset-to-null here for a changed `jobId`: this app only ever moves a given
    // `useScanPoll` call from `null` to a single real id (Dashboard never re-targets an
    // in-flight poll at a different job), so `data`/`error` are already at their initial values
    // the one time this matters. Resetting unconditionally on every effect run would call
    // `setState` synchronously inside the effect on every run, including the routine one where
    // `jobId` did not meaningfully change -- an extra render for no observable benefit here.
    if (jobId === null) return;

    let cancelled = false;
    let nextPollId: ReturnType<typeof setTimeout> | undefined;

    function stop() {
      cancelled = true;
      clearTimeout(deadlineId);
      if (nextPollId !== undefined) clearTimeout(nextPollId);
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
      const result = await fetchJson<ScanStatusDto>(`/api/v1/scans/${jobId}`);
      if (cancelled) return;

      if (result.kind === "ok") {
        setData(result.value);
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
  }, [jobId]);

  return { data, error };
}
