/**
 * App -- the minimal state machine on the session response (Task 21 flagged this unwired; Task
 * 22 brief: "Unauthenticated -> Connect; authenticated -> Dashboard"). No router library.
 *
 * Fix round finding 3: the authenticated-path test previously asserted only the ABSENCE of the
 * Connect link. That passes if `App` renders `null`, throws to an empty tree, or -- as was
 * actually happening -- renders `Dashboard` in its error state, because the mock returned the
 * session DTO for every URL, so `Dashboard`'s own scan-creation POST parsed that body as a
 * `ScanCreatedDto` with no `jobId` and fell straight into "We could not start a scan." The test
 * was green while the path it names was broken -- the fourth guard in this project shaped that
 * way (see CLAUDE.md's fix-round history: a log guard that only captured INFO, a savings guard
 * blocklisting three literal names, a locale guard requiring empty parentheses). Fixed two ways:
 * the mock now routes by URL so the scan-creation POST gets a real `ScanCreatedDto`, and the
 * assertion is POSITIVE -- a real, working Dashboard element -- not an absence.
 */
import { act, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import App from "./App";

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

function emptyResponse(status: number): Response {
  return new Response(null, { status });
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

describe("App", () => {
  beforeEach(() => {
    vi.stubGlobal("fetch", vi.fn());
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("shows Connect when the session is unauthenticated", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(emptyResponse(401));

    await act(async () => {
      render(<App />);
    });

    expect(screen.getByRole("link", { name: /connect google workspace/i })).toBeVisible();
  });

  it("reaches a working Dashboard when the session is authenticated -- not just an absent Connect link", async () => {
    mockFetchByUrl({
      "/api/v1/session": () =>
        jsonResponse(200, {
          tenantId: "tenant-1",
          adminEmail: "admin@example.com",
          primaryDomain: "example.com",
          currency: "USD",
          planType: "FLEXIBLE",
          renewalDate: null,
        }),
      "/api/v1/scans/job-1": () =>
        jsonResponse(200, {
          jobId: "job-1",
          status: "ROSTER_READY",
          thresholdDays: 90,
          snapshotDate: null,
          seatCount: 316,
          committedMonthly: { minorUnits: 250000, currency: "USD" },
          unpricedSeatCount: 0,
          degradedVerdictCount: 0,
          errorCode: null,
        }),
      "/api/v1/scans": () => jsonResponse(202, { jobId: "job-1" }),
    });

    render(<App />);

    // Positive assertion: the session's own currency (USD, not a hardcoded EUR) reaching the
    // reconciliation header proves the whole chain actually ran -- session fetch, Dashboard's
    // own scan creation, the poller, and Reconciliation's render -- not merely that Connect
    // didn't render.
    expect(await screen.findByRole("columnheader", { name: "USD" })).toBeVisible();
    expect(await screen.findByText("2,500.00")).toBeVisible();
    expect(screen.queryByRole("link", { name: /connect google workspace/i })).toBeNull();
  });
});
