/**
 * Dashboard -- the two-stage paint and the state copy that carries the product's thesis
 * ("we stopped rather than guess"). See Task 22 brief.
 */
import { act, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import Dashboard from "./Dashboard";
import type { SavingsDto, ScanStatusDto } from "../api/types";

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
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

    render(<Dashboard jobId="job-1" />);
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

    render(<Dashboard jobId="job-1" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    expect(screen.getByText("5,334.20")).toBeVisible();
    expect(screen.getByText(/checking which seats have actually been used/i)).toBeVisible();
    expect(screen.queryByText(/dormant seats/i)).toBeNull();
  });

  it("writes the dormant movement in once dormancy completes (stage two)", async () => {
    let statusCall = 0;
    mockFetchByUrl({
      "/api/v1/scans/job-1/savings": () => jsonResponse(200, savingsDto({})),
      "/api/v1/scans/job-1": () => {
        statusCall += 1;
        const status = statusCall === 1 ? "ROSTER_READY" : "COMPLETE";
        return jsonResponse(
          200,
          statusDto({ status, committedMonthly: { minorUnits: 533420, currency: "EUR" } }),
        );
      },
    });

    render(<Dashboard jobId="job-1" />);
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
    expect(dormantRow).toHaveClass("dashboard__reconciliation__row--write-in");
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
      "/api/v1/scans/job-1": () =>
        jsonResponse(
          200,
          statusDto({ status: "COMPLETE", committedMonthly: { minorUnits: 533420, currency: "EUR" } }),
        ),
    });

    render(<Dashboard jobId="job-1" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    const dormantRow = screen.getByText(/dormant seats/i).closest("tr");
    expect(dormantRow).not.toHaveClass("dashboard__reconciliation__row--write-in");
  });

  it("marks a PARTIAL scan as under-evidenced", async () => {
    mockFetchByUrl({
      "/api/v1/scans/job-1/savings": () => jsonResponse(200, savingsDto({ status: "PARTIAL", degradedVerdictCount: 12 })),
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

    render(<Dashboard jobId="job-1" />);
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

    render(<Dashboard jobId="job-1" />);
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

    render(<Dashboard jobId="job-1" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    expect(screen.getByText(/this scan stopped before it finished\. start another\./i)).toBeVisible();
  });

  it("surfaces its own timeout when the scan never settles, without depending on the server", async () => {
    mockFetchByUrl({
      "/api/v1/scans/job-1": () => jsonResponse(200, statusDto({ status: "ROSTER_READY" })),
    });

    render(<Dashboard jobId="job-1" />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(10 * 60 * 1000 + 1);
    });

    expect(screen.getByText(/isn't responding/i)).toBeVisible();
  });

  it("starts a scan itself when no jobId is supplied (zero-friction: install, then see the number)", async () => {
    mockFetchByUrl({
      "/api/v1/scans/job-created": () => jsonResponse(200, statusDto({ status: "QUEUED" })),
      "/api/v1/scans": () => jsonResponse(202, { jobId: "job-created" }),
    });

    render(<Dashboard />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });

    expect(screen.getByText(/reading your directory/i)).toBeVisible();
    const calledUrls = vi.mocked(fetch).mock.calls.map((c) => c[0]);
    expect(calledUrls).toContain("/api/v1/scans");
  });
});
