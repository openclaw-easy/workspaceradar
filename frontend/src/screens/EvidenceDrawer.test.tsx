/**
 * EvidenceDrawer -- Rule 9's surface (Task 24 brief): the modal that answers "why do you say
 * this seat is dormant?" with the actual per-report signals behind the verdict, plus a link to
 * the raw Google evidence bundle rather than the bundle itself.
 *
 * RULING on the brief's own test sketch: it mocked a flat `{ signalKey, reportDate,
 * lastActiveAt, sampled, fetched }` signal shape that has never existed on the wire. The real
 * DTO (`SeatSignalsDto` in `../api/types.ts`) is date-major: `sampledDates: SampledDateDto[]`,
 * each carrying its own `fetched: boolean` and a `signals: SignalDto[]` that is empty exactly
 * when `fetched` is false. `fetched`/`signals` are two different SHAPES on purpose -- "absence
 * of data is not absence of activity" -- so every test below builds `SeatSignalsDto` fixtures
 * and the component renders off `fetched`, never off `signals.length === 0` alone. The brief's
 * two required strings stand verbatim; only the fixture shape changes.
 */
import { act, render, screen, within } from "../test/render";
import userEvent from "@testing-library/user-event";
import { useState } from "react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { DORMANCY_COVERAGE_NOTE } from "../lib/copy";
import EvidenceDrawer from "./EvidenceDrawer";
import type { JobEvidenceDto, SeatSignalsDto } from "../api/types";

function seatSignals(overrides: Partial<SeatSignalsDto>): SeatSignalsDto {
  return {
    seatId: "seat-1",
    jobId: "job-1",
    primaryEmail: "a.person@example.com",
    state: "DORMANT",
    confidence: "HIGH",
    daysInactive: 120,
    lastActivityAt: "2026-05-20T09:00:00Z",
    determiningSignal: "gmail:timestamp_last_interaction",
    sampledDates: [
      {
        reportDate: "2026-08-17",
        fetched: true,
        partial: false,
        signals: [
          { signalKey: "gmail:timestamp_last_interaction", lastActiveAt: "2026-08-16T10:00:00Z" },
        ],
      },
    ],
    mailAppSignalsRead: true,
    why: "Dormant: no activity signal in the last 120 days.",
    ...overrides,
  };
}

function jobEvidence(overrides: Partial<JobEvidenceDto>): JobEvidenceDto {
  return {
    seatId: "seat-1",
    jobId: "job-1",
    page: 0,
    size: 20,
    totalCount: 2,
    scopedToSeat: true,
    rows: [
      {
        id: "row-1",
        api: "reports",
        endpoint: "/admin/reports/v1/usage/users/all/dates/2026-08-17",
        requestParams: { userKey: "all" },
        responseBody: { usageReports: [] },
        httpStatus: 200,
        fetchedAt: "2026-08-18T02:00:00Z",
      },
    ],
    ...overrides,
  };
}

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

function emptyResponse(status: number): Response {
  return new Response(null, { status });
}

function mockFetchResponses(signals: SeatSignalsDto, evidence: JobEvidenceDto) {
  vi.mocked(fetch).mockImplementation(async (input) => {
    const url = typeof input === "string" ? input : input.toString();
    if (url.includes("/signals")) return jsonResponse(200, signals);
    if (url.includes("/evidence")) return jsonResponse(200, evidence);
    throw new Error(`EvidenceDrawer.test.tsx: unexpected fetch to ${url}`);
  });
}

describe("EvidenceDrawer", () => {
  beforeEach(() => {
    vi.stubGlobal("fetch", vi.fn());
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("shows the signals behind the verdict, per sample date", async () => {
    const signals = seatSignals({
      // Distinct from the summary's own `determiningSignal` fixture value, so the two later
      // assertions on signal keys can't accidentally match the summary row too.
      determiningSignal: "drive:timestamp_last_activity",
      sampledDates: [
        {
          reportDate: "2026-08-17",
          fetched: true,
          partial: false,
          signals: [
            { signalKey: "gmail:timestamp_last_interaction", lastActiveAt: "2026-08-16T10:00:00Z" },
          ],
        },
        {
          reportDate: "2026-07-18",
          fetched: true,
          partial: false,
          signals: [
            { signalKey: "calendar:timestamp_last_event", lastActiveAt: "2026-07-01T08:00:00Z" },
          ],
        },
      ],
    });
    mockFetchResponses(signals, jobEvidence({}));

    await act(async () => {
      render(<EvidenceDrawer seatId="seat-1" onClose={vi.fn()} />);
    });

    expect(await screen.findByText(/17 aug/i)).toBeVisible();
    expect(screen.getByText(/18 jul/i)).toBeVisible();
    expect(screen.getByText("gmail:timestamp_last_interaction")).toBeVisible();
    expect(screen.getByText("calendar:timestamp_last_event")).toBeVisible();
  });

  it("shows the signals' why text as a paragraph under the heading", async () => {
    mockFetchResponses(seatSignals({ why: "Dormant: no activity signal in the last 120 days." }), jobEvidence({}));

    await act(async () => {
      render(<EvidenceDrawer seatId="seat-1" onClose={vi.fn()} />);
    });

    expect(await screen.findByText("Dormant: no activity signal in the last 120 days.")).toBeVisible();
  });

  it("names a mail-app signal beside its key, and says when mail-app use could not be read", async () => {
    mockFetchResponses(
      seatSignals({
        mailAppSignalsRead: false,
        sampledDates: [
          { reportDate: "2026-09-16", fetched: true, partial: false, signals: [{ signalKey: "gmail:timestamp_last_imap", lastActiveAt: "2026-09-10T08:00:00Z" }] },
        ],
      }),
      jobEvidence({}),
    );
    await act(async () => {
      render(<EvidenceDrawer seatId="seat-1" onClose={vi.fn()} />);
    });
    expect(await screen.findByText("gmail:timestamp_last_imap")).toBeVisible();
    expect(screen.getByText("Mail app (IMAP)")).toBeVisible();
    expect(screen.getByText("Mail-app use (IMAP, POP, web) could not be read on this scan.")).toBeVisible();
  });

  it("says nothing about mail apps when this scan read them", async () => {
    mockFetchResponses(seatSignals({ mailAppSignalsRead: true }), jobEvidence({}));
    await act(async () => {
      render(<EvidenceDrawer seatId="seat-1" onClose={vi.fn()} />);
    });
    await screen.findByText("Signals sampled, by report date");
    expect(screen.queryByText(/could not be read on this scan/)).toBeNull();
  });

  it("states which apps the verdict could and could not see", async () => {
    mockFetchResponses(seatSignals({}), jobEvidence({}));
    await act(async () => {
      render(<EvidenceDrawer seatId="seat-1" onClose={vi.fn()} />);
    });
    // B2: Google's user usage report has no Calendar or Meet activity. Someone who only joins
    // meetings can look inactive, and the admin must be told before acting on the verdict.
    expect(await screen.findByText(DORMANCY_COVERAGE_NOTE)).toBeVisible();
  });

  it("marks a DEGRADED verdict as degraded, in visible text next to the state", async () => {
    // Final whole-branch review, important 7. Every fixture in this file used
    // `confidence: "HIGH"`, so `CONFIDENCE_NOTE.DEGRADED` was never exercised once -- and line
    // coverage never noticed, because a `Record` lookup is a single covered line whichever key
    // it reads. That is coverage hiding an untested surface, not coverage.
    mockFetchResponses(
      seatSignals({ state: "DORMANT", confidence: "DEGRADED" }),
      jobEvidence({}),
    );

    await act(async () => {
      render(<EvidenceDrawer seatId="seat-1" onClose={vi.fn()} />);
    });

    const state = await screen.findByText(/degraded confidence/i);
    expect(state).toBeVisible();
    expect(state).toHaveTextContent(/some reports were missing/i);
    // The verdict is still stated -- the note qualifies it, it does not replace it.
    expect(state).toHaveTextContent(/dormant/i);
    // User-visible copy uses a real em dash, never the source-comment `--` convention.
    expect(state.textContent).not.toContain("--");
  });

  it("says nothing about degraded confidence on a HIGH-confidence verdict", async () => {
    mockFetchResponses(seatSignals({ state: "DORMANT", confidence: "HIGH" }), jobEvidence({}));

    await act(async () => {
      render(<EvidenceDrawer seatId="seat-1" onClose={vi.fn()} />);
    });

    expect(await screen.findByText("Dormant")).toBeVisible();
    expect(screen.queryByText(/degraded confidence/i)).toBeNull();
  });

  it("never presents a verdict as evidenced when every sampled report went unfetched", async () => {
    // The case where "absence of data is not absence of activity" is most likely to be
    // misrendered as a confident verdict: not one report in the window was actually fetched.
    mockFetchResponses(
      seatSignals({
        state: "UNKNOWN",
        confidence: "DEGRADED",
        daysInactive: null,
        lastActivityAt: null,
        determiningSignal: null,
        sampledDates: [
          { reportDate: "2026-08-17", fetched: false, partial: false, signals: [] },
          { reportDate: "2026-07-18", fetched: false, partial: false, signals: [] },
          { reportDate: "2026-06-19", fetched: false, partial: false, signals: [] },
        ],
      }),
      jobEvidence({}),
    );

    await act(async () => {
      render(<EvidenceDrawer seatId="seat-1" onClose={vi.fn()} />);
    });

    await screen.findByText(/17 aug/i);

    // Every one of the three dates says so, in as many words -- not one is allowed to render
    // as a report that came back empty.
    const unfetched = screen.getAllByText(/google returned no data for this date/i);
    expect(unfetched).toHaveLength(3);
    expect(screen.queryByText(/returned no signals to sample/i)).toBeNull();
    expect(screen.queryByText(/no activity in this report/i)).toBeNull();

    // And the verdict itself is UNKNOWN with the degraded note, never a confident one.
    expect(screen.getByText(/unknown/i)).toHaveTextContent(/degraded confidence/i);
    expect(screen.queryByText("Dormant")).toBeNull();

    // Every date carries `data-fetched="false"` -- the shape, not a sentinel derived from an
    // empty `signals` array.
    const dates = Array.from(document.querySelectorAll("[data-report-date]"));
    expect(dates).toHaveLength(3);
    expect(dates.every((date) => date.getAttribute("data-fetched") === "false")).toBe(true);
  });

  it("distinguishes a date that was never fetched from a date with no activity", async () => {
    // The distinction the whole product rests on: absence of data is not absence of activity.
    // A third row (fetched, but genuinely zero signals) is included deliberately: without it, a
    // buggy implementation that reads `signals.length === 0` instead of `fetched` would produce
    // byte-identical output for just the two rows the brief's own sketch used, because for a
    // *real* API response `fetched === false` always implies `signals === []` -- the two
    // conditions only diverge on this third, fetched-but-empty row. See the mutation evidence in
    // the task report: this exact swap was tried against the two-row version of this test and it
    // stayed green.
    const signals = seatSignals({
      sampledDates: [
        {
          reportDate: "2026-08-17",
          fetched: true,
          partial: false,
          signals: [{ signalKey: "gmail:timestamp_last_interaction", lastActiveAt: null }],
        },
        {
          reportDate: "2026-07-18",
          fetched: false,
          partial: false,
          signals: [],
        },
        {
          reportDate: "2026-06-19",
          fetched: true,
          partial: false,
          signals: [],
        },
      ],
    });
    mockFetchResponses(signals, jobEvidence({}));

    await act(async () => {
      render(<EvidenceDrawer seatId="seat-1" onClose={vi.fn()} />);
    });

    await screen.findByText(/no activity in this report/i);

    const fetchedNoActivity = document.querySelector('[data-report-date="2026-08-17"]') as HTMLElement;
    const neverFetched = document.querySelector('[data-report-date="2026-07-18"]') as HTMLElement;
    const fetchedNoSignals = document.querySelector('[data-report-date="2026-06-19"]') as HTMLElement;
    expect(fetchedNoActivity).not.toBeNull();
    expect(neverFetched).not.toBeNull();
    expect(fetchedNoSignals).not.toBeNull();

    expect(within(fetchedNoActivity).getByText(/no activity in this report/i)).toBeVisible();
    expect(within(neverFetched).getByText(/google returned no data for this date/i)).toBeVisible();

    // Neither of the other two rows may borrow either message -- a fetched-but-empty report is
    // its own third state, not a re-spelling of "never fetched".
    expect(within(fetchedNoSignals).queryByText(/returned no data/i)).toBeNull();
    expect(within(neverFetched).queryByText(/no activity/i)).toBeNull();
    expect(within(fetchedNoActivity).queryByText(/returned no data/i)).toBeNull();
  });

  it("marks a partly landed report, and never calls a signal missing from it 'no activity'", async () => {
    // Live scan, 2026-10-13: Google flagged Gmail as not landed on every date. The activity such a
    // report shows is real; a signal with none may just not have arrived yet.
    const signals = seatSignals({
      sampledDates: [
        {
          reportDate: "2026-10-10",
          fetched: true,
          partial: true,
          signals: [
            { signalKey: "accounts:last_login_time", lastActiveAt: "2026-10-10T21:25:32Z" },
            { signalKey: "gmail:num_emails_sent", lastActiveAt: null },
          ],
        },
        {
          reportDate: "2026-09-10",
          fetched: true,
          partial: false,
          signals: [{ signalKey: "gmail:num_emails_sent", lastActiveAt: null }],
        },
      ],
    });
    mockFetchResponses(signals, jobEvidence({}));

    await act(async () => {
      render(<EvidenceDrawer seatId="seat-1" onClose={vi.fn()} />);
    });

    await screen.findByText(/none shown \(report incomplete\)/i);

    const partial = document.querySelector('[data-report-date="2026-10-10"]') as HTMLElement;
    const complete = document.querySelector('[data-report-date="2026-09-10"]') as HTMLElement;
    expect(partial).toHaveAttribute("data-partial", "true");
    expect(within(partial).getByText(/google marked this report incomplete/i)).toBeVisible();
    expect(within(partial).getByText(/none shown \(report incomplete\)/i)).toBeVisible();
    expect(within(partial).queryByText(/no activity in this report/i)).toBeNull();

    // A fully landed report keeps its plain "no activity" -- there, it is a finding.
    expect(complete).toHaveAttribute("data-partial", "false");
    expect(within(complete).queryByText(/google marked this report incomplete/i)).toBeNull();
    expect(within(complete).getByText(/no activity in this report/i)).toBeVisible();
  });

  it("links to the raw Google responses behind the scan, rather than inlining them", async () => {
    const evidence = jobEvidence({ jobId: "job-1", totalCount: 4 });
    mockFetchResponses(seatSignals({}), evidence);

    await act(async () => {
      render(<EvidenceDrawer seatId="seat-1" onClose={vi.fn()} />);
    });

    // Two links, and they must not be confused: the default shows only the responses that name
    // this seat; the second is the whole scan's bundle, labelled as such.
    const mine = await screen.findByRole("link", { name: /view these responses in full/i });
    const whole = screen.getByRole("link", { name: /every response from this scan/i });
    expect(new URL(mine.getAttribute("href")!, "http://localhost").searchParams.get("scope")).toBe("seat");
    expect(new URL(whole.getAttribute("href")!, "http://localhost").searchParams.get("scope")).toBe("job");
    expect(mine.getAttribute("href")).toContain("/api/v1/seats/seat-1/evidence");
    // The bundle's own payload (potentially megabytes) never lands in the DOM as text.
    expect(screen.queryByText(JSON.stringify(evidence.rows[0].responseBody))).toBeNull();
    expect(screen.queryByText(JSON.stringify(evidence.rows[0].requestParams))).toBeNull();
  });

  it("counts the responses that name this seat, not every call the scan made", async () => {
    mockFetchResponses(seatSignals({}), jobEvidence({ totalCount: 3 }));

    await act(async () => {
      render(<EvidenceDrawer seatId="seat-1" onClose={vi.fn()} />);
    });

    expect(await screen.findByText(/3 Google responses name this seat/i)).toBeVisible();
    // The old sentence claimed a whole-job count was "behind this verdict", which was not true.
    expect(document.body.textContent).not.toMatch(/behind this verdict/i);
  });

  it("states plainly when no usage report mentions the seat", async () => {
    const onlyRoster = jobEvidence({
      totalCount: 2,
      rows: [
        { id: "d", api: "directory", endpoint: "users.list", requestParams: {}, responseBody: {}, httpStatus: 200, fetchedAt: "2026-09-16T02:00:00Z" },
        { id: "l", api: "licensing", endpoint: "licenseAssignments.listForProduct", requestParams: {}, responseBody: {}, httpStatus: 200, fetchedAt: "2026-09-16T02:00:00Z" },
      ],
    });
    mockFetchResponses(seatSignals({}), onlyRoster);

    await act(async () => {
      render(<EvidenceDrawer seatId="seat-1" onClose={vi.fn()} />);
    });

    expect(await screen.findByText(/no usage report from google mentions this seat/i)).toBeVisible();
  });

  it("does not claim an absence from a partial page", async () => {
    // Two rows on screen, neither a usage report -- but the total says there are 30. The rest
    // could well include one, so saying "no usage report mentions this seat" would be a claim
    // made from missing data. That conflation is the one this whole drawer exists to refuse.
    const partial = jobEvidence({
      totalCount: 30,
      rows: [
        { id: "d", api: "directory", endpoint: "users.list", requestParams: {}, responseBody: {}, httpStatus: 200, fetchedAt: "2026-09-16T02:00:00Z" },
        { id: "l", api: "licensing", endpoint: "licenseAssignments.listForProduct", requestParams: {}, responseBody: {}, httpStatus: 200, fetchedAt: "2026-09-16T02:00:00Z" },
      ],
    });
    mockFetchResponses(seatSignals({}), partial);

    await act(async () => {
      render(<EvidenceDrawer seatId="seat-1" onClose={vi.fn()} />);
    });

    await screen.findByText(/30 Google responses name this seat/i);
    expect(screen.queryByText(/no usage report from google mentions this seat/i)).toBeNull();
  });

  it("labels a public DNS lookup Public DNS, with no HTTP status (spec 2026-11-20 §3.3)", async () => {
    const withDns = jobEvidence({
      totalCount: 2,
      rows: [
        { id: "n", api: "dns", endpoint: "TXT _dmarc.example.com", requestParams: {}, responseBody: {}, httpStatus: 0, fetchedAt: "2026-09-16T02:00:00Z" },
        { id: "d", api: "directory", endpoint: "users.list", requestParams: {}, responseBody: {}, httpStatus: 200, fetchedAt: "2026-09-16T02:00:00Z" },
      ],
    });
    mockFetchResponses(seatSignals({}), withDns);

    await act(async () => {
      render(<EvidenceDrawer seatId="seat-1" onClose={vi.fn()} />);
    });

    const dnsRow = (await screen.findByText("TXT _dmarc.example.com")).closest("li") as HTMLElement;
    expect(within(dnsRow).getByText("Public DNS")).toBeVisible();
    expect(dnsRow).not.toHaveTextContent(/HTTP/);
    const directoryRow = screen.getByText("users.list").closest("li") as HTMLElement;
    expect(directoryRow).toHaveTextContent("HTTP 200");
  });

  it("does not claim an absence when a usage report is present", async () => {
    mockFetchResponses(seatSignals({}), jobEvidence({}));

    await act(async () => {
      render(<EvidenceDrawer seatId="seat-1" onClose={vi.fn()} />);
    });

    await screen.findByText(/Google responses? names? this seat/i);
    expect(screen.queryByText(/no usage report from google mentions this seat/i)).toBeNull();
  });

  /**
   * The signals fetch and the evidence-bundle fetch each carry their own independent error
   * state (`LoadState<T>`'s `"error"` member) -- neither had ever actually been driven to
   * `"error"` by a test, so the two distinct notices below were unverified copy.
   */
  it("shows a notice, not a blank section, when the signals fetch fails", async () => {
    vi.mocked(fetch).mockImplementation(async (input) => {
      const url = typeof input === "string" ? input : input.toString();
      if (url.includes("/signals")) return emptyResponse(500);
      if (url.includes("/evidence")) return jsonResponse(200, jobEvidence({}));
      throw new Error(`EvidenceDrawer.test.tsx: unexpected fetch to ${url}`);
    });

    await act(async () => {
      render(<EvidenceDrawer seatId="seat-1" onClose={vi.fn()} />);
    });

    expect(await screen.findByText(/couldn't load the signal trail/i)).toBeVisible();
  });

  it("shows a notice, not a blank section, when the evidence-bundle fetch fails", async () => {
    vi.mocked(fetch).mockImplementation(async (input) => {
      const url = typeof input === "string" ? input : input.toString();
      if (url.includes("/signals")) return jsonResponse(200, seatSignals({}));
      if (url.includes("/evidence")) return emptyResponse(500);
      throw new Error(`EvidenceDrawer.test.tsx: unexpected fetch to ${url}`);
    });

    await act(async () => {
      render(<EvidenceDrawer seatId="seat-1" onClose={vi.fn()} />);
    });

    expect(await screen.findByText(/couldn't load the evidence bundle/i)).toBeVisible();
  });

  /**
   * The backdrop's own `onClick={onClose}` (clicking outside the dialog closes it) needs the
   * dialog panel to `stopPropagation`, or every click anywhere inside the drawer -- the Close
   * button included, ironically the one place it must NOT fire twice -- would bubble up and
   * close it too. Never exercised: no test had clicked inside the panel itself before.
   */
  it("does not close when a click inside the panel bubbles, only stopPropagation makes that true", async () => {
    mockFetchResponses(seatSignals({}), jobEvidence({}));
    const onClose = vi.fn();
    const user = userEvent.setup();

    await act(async () => {
      render(<EvidenceDrawer seatId="seat-1" onClose={onClose} />);
    });

    const heading = await screen.findByRole("heading", { name: "Evidence", level: 2 });
    await user.click(heading);

    expect(onClose).not.toHaveBeenCalled();
  });

  it("shows a plain notice and no link when the seat has never been judged by any scan", async () => {
    mockFetchResponses(seatSignals({}), jobEvidence({ jobId: null, rows: [], totalCount: 0 }));

    await act(async () => {
      render(<EvidenceDrawer seatId="seat-1" onClose={vi.fn()} />);
    });

    expect(await screen.findByText(/never been judged/i)).toBeVisible();
    expect(screen.queryByRole("link", { name: /raw evidence/i })).toBeNull();
  });

  it("traps focus and restores it to the trigger on close", async () => {
    function Harness() {
      const [open, setOpen] = useState(false);
      return (
        <>
          <button type="button" onClick={() => setOpen(true)}>
            Open evidence
          </button>
          {open && <EvidenceDrawer seatId="seat-1" onClose={() => setOpen(false)} />}
        </>
      );
    }

    mockFetchResponses(seatSignals({}), jobEvidence({}));

    const user = userEvent.setup();
    render(<Harness />);

    const trigger = screen.getByRole("button", { name: /open evidence/i });
    await user.click(trigger);

    const dialog = await screen.findByRole("dialog");
    expect(dialog).toHaveAttribute("aria-modal", "true");
    expect(dialog.contains(document.activeElement)).toBe(true);

    // Both directions, against the dialog's REAL focusable order rather than its buttons alone:
    // the evidence-bundle link is focusable too and sorts after every button, so a
    // getAllByRole("button") list would have put the wrap test on the wrong element and passed
    // whether or not the trap fired. Assert the exact landing element, not merely that focus
    // stayed inside -- "still somewhere in the dialog" is true even when the trap does nothing.
    const focusables = Array.from(
      dialog.querySelectorAll<HTMLElement>(
        'a[href], button:not([disabled]), [tabindex]:not([tabindex="-1"])',
      ),
    );
    expect(focusables.length).toBeGreaterThan(1);
    const firstFocusable = focusables[0];
    const lastFocusable = focusables[focusables.length - 1];

    lastFocusable.focus();
    await user.tab();
    expect(document.activeElement).toBe(firstFocusable);

    firstFocusable.focus();
    await user.tab({ shift: true });
    expect(document.activeElement).toBe(lastFocusable);

    await user.keyboard("{Escape}");

    expect(screen.queryByRole("dialog")).toBeNull();
    expect(trigger).toHaveFocus();
  });

  it("shows a dash for a null determining signal rather than blank or a real-looking value", async () => {
    mockFetchResponses(seatSignals({ determiningSignal: null }), jobEvidence({}));

    await act(async () => {
      render(<EvidenceDrawer seatId="seat-1" onClose={vi.fn()} />);
    });

    expect(await screen.findByText("—")).toBeVisible();
  });

  it("shows a message rather than an empty section when sampledDates is empty", async () => {
    mockFetchResponses(seatSignals({ sampledDates: [] }), jobEvidence({}));

    await act(async () => {
      render(<EvidenceDrawer seatId="seat-1" onClose={vi.fn()} />);
    });

    expect(await screen.findByText(/no reports have been sampled/i)).toBeVisible();
  });
});
