/**
 * EvidenceDrawer -- CLAUDE.md rule 9 ("evidence before claims") made visible. `SeatTable` shows
 * the verdict; this answers "why do you say this seat is dormant?" with the actual signals that
 * produced it, opened from a row (Task 24 brief).
 *
 * Two API calls, both keyed on `seatId` alone -- neither needs a `jobId` from the caller, because
 * `SeatSignalsDto`/`JobEvidenceDto` each carry their own `jobId` (the scan that judged this seat,
 * or `null` if none ever has):
 *  - `GET /api/v1/seats/{id}/signals` -- the per-report-date signal trail behind the verdict.
 *  - `GET /api/v1/seats/{id}/evidence` -- the raw Google responses that name this seat (the
 *    endpoint's default scope; `?scope=job` is the whole scan's bundle, linked separately). The
 *    rows carry a real payload (`requestParams`/`responseBody`) that can run to megabytes; this
 *    drawer never renders that payload inline, only each row's lightweight metadata (api,
 *    endpoint, status, fetch time) plus links to the endpoint itself.
 *
 * The governing rule of the whole dormancy engine, and the reason this file exists: **absence of
 * data is not absence of activity.** `SampledDateDto.fetched`/`.signals` are two different SHAPES
 * on purpose --
 *   - never fetched: `fetched: false`, `signals: []`
 *   - fetched, seat showed nothing: `fetched: true`, every signal's `lastActiveAt` is `null`
 * Every branch below keys off `fetched` directly. It must never infer "never fetched" from
 * `signals.length === 0`, because a fetched report with truly no signals to sample (`fetched:
 * true`, `signals: []`) is a real, distinct state from "we never asked Google" -- collapsing them
 * back into one sentinel here, at the very last step, is exactly the failure this file exists to
 * prevent (see `SampledDateDto`'s own KDoc in `../api/types.ts`).
 *
 * Built as a real dialog: `role="dialog"`, `aria-modal`, a hand-rolled focus trap (no library,
 * per the batch's CSS/dependency convention), Escape to close, and focus restored to whichever
 * element triggered the open (captured as `document.activeElement` at mount) when it closes.
 *
 * Rule 8 (CLAUDE.md, "we read; we do not delete"): nothing here offers to remove, suspend, or
 * act on the seat -- the only control is Close.
 */
import { useEffect, useRef, useState } from "react";
import { fetchJson } from "../api/client";
import type { Confidence, DormancyState, JobEvidenceDto, SeatSignalsDto } from "../api/types";
import { formatShortDate, formatShortDateTime } from "../format/date";
import "./EvidenceDrawer.css";

export interface EvidenceDrawerProps {
  seatId: string;
  onClose: () => void;
}

const EVIDENCE_PAGE_SIZE = 20;

const STATE_LABEL: Record<DormancyState, string> = {
  DORMANT: "Dormant",
  ACTIVE: "Active",
  UNKNOWN: "Unknown",
};

const CONFIDENCE_NOTE: Record<Confidence, string> = {
  HIGH: "",
  DEGRADED: " (degraded confidence — some reports were missing)",
};

/** Elements a hand-rolled focus trap will cycle between. The dialog container itself carries
 *  `tabIndex={-1}` so it is programmatically focusable (a fallback when nothing inside is) but
 *  never appears in this list, which is exactly why it is excluded here. */
const FOCUSABLE_SELECTOR = 'a[href], button:not([disabled]), [tabindex]:not([tabindex="-1"])';

type LoadState<T> = { kind: "loading" } | { kind: "ok"; value: T } | { kind: "error" };

function evidenceBundleUrl(seatId: string, scope: "seat" | "job" = "seat"): string {
  return `/api/v1/seats/${seatId}/evidence?page=0&size=${EVIDENCE_PAGE_SIZE}&scope=${scope}`;
}

function EvidenceDrawer({ seatId, onClose }: EvidenceDrawerProps) {
  const dialogRef = useRef<HTMLDivElement | null>(null);
  const previousFocusRef = useRef<HTMLElement | null>(null);

  const [signalsState, setSignalsState] = useState<LoadState<SeatSignalsDto>>({ kind: "loading" });
  const [evidenceState, setEvidenceState] = useState<LoadState<JobEvidenceDto>>({ kind: "loading" });

  useEffect(() => {
    // No eager `setSignalsState({ kind: "loading" })` here -- same convention `Seats.tsx` uses
    // for its own fetch effect (its doc comment explains why): state only ever changes from
    // inside the async continuation below, never synchronously at the top of the effect, which
    // would otherwise fire a second render before the fetch has even started. `seatId` does not
    // change under a mounted `EvidenceDrawer` in practice (the backdrop blocks reaching another
    // row while it is open), so the initial `"loading"` state already covers this effect's one
    // real run.
    let cancelled = false;
    fetchJson<SeatSignalsDto>(`/api/v1/seats/${seatId}/signals`).then((result) => {
      if (cancelled) return;
      if (result.kind === "ok" && result.value) {
        setSignalsState({ kind: "ok", value: result.value });
      } else {
        setSignalsState({ kind: "error" });
      }
    });
    return () => {
      cancelled = true;
    };
  }, [seatId]);

  useEffect(() => {
    // Same reasoning as the signals effect above: no eager reset to `"loading"`.
    let cancelled = false;
    fetchJson<JobEvidenceDto>(evidenceBundleUrl(seatId)).then((result) => {
      if (cancelled) return;
      if (result.kind === "ok" && result.value) {
        setEvidenceState({ kind: "ok", value: result.value });
      } else {
        setEvidenceState({ kind: "error" });
      }
    });
    return () => {
      cancelled = true;
    };
  }, [seatId]);

  // Focus management: capture whatever had focus immediately before this dialog mounted (the
  // triggering seat row, in the real app), move focus into the dialog, and hand it back on
  // unmount. This runs once per mount, not per seatId, because the drawer only ever changes
  // seatId by being unmounted and remounted by its parent (the backdrop blocks reaching another
  // row while open).
  useEffect(() => {
    previousFocusRef.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    const dialog = dialogRef.current;
    const firstFocusable = dialog?.querySelector<HTMLElement>(FOCUSABLE_SELECTOR);
    (firstFocusable ?? dialog)?.focus();

    return () => {
      previousFocusRef.current?.focus();
    };
    // Intentionally mount/unmount-only: this is the drawer's open/close lifecycle, not tied to
    // `seatId` re-fetches above.
  }, []);

  // Escape-to-close and the focus trap itself. Re-queries focusable descendants on every
  // keypress rather than caching them once, because the signals/evidence sections populate
  // asynchronously after the initial paint.
  useEffect(() => {
    function handleKeyDown(event: KeyboardEvent) {
      if (event.key === "Escape") {
        event.preventDefault();
        onClose();
        return;
      }
      if (event.key !== "Tab") return;

      const dialog = dialogRef.current;
      if (!dialog) return;
      const focusables = Array.from(dialog.querySelectorAll<HTMLElement>(FOCUSABLE_SELECTOR));
      if (focusables.length === 0) {
        event.preventDefault();
        return;
      }

      const first = focusables[0];
      const last = focusables[focusables.length - 1];
      const active = document.activeElement;

      if (event.shiftKey) {
        if (active === first || !dialog.contains(active)) {
          event.preventDefault();
          last.focus();
        }
      } else if (active === last || !dialog.contains(active)) {
        event.preventDefault();
        first.focus();
      }
    }

    document.addEventListener("keydown", handleKeyDown);
    return () => document.removeEventListener("keydown", handleKeyDown);
  }, [onClose]);

  return (
    <div className="evidence-drawer__backdrop" onClick={onClose}>
      <div
        className="evidence-drawer"
        role="dialog"
        aria-modal="true"
        aria-labelledby="evidence-drawer-heading"
        ref={dialogRef}
        tabIndex={-1}
        onClick={(event) => event.stopPropagation()}
      >
        <div className="evidence-drawer__header">
          <h2 id="evidence-drawer-heading" className="evidence-drawer__heading">
            Evidence
          </h2>
          <button
            type="button"
            className="evidence-drawer__close"
            onClick={onClose}
            aria-label="Close evidence drawer"
          >
            Close
          </button>
        </div>

        {signalsState.kind === "ok" && (
          <p className="evidence-drawer__seat">{signalsState.value.primaryEmail}</p>
        )}

        <SignalsSection state={signalsState} />
        <EvidenceSection seatId={seatId} state={evidenceState} />
      </div>
    </div>
  );
}

function SignalsSection({ state }: { state: LoadState<SeatSignalsDto> }) {
  if (state.kind === "loading") {
    return <p className="evidence-drawer__notice">Loading the signal trail…</p>;
  }
  if (state.kind === "error") {
    return (
      <p className="evidence-drawer__notice" role="alert">
        We couldn't load the signal trail for this seat.
      </p>
    );
  }

  const signals = state.value;

  return (
    <>
      <section className="evidence-drawer__summary" aria-label="Verdict summary">
        <dl>
          <div className="evidence-drawer__summary-row">
            <dt>State</dt>
            <dd>
              {STATE_LABEL[signals.state]}
              {CONFIDENCE_NOTE[signals.confidence]}
            </dd>
          </div>
          <div className="evidence-drawer__summary-row">
            <dt>Days inactive</dt>
            <dd>{signals.daysInactive === null ? "—" : signals.daysInactive}</dd>
          </div>
          <div className="evidence-drawer__summary-row">
            <dt>Last activity</dt>
            <dd>{signals.lastActivityAt ? formatShortDateTime(signals.lastActivityAt) : "—"}</dd>
          </div>
          <div className="evidence-drawer__summary-row">
            <dt>Determining signal</dt>
            <dd>{signals.determiningSignal ?? "—"}</dd>
          </div>
        </dl>
      </section>

      <section className="evidence-drawer__signals" aria-labelledby="evidence-drawer-signals-heading">
        <h3 id="evidence-drawer-signals-heading">Signals sampled, by report date</h3>
        {signals.sampledDates.length === 0 ? (
          <p className="evidence-drawer__notice">No reports have been sampled for this seat yet.</p>
        ) : (
          <ul className="evidence-drawer__dates">
            {signals.sampledDates.map((date) => (
              <li
                key={date.reportDate}
                className="evidence-drawer__date"
                data-report-date={date.reportDate}
                data-fetched={date.fetched}
              >
                <h4 className="evidence-drawer__date-heading">{formatShortDate(date.reportDate)}</h4>
                {/*
                 * The branch below reads `date.fetched` directly, never `date.signals.length`.
                 * That is the one line this whole component exists to get right -- see the file
                 * doc comment and `SampledDateDto`'s own KDoc.
                 */}
                {!date.fetched ? (
                  <p className="evidence-drawer__date-unfetched">This report was never fetched.</p>
                ) : date.signals.length === 0 ? (
                  <p className="evidence-drawer__date-empty">This report returned no signals to sample.</p>
                ) : (
                  <ul className="evidence-drawer__signal-list">
                    {date.signals.map((signal) => (
                      <li key={signal.signalKey} className="evidence-drawer__signal">
                        <span className="evidence-drawer__signal-key">{signal.signalKey}</span>
                        <span className="evidence-drawer__signal-value">
                          {signal.lastActiveAt ? formatShortDateTime(signal.lastActiveAt) : "No activity in this report"}
                        </span>
                      </li>
                    ))}
                  </ul>
                )}
              </li>
            ))}
          </ul>
        )}
      </section>
    </>
  );
}

/** True only when the list is complete AND contains no usage report -- see the call site. */
function noUsageReportNamesThisSeat(evidence: JobEvidenceDto): boolean {
  const complete = evidence.rows.length >= evidence.totalCount;
  return (
    evidence.scopedToSeat &&
    complete &&
    evidence.totalCount > 0 &&
    evidence.rows.every((row) => row.api !== "reports")
  );
}

function EvidenceSection({ seatId, state }: { seatId: string; state: LoadState<JobEvidenceDto> }) {
  return (
    <section className="evidence-drawer__evidence" aria-labelledby="evidence-drawer-evidence-heading">
      <h3 id="evidence-drawer-evidence-heading">Raw evidence</h3>

      {state.kind === "loading" && <p className="evidence-drawer__notice">Loading the evidence bundle…</p>}
      {state.kind === "error" && (
        <p className="evidence-drawer__notice" role="alert">
          We couldn't load the evidence bundle for this seat.
        </p>
      )}
      {state.kind === "ok" && state.value.jobId === null && (
        <p className="evidence-drawer__notice">This seat has never been judged by any scan yet.</p>
      )}
      {state.kind === "ok" && state.value.jobId !== null && (
        <>
          <p className="evidence-drawer__evidence-count">
            {state.value.totalCount} Google response{state.value.totalCount === 1 ? "" : "s"}{" "}
            {state.value.totalCount === 1 ? "names" : "name"} this seat.
          </p>
          {noUsageReportNamesThisSeat(state.value) && (
            // The Rule 9 payoff for an UNKNOWN seat: not "we have no opinion", but the literal
            // record -- every response Google sent that mentions this person is listed, and
            // none of them is a usage report. Only said when the whole list is on screen: a
            // partial page cannot prove an absence, and claiming one from it would be exactly
            // the "no data means no activity" conflation this drawer exists to prevent.
            <p className="evidence-drawer__evidence-absence">
              No usage report from Google mentions this seat. It is on the roster and holds a
              licence, but there is no record of it using Workspace in the period we checked.
            </p>
          )}
          {state.value.rows.length > 0 && (
            // Metadata only -- `requestParams`/`responseBody` are the megabyte-scale payload the
            // task brief says to link to, never inline. This list carries only what identifies
            // each call.
            <ul className="evidence-drawer__evidence-rows">
              {state.value.rows.map((row) => (
                <li key={row.id} className="evidence-drawer__evidence-row">
                  <span className="evidence-drawer__evidence-api">{row.api}</span>
                  <span className="evidence-drawer__evidence-endpoint">{row.endpoint}</span>
                  <span className="evidence-drawer__evidence-status">HTTP {row.httpStatus}</span>
                  <span className="evidence-drawer__evidence-fetched-at">{formatShortDateTime(row.fetchedAt)}</span>
                </li>
              ))}
            </ul>
          )}
          <a
            className="evidence-drawer__evidence-link"
            href={evidenceBundleUrl(seatId)}
            target="_blank"
            rel="noopener noreferrer"
          >
            View these responses in full
          </a>{" "}
          <a
            className="evidence-drawer__evidence-link"
            href={evidenceBundleUrl(seatId, "job")}
            target="_blank"
            rel="noopener noreferrer"
          >
            View every response from this scan
          </a>
        </>
      )}
    </section>
  );
}

export default EvidenceDrawer;
