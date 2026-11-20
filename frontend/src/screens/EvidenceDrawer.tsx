/**
 * EvidenceDrawer -- CLAUDE.md rule 9 ("evidence before claims") made visible. `SeatTable` shows
 * the verdict; this answers "why do you say this seat is dormant?" with the actual signals that
 * produced it, opened from a row (Task 24 brief).
 *
 * Two API calls, keyed on `seatId` and, when the caller has one, the `jobId` of the scan it is
 * showing (audit B4). Without it the server answers with the latest scan to judge the seat, which
 * after a rescan finished mid-session is not the scan the table row came from. Both responses
 * still carry their own `jobId` (or `null` if no scan ever judged this seat):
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
 *   - fetched but only partly landed (`partial: true`): its activity is shown, and a signal without
 *     any is labelled as not landed, never as "no activity" -- the same rule, one level down
 * Every branch below keys off `fetched` directly. It must never infer "never fetched" from
 * `signals.length === 0`, because a fetched report with truly no signals to sample (`fetched:
 * true`, `signals: []`) is a real, distinct state from "we never asked Google" -- collapsing them
 * back into one sentinel here, at the very last step, is exactly the failure this file exists to
 * prevent (see `SampledDateDto`'s own KDoc in `../api/types.ts`).
 *
 * Built as a real dialog on MUI's `Drawer` (since the 2026-09-25 migration; it was a hand-rolled
 * trap before): `role="dialog"`, `aria-modal` and the heading as its label are set on the panel
 * itself, and the Drawer supplies the focus trap, Escape to close, and focus returned to whatever
 * opened it. `EvidenceDrawer.test.tsx` asserts the exact landing element in both Tab directions,
 * so the swap is checked, not assumed.
 *
 * Rule 8 (CLAUDE.md, "we read; we do not delete"): nothing here offers to remove, suspend, or
 * act on the seat -- the only control is Close.
 */
import CloseRoundedIcon from "@mui/icons-material/CloseRounded";
import OpenInNewRoundedIcon from "@mui/icons-material/OpenInNewRounded";
import {
  Alert,
  Box,
  Chip,
  Divider,
  Drawer,
  IconButton,
  LinearProgress,
  Link,
  Stack,
  Typography,
} from "@mui/material";
import { Fragment, type ReactNode, useEffect, useState } from "react";
import { fetchJson } from "../api/client";
import type { Confidence, DormancyState, JobEvidenceDto, SeatSignalsDto } from "../api/types";
import { formatShortDate, formatShortDateTime } from "../format/date";
import { DORMANCY_COVERAGE_NOTE, MAIL_APP_UNREAD_NOTE, SIGNAL_LABELS } from "../lib/copy";
import { evidenceApiLabel } from "../lib/hygieneCopy";

export interface EvidenceDrawerProps {
  seatId: string;
  /** The scan the opening row belongs to. Omitted: the latest scan that judged the seat. */
  jobId?: string;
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
  DEGRADED: " (degraded confidence — some reports were missing or incomplete)",
};

type LoadState<T> = { kind: "loading" } | { kind: "ok"; value: T } | { kind: "error" };

function jobParam(jobId: string | null | undefined): string {
  return jobId ? `jobId=${encodeURIComponent(jobId)}` : "";
}

function evidenceBundleUrl(seatId: string, jobId: string | null | undefined, scope: "seat" | "job" = "seat"): string {
  const job = jobParam(jobId);
  return `/api/v1/seats/${seatId}/evidence?page=0&size=${EVIDENCE_PAGE_SIZE}&scope=${scope}${job ? `&${job}` : ""}`;
}

function EvidenceDrawer({ seatId, jobId, onClose }: EvidenceDrawerProps) {
  const [signalsState, setSignalsState] = useState<LoadState<SeatSignalsDto>>({ kind: "loading" });
  const [evidenceState, setEvidenceState] = useState<LoadState<JobEvidenceDto>>({ kind: "loading" });

  useEffect(() => {
    // State only ever changes from inside the async continuation below, never synchronously at
    // the top of the effect, which would fire a second render before the fetch has even started.
    let cancelled = false;
    const job = jobParam(jobId);
    fetchJson<SeatSignalsDto>(`/api/v1/seats/${seatId}/signals${job ? `?${job}` : ""}`).then((result) => {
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
  }, [seatId, jobId]);

  useEffect(() => {
    let cancelled = false;
    fetchJson<JobEvidenceDto>(evidenceBundleUrl(seatId, jobId)).then((result) => {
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
  }, [seatId, jobId]);

  return (
    <Drawer
      open
      anchor="right"
      onClose={onClose}
      slotProps={{
        paper: {
          role: "dialog",
          "aria-modal": true,
          "aria-labelledby": "evidence-drawer-heading",
          sx: { width: { xs: "100%", sm: 520 }, bgcolor: "background.default" },
        },
      }}
    >
      <Box
        sx={{
          position: "sticky",
          top: 0,
          zIndex: 1,
          bgcolor: "background.paper",
          borderBottom: 1,
          borderColor: "divider",
          px: 3,
          py: 2,
        }}
      >
        <Stack direction="row" sx={{ alignItems: "center", justifyContent: "space-between" }}>
          <Typography id="evidence-drawer-heading" variant="h2" component="h2">
            Evidence
          </Typography>
          <IconButton onClick={onClose} aria-label="Close evidence drawer" edge="end">
            <CloseRoundedIcon />
          </IconButton>
        </Stack>
        {signalsState.kind === "ok" && (
          <>
            <Typography component="p" variant="body2" sx={{ color: "text.secondary", mt: 0.25 }}>
              {signalsState.value.primaryEmail}
            </Typography>
            <Typography component="p" variant="body1" sx={{ mt: 1 }}>
              {signalsState.value.why}
            </Typography>
          </>
        )}
      </Box>

      <Stack spacing={3} sx={{ p: 3 }}>
        <SignalsSection state={signalsState} />
        <Divider />
        <EvidenceSection seatId={seatId} state={evidenceState} />
      </Stack>
    </Drawer>
  );
}

/**
 * A signal key such as `gmail:timestamp_last_interaction`, with line-break opportunities after
 * each `:` and `_`. Without them a narrow screen can only break it mid-word ("last_i / nteraction"),
 * which reads as corruption rather than wrapping. The text itself is unchanged.
 */
function Identifier({ value }: { value: string }) {
  const parts = value.split(/(?<=[:_])/);
  // Bare text nodes separated by <wbr>, NOT one <span> per part: spans split the key into
  // separate elements, so assistive tech and text queries no longer see one identifier. <wbr>
  // adds no characters -- unlike a zero-width space, which would ride along when an admin
  // copies the key.
  return (
    <>
      {parts.map((part, i) => (
        <Fragment key={i}>
          {part}
          {i < parts.length - 1 && <wbr />}
        </Fragment>
      ))}
    </>
  );
}

function Notice({ children }: { children: ReactNode }) {
  return (
    <Typography component="p" variant="body2" sx={{ color: "text.secondary" }}>
      {children}
    </Typography>
  );
}

function Loading({ children }: { children: ReactNode }) {
  return (
    <Stack spacing={1}>
      <Notice>{children}</Notice>
      <LinearProgress aria-hidden />
    </Stack>
  );
}

function SignalsSection({ state }: { state: LoadState<SeatSignalsDto> }) {
  if (state.kind === "loading") {
    return <Loading>Loading the signal trail…</Loading>;
  }
  if (state.kind === "error") {
    return (
      <Alert severity="error" variant="outlined">
        We couldn't load the signal trail for this seat.
      </Alert>
    );
  }

  const signals = state.value;
  const summary: Array<[string, ReactNode]> = [
    [
      "State",
      <>
        {STATE_LABEL[signals.state]}
        {CONFIDENCE_NOTE[signals.confidence]}
      </>,
    ],
    ["Days inactive", signals.daysInactive === null ? "—" : signals.daysInactive],
    ["Last activity", signals.lastActivityAt ? formatShortDateTime(signals.lastActivityAt) : "—"],
    ["Determining signal", signals.determiningSignal ? <Identifier key="determining-signal" value={signals.determiningSignal} /> : "—"],
  ];

  return (
    <>
      <Box
        component="section"
        aria-label="Verdict summary"
        sx={{ bgcolor: "background.paper", border: 1, borderColor: "divider", borderRadius: 1, p: 2.5 }}
      >
        <Box component="dl" sx={{ m: 0, display: "grid", gridTemplateColumns: "auto 1fr", columnGap: 3, rowGap: 1.25 }}>
          {summary.map(([term, value]) => (
            <Box key={term} sx={{ display: "contents" }}>
              <Box component="dt" sx={{ color: "text.secondary", typography: "body2" }}>
                {term}
              </Box>
              <Box component="dd" sx={{ m: 0, typography: "body2", fontWeight: 500 }}>
                {value}
              </Box>
            </Box>
          ))}
        </Box>
      </Box>

      <Box component="section" aria-labelledby="evidence-drawer-signals-heading">
        <Typography id="evidence-drawer-signals-heading" variant="h3" component="h3" sx={{ mb: 1.5 }}>
          Signals sampled, by report date
        </Typography>
        <Box sx={{ mb: 1.5 }}>
          <Notice>{DORMANCY_COVERAGE_NOTE}</Notice>
          {!signals.mailAppSignalsRead && <Notice>{MAIL_APP_UNREAD_NOTE}</Notice>}
        </Box>
        {signals.sampledDates.length === 0 ? (
          <Notice>No reports have been sampled for this seat yet.</Notice>
        ) : (
          <Box component="ul" sx={{ listStyle: "none", m: 0, p: 0, display: "grid", gap: 1.25 }}>
            {signals.sampledDates.map((date) => (
              <Box
                component="li"
                key={date.reportDate}
                data-report-date={date.reportDate}
                data-fetched={date.fetched}
                data-partial={date.partial}
                sx={{
                  bgcolor: "background.paper",
                  border: 1,
                  borderColor: "divider",
                  borderRadius: 1,
                  px: 2,
                  py: 1.5,
                  // A never-fetched date is marked by a dashed edge, not a colour: it is an
                  // absence of data, which must never read as a finding (CLAUDE.md rule 3).
                  ...(!date.fetched && { borderStyle: "dashed" }),
                }}
              >
                <Typography variant="h4" component="h4" sx={{ mb: 0.5 }}>
                  {formatShortDate(date.reportDate)}
                </Typography>
                {/*
                 * The branch below reads `date.fetched` directly, never `date.signals.length`.
                 * That is the one line this whole component exists to get right -- see the file
                 * doc comment and `SampledDateDto`'s own KDoc.
                 */}
                {date.fetched && date.partial && (
                  <Box sx={{ mb: 1 }}>
                    <Notice>
                      Google marked this report incomplete: some apps' data hadn't landed yet. Activity
                      shown here is real; a missing one isn't counted as inactivity.
                    </Notice>
                  </Box>
                )}
                {!date.fetched ? (
                  <Notice>Google returned no data for this date.</Notice>
                ) : date.signals.length === 0 ? (
                  <Notice>This report returned no signals to sample.</Notice>
                ) : (
                  <Box component="ul" sx={{ listStyle: "none", m: 0, p: 0, display: "grid", gap: 0.5 }}>
                    {date.signals.map((signal) => (
                      <Box
                        component="li"
                        key={signal.signalKey}
                        sx={{ display: "flex", flexWrap: "wrap", justifyContent: "space-between", columnGap: 2, typography: "body2" }}
                      >
                        <Box component="span" sx={{ fontFamily: "monospace", fontSize: "0.8125rem", color: "text.secondary" }}>
                          <Identifier value={signal.signalKey} />
                          {SIGNAL_LABELS[signal.signalKey] && (
                            <Box component="span" sx={{ ml: 1, fontFamily: "inherit" }}>
                              {SIGNAL_LABELS[signal.signalKey]}
                            </Box>
                          )}
                        </Box>
                        <Box component="span" sx={{ ml: "auto", whiteSpace: "nowrap" }}>
                          {signal.lastActiveAt
                            ? formatShortDateTime(signal.lastActiveAt)
                            : date.partial
                              ? "None shown (report incomplete)"
                              : "No activity in this report"}
                        </Box>
                      </Box>
                    ))}
                  </Box>
                )}
              </Box>
            ))}
          </Box>
        )}
      </Box>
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
    <Box component="section" aria-labelledby="evidence-drawer-evidence-heading">
      <Typography id="evidence-drawer-evidence-heading" variant="h3" component="h3" sx={{ mb: 1.5 }}>
        Raw evidence
      </Typography>

      {state.kind === "loading" && <Loading>Loading the evidence bundle…</Loading>}
      {state.kind === "error" && (
        <Alert severity="error" variant="outlined">
          We couldn't load the evidence bundle for this seat.
        </Alert>
      )}
      {state.kind === "ok" && state.value.jobId === null && (
        <Notice>This seat has never been judged by any scan yet.</Notice>
      )}
      {state.kind === "ok" && state.value.jobId !== null && (
        <Stack spacing={1.5}>
          <Typography component="p" variant="body2" sx={{ fontWeight: 500 }}>
            {state.value.totalCount} Google response{state.value.totalCount === 1 ? "" : "s"}{" "}
            {state.value.totalCount === 1 ? "names" : "name"} this seat.
          </Typography>
          {noUsageReportNamesThisSeat(state.value) && (
            // The Rule 9 payoff for an UNKNOWN seat: not "we have no opinion", but the literal
            // record -- every response Google sent that mentions this person is listed, and
            // none of them is a usage report. Only said when the whole list is on screen: a
            // partial page cannot prove an absence, and claiming one from it would be exactly
            // the "no data means no activity" conflation this drawer exists to prevent.
            <Typography component="p" variant="body2" sx={{ color: "text.secondary", borderLeft: 3, borderColor: "divider", pl: 1.5 }}>
              No usage report from Google mentions this seat. It is on the roster and holds a
              licence, but there is no record of it using Workspace in the period we checked.
            </Typography>
          )}
          {state.value.rows.length > 0 && (
            // Metadata only -- `requestParams`/`responseBody` are the megabyte-scale payload,
            // linked to, never inlined. This list carries only what identifies each call.
            <Box component="ul" sx={{ listStyle: "none", m: 0, p: 0, display: "grid", gap: 0.75 }}>
              {state.value.rows.map((row) => (
                <Box
                  component="li"
                  key={row.id}
                  sx={{
                    display: "flex",
                    flexWrap: "wrap",
                    alignItems: "center",
                    gap: 1,
                    bgcolor: "background.paper",
                    border: 1,
                    borderColor: "divider",
                    borderRadius: 0.75,
                    px: 1.5,
                    py: 1,
                  }}
                >
                  <Chip label={evidenceApiLabel(row.api)} size="small" variant="outlined" />
                  <Box component="span" sx={{ fontFamily: "monospace", fontSize: "0.8125rem", flexGrow: 1, wordBreak: "break-all" }}>
                    {row.endpoint}
                  </Box>
                  {/* Spec 2026-11-20 §3.3: a public DNS lookup has no HTTP status (it is recorded as 0). */}
                  {row.api !== "dns" && (
                    <Box component="span" sx={{ typography: "caption", color: "text.secondary" }}>
                      HTTP {row.httpStatus}
                    </Box>
                  )}
                  <Box component="span" sx={{ typography: "caption", color: "text.secondary" }}>
                    {formatShortDateTime(row.fetchedAt)}
                  </Box>
                </Box>
              ))}
            </Box>
          )}
          {/* useFlexGap: Stack's default margins mis-indent the second link once it wraps. */}
          <Stack direction="row" useFlexGap spacing={2.5} sx={{ flexWrap: "wrap", rowGap: 1 }}>
            <Link href={evidenceBundleUrl(seatId, state.value.jobId)} target="_blank" rel="noopener noreferrer" underline="hover">
              View these responses in full <OpenInNewRoundedIcon sx={{ fontSize: 14, verticalAlign: "-2px" }} aria-hidden />
            </Link>
            <Link href={evidenceBundleUrl(seatId, state.value.jobId, "job")} target="_blank" rel="noopener noreferrer" underline="hover">
              View every response from this scan <OpenInNewRoundedIcon sx={{ fontSize: 14, verticalAlign: "-2px" }} aria-hidden />
            </Link>
          </Stack>
        </Stack>
      )}
    </Box>
  );
}

export default EvidenceDrawer;
