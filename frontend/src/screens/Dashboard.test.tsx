/**
 * Dashboard -- the two-stage paint and the state copy that carries the product's thesis
 * ("we stopped rather than guess"). See Task 22 brief.
 *
 * Fix round: three states the poller can report that this screen previously left silently
 * stuck -- a session expiring mid-poll, the client-side deadline firing while `status` never
 * left `null` (the timeout branch was ordered AFTER the "still loading" check, making it
 * unreachable in exactly the case it exists for), and a failed savings fetch. All three are
 * tested explicitly below, because untested is how they were invisible the first time.
 */
import { act, fireEvent, render, screen, within } from "../test/render";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import Dashboard from "./Dashboard";
import type { SavingsDto, ScanStatusDto } from "../api/types";
import { billingDto, WithBilling } from "../test/billing";

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

function emptyResponse(status: number): Response {
  return new Response(null, { status });
}

function statusDto(overrides: Partial<ScanStatusDto>): ScanStatusDto {
  return {
    jobId: "job-1",
    status: "QUEUED",
    thresholdDays: 90,
    snapshotDate: null,
    seatCount: null,
    committedMonthly: null,
    unpricedSeatCount: null,
    degradedVerdictCount: 0,
    errorCode: null,
    ...overrides,
  };
}

function savingsDto(overrides: Partial<SavingsDto>): SavingsDto {
  return {
    jobId: "job-1",
    status: "COMPLETE",
    snapshotDate: "2026-09-16",
    currency: "EUR",
    realisableNow: { minorUnits: 91690, currency: "EUR" },
    realisableAtRenewal: null,
    renewalDate: null,
    planType: "FLEXIBLE",
    dormantSeatCount: 60,
    unpricedDormantSeatCount: 0,
    suspendedDormantSeatCount: 0,
    unknownSeatCount: 6,
    activeSeatCount: 250,
    byProvenance: {
      ADMIN_DECLARED: { minorUnits: 45000, currency: "EUR" },
      LIST_PRICE_ESTIMATE: { minorUnits: 46690, currency: "EUR" },
    },
    degradedVerdictCount: 0,
    pricedAt: "2026-09-16T08:00:00Z",
    lastLoginMisleadingCount: 0,
    ...overrides,
  };
}

function mockFetchByUrl(handlers: Record<string, () => Response>) {
  vi.mocked(fetch).mockImplementation(async (input: RequestInfo | URL) => {
    const url = typeof input === "string" ? input : input.toString();
    for (const [prefix, handler] of Object.entries(handlers)) {
      if (url.startsWith(prefix)) return handler();
    }
    throw new Error(`unhandled fetch: ${url}`);
  });
}

describe("Dashboard", () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.stubGlobal("fetch", vi.fn());
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it("shows the QUEUED copy while the roster has not loaded", async () => {
    mockFetchByUrl({
      "/api/v1/scans/job-1": () => jsonResponse(200, statusDto({ status: "QUEUED" })),
    });

    render(<Dashboard jobId="job-1" sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    expect(screen.getByText(/reading your directory/i)).toBeVisible();
  });

  it("paints committed spend at ROSTER_READY without the dormant movement (stage one)", async () => {
    mockFetchByUrl({
      "/api/v1/scans/job-1": () =>
        jsonResponse(
          200,
          statusDto({ status: "ROSTER_READY", committedMonthly: { minorUnits: 533420, currency: "EUR" } }),
        ),
    });

    render(<Dashboard jobId="job-1" sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    expect(screen.getByText("5,334.20")).toBeVisible();
    expect(screen.getByText(/checking which seats have actually been used/i)).toBeVisible();
    expect(screen.queryByText(/dormant seats/i)).toBeNull();
  });

  it("uses the tenant's own currency at stage one, not a hardcoded EUR", async () => {
    mockFetchByUrl({
      "/api/v1/scans/job-1": () =>
        jsonResponse(
          200,
          statusDto({ status: "ROSTER_READY", committedMonthly: { minorUnits: 250000, currency: "USD" } }),
        ),
    });

    render(<Dashboard jobId="job-1" sessionCurrency="USD" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    expect(screen.getByRole("columnheader", { name: "USD" })).toBeVisible();
  });

  it("writes the dormant movement in once dormancy completes (stage two)", async () => {
    let statusCall = 0;
    mockFetchByUrl({
      "/api/v1/scans/job-1/savings": () => jsonResponse(200, savingsDto({})),
      // Must precede the bare "/api/v1/scans/job-1" prefix below -- mockFetchByUrl matches the
      // first prefix that fits, and BriefCard fetches this once the dashboard reaches COMPLETE.
      "/api/v1/scans/job-1/brief": () => emptyResponse(404),
      "/api/v1/scans/job-1": () => {
        statusCall += 1;
        const status = statusCall === 1 ? "ROSTER_READY" : "COMPLETE";
        return jsonResponse(
          200,
          statusDto({ status, committedMonthly: { minorUnits: 533420, currency: "EUR" } }),
        );
      },
    });

    render(<Dashboard jobId="job-1" sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    expect(screen.queryByText(/dormant seats/i)).toBeNull();

    await act(async () => {
      await vi.advanceTimersByTimeAsync(2000);
    });
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    const dormantRow = screen.getByText(/dormant seats/i).closest("tr");
    expect(dormantRow).not.toBeNull();
    expect(dormantRow).toHaveAttribute("data-write-in", "true");
  });

  it("skips the write-in animation class under prefers-reduced-motion: reduce", async () => {
    vi.stubGlobal(
      "matchMedia",
      vi.fn().mockImplementation((query: string) => ({
        matches: query.includes("reduce"),
        media: query,
        addEventListener: vi.fn(),
        removeEventListener: vi.fn(),
      })),
    );

    mockFetchByUrl({
      "/api/v1/scans/job-1/savings": () => jsonResponse(200, savingsDto({})),
      "/api/v1/scans/job-1/brief": () => emptyResponse(404),
      "/api/v1/scans/job-1": () =>
        jsonResponse(
          200,
          statusDto({ status: "COMPLETE", committedMonthly: { minorUnits: 533420, currency: "EUR" } }),
        ),
    });

    render(<Dashboard jobId="job-1" sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    const dormantRow = screen.getByText(/dormant seats/i).closest("tr");
    expect(dormantRow).not.toHaveAttribute("data-write-in");
  });

  it("marks a PARTIAL scan as under-evidenced", async () => {
    mockFetchByUrl({
      "/api/v1/scans/job-1/savings": () =>
        jsonResponse(200, savingsDto({ status: "PARTIAL", degradedVerdictCount: 12 })),
      "/api/v1/scans/job-1/brief": () => emptyResponse(404),
      "/api/v1/scans/job-1": () =>
        jsonResponse(
          200,
          statusDto({
            status: "PARTIAL",
            committedMonthly: { minorUnits: 533420, currency: "EUR" },
            degradedVerdictCount: 12,
          }),
        ),
    });

    render(<Dashboard jobId="job-1" sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    expect(screen.getByText(/some usage reports were missing/i)).toBeVisible();
  });

  it("shows the FAILED copy and never a money figure when Google has no usage data", async () => {
    mockFetchByUrl({
      "/api/v1/scans/job-1": () =>
        jsonResponse(200, statusDto({ status: "FAILED", errorCode: "NO_USAGE_DATA" })),
    });

    render(<Dashboard jobId="job-1" sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    expect(
      screen.getByText(/google hasn't published usage data.*stopped rather than guess/i),
    ).toBeVisible();
    expect(screen.queryByText(/\b0\.00\b/)).toBeNull();
    expect(screen.queryByText(/monthly licence spend/i)).toBeNull();
  });

  it("shows the SCAN_ABANDONED copy distinctly", async () => {
    mockFetchByUrl({
      "/api/v1/scans/job-1": () =>
        jsonResponse(200, statusDto({ status: "FAILED", errorCode: "SCAN_ABANDONED" })),
    });

    render(<Dashboard jobId="job-1" sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    expect(screen.getByText(/this scan stopped before it finished/i)).toBeVisible();
    expect(screen.getByRole("button", { name: "Start a new scan" })).toBeVisible();
  });

  it("gives AUTH_FAILED a real way back: a link to connect again, not just the words", async () => {
    mockFetchByUrl({
      "/api/v1/scans/job-1": () => jsonResponse(200, statusDto({ status: "FAILED", errorCode: "AUTH_FAILED" })),
    });

    render(<Dashboard jobId="job-1" sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    expect(screen.getByRole("link", { name: /connect google workspace/i })).toHaveAttribute(
      "href",
      "/oauth2/authorize",
    );
    // Reconnecting is the only way past it; a new scan would fail the same way.
    expect(screen.queryByRole("button", { name: "Start a new scan" })).toBeNull();
  });

  it("starts a new scan from an abandoned one, forcing past reuse, and follows it", async () => {
    mockFetchByUrl({
      "/api/v1/scans/job-1": () => jsonResponse(200, statusDto({ status: "FAILED", errorCode: "SCAN_ABANDONED" })),
      "/api/v1/scans/job-2": () =>
        jsonResponse(
          200,
          statusDto({ jobId: "job-2", status: "ROSTER_READY", committedMonthly: { minorUnits: 533420, currency: "EUR" } }),
        ),
      "/api/v1/scans": () => jsonResponse(202, { jobId: "job-2", reused: false }),
    });

    render(<Dashboard jobId="job-1" sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    fireEvent.click(screen.getByRole("button", { name: "Start a new scan" }));
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    const post = vi.mocked(fetch).mock.calls.find((call) => call[1]?.method === "POST");
    expect(post?.[0]).toBe("/api/v1/scans");
    expect(JSON.parse(String(post?.[1]?.body))).toEqual({ force: true });
    expect(screen.getByText("5,334.20")).toBeVisible();
    expect(screen.queryByText(/stopped before it finished/i)).toBeNull();
  });

  it("hands a new scan to the caller that owns the poll, rather than polling it a second time", async () => {
    mockFetchByUrl({
      "/api/v1/scans": () => jsonResponse(202, { jobId: "job-2", reused: false }),
    });
    const onScanStarted = vi.fn();
    const poll = { data: statusDto({ status: "FAILED", errorCode: "SCAN_ABANDONED" }), error: null };

    render(<Dashboard jobId="job-1" poll={poll} onScanStarted={onScanStarted} sessionCurrency="EUR" />);
    fireEvent.click(screen.getByRole("button", { name: "Start a new scan" }));
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    expect(onScanStarted).toHaveBeenCalledWith("job-2");
    expect(vi.mocked(fetch).mock.calls.map((call) => String(call[0]))).toEqual(["/api/v1/scans"]);
  });

  it("a new scan refused because another admin connected says so and links to signing in", async () => {
    mockFetchByUrl({
      "/api/v1/scans": () => jsonResponse(409, { reason: "SIGN_IN_AGAIN" }),
    });
    const poll = { data: statusDto({ status: "FAILED", errorCode: "SCAN_ABANDONED" }), error: null };

    render(<Dashboard jobId="job-1" poll={poll} sessionCurrency="EUR" />);
    fireEvent.click(screen.getByRole("button", { name: "Start a new scan" }));
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    expect(screen.getByText(/another admin has connected this domain/i)).toBeVisible();
    expect(screen.getByRole("link", { name: "Sign in again" })).toHaveAttribute("href", "/oauth2/authorize");
    expect(screen.queryByText(/couldn't start a new scan/i)).toBeNull();
  });

  it("offers a new scan from the timeout too, and polls again even when it is the same stuck job", async () => {
    // A job still running answers the start with a 409 naming itself. Following that same id
    // must still poll again: the poll for it stopped when the deadline fired.
    let statusCalls = 0;
    mockFetchByUrl({
      "/api/v1/scans/job-1": () => {
        statusCalls += 1;
        return jsonResponse(200, statusDto({ status: "ROSTER_READY" }));
      },
      "/api/v1/scans": () =>
        jsonResponse(409, { jobId: "job-1", status: "ROSTER_READY", errorCode: "SCAN_IN_PROGRESS" }),
    });

    render(<Dashboard jobId="job-1" sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(10 * 60 * 1000 + 1);
    });
    expect(screen.getByText(/isn't responding/i)).toBeVisible();
    const callsAtTimeout = statusCalls;

    fireEvent.click(screen.getByRole("button", { name: "Start a new scan" }));
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    expect(statusCalls).toBe(callsAtTimeout + 1);
    expect(screen.queryByText(/isn't responding/i)).toBeNull();
    expect(screen.getByText(/checking which seats have actually been used/i)).toBeVisible();
  });

  it("says when a new scan can start when it is refused by the rate limit, rather than inviting a retry", async () => {
    mockFetchByUrl({
      "/api/v1/scans/job-1": () => jsonResponse(200, statusDto({ status: "FAILED", errorCode: "SCAN_ABANDONED" })),
      "/api/v1/scans": () =>
        new Response(JSON.stringify({ error: "SCAN_RATE_LIMITED" }), { status: 429, headers: { "Retry-After": "540" } }),
    });

    render(<Dashboard jobId="job-1" sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    fireEvent.click(screen.getByRole("button", { name: "Start a new scan" }));
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    expect(
      screen.getByText("A new scan can't start yet: there's a limit on how often scans can be started. Try again in about 9 minutes."),
    ).toBeVisible();
  });

  it("says so when a new scan could not be started at all", async () => {
    mockFetchByUrl({
      "/api/v1/scans/job-1": () => jsonResponse(200, statusDto({ status: "FAILED", errorCode: "SCAN_ABANDONED" })),
      "/api/v1/scans": () => emptyResponse(500),
    });

    render(<Dashboard jobId="job-1" sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    fireEvent.click(screen.getByRole("button", { name: "Start a new scan" }));
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    expect(screen.getByText(/couldn't start a new scan/i)).toBeVisible();
    expect(screen.getByRole("button", { name: "Start a new scan" })).toBeEnabled();
  });

  it.each([
    ["AUTH_FAILED", /google no longer accepts our access to your domain/i],
    ["AUTH_FAILED", /no longer a super admin/i],
    ["SCAN_SUPERSEDED", /replaced by the scan you started/i],
    ["SCAN_ERROR", /something went wrong on our side/i],
    ["SCAN_REJECTED", /something went wrong on our side/i],
  ])("says what a %s failure means, not that Google has no usage data", async (errorCode, copy) => {
    mockFetchByUrl({
      "/api/v1/scans/job-1": () => jsonResponse(200, statusDto({ status: "FAILED", errorCode })),
    });

    render(<Dashboard jobId="job-1" sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    expect(screen.getByText(copy)).toBeVisible();
    expect(screen.queryByText(/usage data/i)).toBeNull();
  });

  it("surfaces its own timeout when the scan never settles, without depending on the server", async () => {
    mockFetchByUrl({
      "/api/v1/scans/job-1": () => jsonResponse(200, statusDto({ status: "ROSTER_READY" })),
    });

    render(<Dashboard jobId="job-1" sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(10 * 60 * 1000 + 1);
    });

    expect(screen.getByText(/isn't responding/i)).toBeVisible();
  });

  it("surfaces its own timeout even when status never left null (every poll failed transiently) -- the reorder fix", async () => {
    // Fix round finding 2: the timeout check was previously ordered AFTER the "still loading"
    // check, so if every poll fails transiently for the full ten minutes, `status` never
    // leaves `null` and the branch that explains the timeout was unreachable. Every poll here
    // 500s, so `poll.data` (and therefore `status`) stays null for the whole ten minutes.
    mockFetchByUrl({
      "/api/v1/scans/job-1": () => emptyResponse(500),
    });

    render(<Dashboard jobId="job-1" sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(10 * 60 * 1000 + 1);
    });

    expect(screen.getByText(/isn't responding/i)).toBeVisible();
    expect(screen.queryByText(/reading your directory/i)).toBeNull();
  });

  it("offers a way back in when the session expires mid-poll, rather than freezing the last copy on screen", async () => {
    mockFetchByUrl({
      "/api/v1/scans/job-1": () => emptyResponse(401),
    });

    render(<Dashboard jobId="job-1" sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    expect(screen.getByText(/your session expired/i)).toBeVisible();
    expect(screen.getByRole("link", { name: /connect google workspace/i })).toHaveAttribute(
      "href",
      "/oauth2/authorize",
    );
  });

  it("explains a vanished scan rather than leaving the loading copy on screen with no poll in flight", async () => {
    // `notFound` stops the poller permanently, so nothing will ever arrive to replace the copy.
    // The assertion that matters is the second one: without its own branch this renders
    // "Reading your directory…" forever.
    mockFetchByUrl({
      "/api/v1/scans/job-1": () => emptyResponse(404),
    });

    render(<Dashboard jobId="job-1" sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    expect(screen.getByText(/can't find that scan/i)).toBeVisible();
    expect(screen.queryByText(/reading your directory/i)).toBeNull();
  });

  it("explains a failed savings fetch instead of silently rendering a reconciliation with no dormant movement", async () => {
    mockFetchByUrl({
      "/api/v1/scans/job-1/savings": () => emptyResponse(500),
      "/api/v1/scans/job-1": () =>
        jsonResponse(
          200,
          statusDto({ status: "COMPLETE", committedMonthly: { minorUnits: 533420, currency: "EUR" } }),
        ),
    });

    render(<Dashboard jobId="job-1" sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    expect(screen.getByText(/couldn't load its figures/i)).toBeVisible();
    expect(screen.queryByText(/monthly licence spend/i)).toBeNull();
  });

  it("offers the same way back in when the session expires on the savings fetch, not a generic failure", async () => {
    // The poller's 401 already had its reconnect prompt; the savings fetch's 401 fell into the
    // generic "couldn't load its figures", telling the admin to reload a page that would only
    // fail the same way.
    mockFetchByUrl({
      "/api/v1/scans/job-1/savings": () => emptyResponse(401),
      "/api/v1/scans/job-1": () =>
        jsonResponse(
          200,
          statusDto({ status: "COMPLETE", committedMonthly: { minorUnits: 533420, currency: "EUR" } }),
        ),
    });

    render(<Dashboard jobId="job-1" sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    expect(screen.getByText(/your session expired/i)).toBeVisible();
    expect(screen.getByRole("link", { name: /connect google workspace/i })).toHaveAttribute(
      "href",
      "/oauth2/authorize",
    );
    expect(screen.queryByText(/couldn't load its figures/i)).toBeNull();
  });

  it("starts a scan itself when no jobId is supplied (zero-friction: install, then see the number)", async () => {
    mockFetchByUrl({
      "/api/v1/scans/job-created": () => jsonResponse(200, statusDto({ status: "QUEUED" })),
      "/api/v1/scans": () => jsonResponse(202, { jobId: "job-created" }),
    });

    render(<Dashboard sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    expect(screen.getByText(/reading your directory/i)).toBeVisible();
    const calledUrls = vi.mocked(fetch).mock.calls.map((c) => c[0]);
    expect(calledUrls).toContain("/api/v1/scans");
  });

  /**
   * The failure half of the self-creating fallback above -- `App` always supplies a `jobId`
   * prop today (Task 23's ruling moved creation there), so this path only fires for a caller
   * that renders `Dashboard` standalone, but it is real, shipped code with its own distinct
   * copy, not a duplicate of `App`'s own creation-failure notice.
   */
  it("shows its own error notice when its self-started scan creation fails", async () => {
    mockFetchByUrl({
      "/api/v1/scans": () => emptyResponse(500),
    });

    render(<Dashboard sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    expect(screen.getByRole("alert")).toHaveTextContent(/could not start a scan/i);
    expect(screen.queryByText(/reading your directory/i)).toBeNull();
  });
  it("shows the renewal plan under the figures for an annual-commitment tenant", async () => {
    mockFetchByUrl({
      "/api/v1/scans/job-1/renewal-plan": () =>
        jsonResponse(200, {
          jobId: "job-1", status: "COMPLETE", state: "NEEDS_RENEWAL_DATE", renewalDate: null,
          daysToRenewal: null, atRenewalTotal: null, seats: [], listPriceOnAnnualPlan: false,
        }),
      "/api/v1/scans/job-1/savings": () =>
        jsonResponse(200, savingsDto({ planType: "ANNUAL_COMMITMENT", realisableNow: null, realisableAtRenewal: { minorUnits: 91690, currency: "EUR" } })),
      "/api/v1/scans/job-1/brief": () => emptyResponse(404),
      "/api/v1/scans/job-1": () => jsonResponse(200, statusDto({ status: "COMPLETE", committedMonthly: { minorUnits: 533420, currency: "EUR" } })),
    });

    render(<Dashboard jobId="job-1" sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    expect(screen.getByText(/add your renewal date to see which seats to release/i)).toBeVisible();
  });

  it("never asks for a renewal plan on a flexible plan", async () => {
    mockFetchByUrl({
      "/api/v1/scans/job-1/savings": () => jsonResponse(200, savingsDto({})),
      "/api/v1/scans/job-1/brief": () => emptyResponse(404),
      "/api/v1/scans/job-1": () => jsonResponse(200, statusDto({ status: "COMPLETE", committedMonthly: { minorUnits: 533420, currency: "EUR" } })),
    });

    render(<Dashboard jobId="job-1" sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    // Guard the guard: the savings did load.
    expect(vi.mocked(fetch).mock.calls.map((c) => String(c[0]))).toContain("/api/v1/scans/job-1/savings");
    expect(vi.mocked(fetch).mock.calls.map((c) => String(c[0]))).not.toContain("/api/v1/scans/job-1/renewal-plan");
    expect(screen.queryByText(/renewal plan|add your renewal date/i)).toBeNull();
  });

  it("offers the savings report as a PDF for this scan once the figure has loaded", async () => {
    mockFetchByUrl({
      "/api/v1/scans/job-1/savings": () => jsonResponse(200, savingsDto({})),
      "/api/v1/scans/job-1/brief": () => emptyResponse(404),
      "/api/v1/scans/job-1": () => jsonResponse(200, statusDto({ status: "COMPLETE", committedMonthly: { minorUnits: 533420, currency: "EUR" } })),
    });

    render(<Dashboard jobId="job-1" sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    const link = screen.getByRole("link", { name: /download report \(pdf\)/i });
    expect(link).toHaveAttribute("href", "/api/v1/scans/job-1/report.pdf");
  });

  it("offers no report before dormancy has produced a figure", async () => {
    mockFetchByUrl({
      "/api/v1/scans/job-1": () => jsonResponse(200, statusDto({ status: "ROSTER_READY", committedMonthly: { minorUnits: 533420, currency: "EUR" } })),
    });

    render(<Dashboard jobId="job-1" sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    expect(screen.getByText(/monthly licence spend/i)).toBeVisible();
    expect(screen.queryByRole("link", { name: /download report/i })).toBeNull();
  });

  it("never lets a slow or down Bedrock hold up the rest of the dashboard (review focus 3)", async () => {
    // BriefCard fetches on its own effect, independent of Reconciliation's savings fetch. A
    // `/brief` request that never settles -- Bedrock slow or down -- must never block the figures
    // the admin actually came for; the card itself should sit in its own loading state forever,
    // not an error, and not a spinner over the whole page.
    vi.mocked(fetch).mockImplementation(async (input: RequestInfo | URL) => {
      const url = typeof input === "string" ? input : input.toString();
      if (url.startsWith("/api/v1/scans/job-1/brief")) {
        return new Promise<Response>(() => {
          // Deliberately never resolves.
        });
      }
      if (url.startsWith("/api/v1/scans/job-1/savings")) {
        return jsonResponse(200, savingsDto({}));
      }
      if (url.startsWith("/api/v1/scans/job-1")) {
        return jsonResponse(
          200,
          statusDto({ status: "COMPLETE", committedMonthly: { minorUnits: 533420, currency: "EUR" } }),
        );
      }
      throw new Error(`unhandled fetch: ${url}`);
    });

    render(<Dashboard jobId="job-1" sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    // Reconciliation rendered its real figures even though `/brief` never settled.
    expect(within(screen.getByRole("table", { name: "Savings reconciliation" })).getByText(/monthly licence spend/i)).toBeVisible();
    // The card itself is still (silently) loading -- not an error, not blocking anything else.
    expect(screen.getByLabelText(/loading this week's actions/i)).toBeInTheDocument();
  });

  it("tells a free domain when its next free scan is, locks the PDF report and hides the banked card", async () => {
    mockFetchByUrl({
      "/api/v1/scans/job-1/savings": () => jsonResponse(200, savingsDto({})),
      "/api/v1/scans/job-1/brief": () => emptyResponse(404),
      "/api/v1/scans/job-1": () =>
        jsonResponse(200, statusDto({ status: "COMPLETE", committedMonthly: { minorUnits: 533420, currency: "EUR" } })),
    });
    const openPlan = vi.fn();
    render(
      <WithBilling billing={billingDto({ nextFreeScanAt: "2026-11-09T10:00:00Z" })} openPlan={openPlan}>
        <Dashboard jobId="job-1" sessionCurrency="EUR" />
      </WithBilling>,
    );
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    expect(screen.getByText("Your next free scan is on 9 November 2026. Paid scans any time.")).toBeVisible();
    expect(screen.queryByRole("link", { name: /download report \(pdf\)/i })).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "Download report (PDF), part of WorkspaceRadar Paid" }));
    expect(openPlan).toHaveBeenCalledOnce();
    expect(vi.mocked(fetch).mock.calls.map((c) => String(c[0]))).not.toContain("/api/v1/history");
  });

  it.each([
    ["while a scan is running", statusDto({ status: "QUEUED" })],
    ["when the scan failed", statusDto({ status: "FAILED", errorCode: "NO_USAGE_DATA" })],
  ])("shows the 30 days' notice %s", async (_label, status) => {
    mockFetchByUrl({ "/api/v1/scans/job-1": () => jsonResponse(200, status) });
    render(
      <WithBilling billing={billingDto({ chargesFrom: "2026-11-15" })}>
        <Dashboard jobId="job-1" sessionCurrency="EUR" />
      </WithBilling>,
    );
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    expect(screen.getByText(/From 15 November 2026, WorkspaceRadar has a paid plan/)).toBeVisible();
  });

  it("explains a used free scan when Start a new scan is refused", async () => {
    mockFetchByUrl({
      "/api/v1/scans/job-1": () => jsonResponse(200, statusDto({ status: "FAILED", errorCode: "SCAN_ABANDONED" })),
      "/api/v1/scans": () =>
        jsonResponse(402, { reason: "FREE_SCAN_USED", nextFreeScanAt: "2026-11-09T10:00:00Z", latestJobId: "job-0" }),
    });
    render(
      <WithBilling billing={billingDto()}>
        <Dashboard jobId="job-1" sessionCurrency="EUR" />
      </WithBilling>,
    );
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    fireEvent.click(screen.getByRole("button", { name: "Start a new scan" }));
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    expect(screen.getByText("Your next free scan is on 9 November 2026. Paid scans any time.")).toBeVisible();
    expect(screen.getByRole("button", { name: "Upgrade" })).toBeVisible();
  });

  it("says when the next free scan is when Start a new scan is refused with neither a date nor a scan", async () => {
    mockFetchByUrl({
      "/api/v1/scans/job-1": () => jsonResponse(200, statusDto({ status: "FAILED", errorCode: "SCAN_ABANDONED" })),
      "/api/v1/scans": () => jsonResponse(402, { reason: "FREE_SCAN_USED" }),
    });
    render(<Dashboard jobId="job-1" sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    fireEvent.click(screen.getByRole("button", { name: "Start a new scan" }));
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    expect(screen.getByText("The free scan of the last 30 days is used. Paid scans any time.")).toBeVisible();
  });

  it("says the free scan is used when starting one is refused with neither a date nor a scan", async () => {
    mockFetchByUrl({ "/api/v1/scans": () => jsonResponse(402, { reason: "FREE_SCAN_USED" }) });
    render(<Dashboard sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    expect(screen.getByText("The free scan of the last 30 days is used. Paid scans any time.")).toBeVisible();
    expect(screen.queryByText(/could not start a scan/i)).toBeNull();
  });

  it("never locks the PDF report with no billing state", async () => {
    mockFetchByUrl({
      "/api/v1/scans/job-1/savings": () => jsonResponse(200, savingsDto({})),
      "/api/v1/scans/job-1/brief": () => emptyResponse(404),
      "/api/v1/scans/job-1": () => jsonResponse(200, statusDto({ status: "COMPLETE", committedMonthly: { minorUnits: 533420, currency: "EUR" } })),
    });
    render(<Dashboard jobId="job-1" sessionCurrency="EUR" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    expect(screen.getByRole("link", { name: /download report \(pdf\)/i })).toBeVisible();
  });
});
