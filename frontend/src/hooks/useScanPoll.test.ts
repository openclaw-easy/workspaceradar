import { act, renderHook } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { useScanPoll } from "./useScanPoll";
import type { ScanStatusDto } from "../api/types";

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

describe("useScanPoll", () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.stubGlobal("fetch", vi.fn());
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it("polls GET /api/v1/scans/{id} immediately, then every 2 seconds while non-terminal", async () => {
    vi.mocked(fetch).mockImplementation(async () => jsonResponse(200, statusDto({ status: "QUEUED" })));

    renderHook(() => useScanPoll("job-1"));

    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    expect(fetch).toHaveBeenCalledTimes(1);
    expect(vi.mocked(fetch).mock.calls[0][0]).toBe("/api/v1/scans/job-1");

    await act(async () => {
      await vi.advanceTimersByTimeAsync(2000);
    });
    expect(fetch).toHaveBeenCalledTimes(2);

    await act(async () => {
      await vi.advanceTimersByTimeAsync(2000);
    });
    expect(fetch).toHaveBeenCalledTimes(3);
  });

  it("stops polling once the status reaches a terminal value (COMPLETE)", async () => {
    vi.mocked(fetch)
      .mockResolvedValueOnce(jsonResponse(200, statusDto({ status: "ROSTER_READY" })))
      .mockImplementation(async () => jsonResponse(200, statusDto({ status: "COMPLETE" })));

    const { result } = renderHook(() => useScanPoll("job-1"));

    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    expect(result.current.data?.status).toBe("ROSTER_READY");

    await act(async () => {
      await vi.advanceTimersByTimeAsync(2000);
    });
    expect(result.current.data?.status).toBe("COMPLETE");

    const callsAtTerminal = vi.mocked(fetch).mock.calls.length;

    await act(async () => {
      await vi.advanceTimersByTimeAsync(20_000);
    });
    expect(fetch).toHaveBeenCalledTimes(callsAtTerminal);
  });

  it("stops polling once the status reaches a terminal value (FAILED)", async () => {
    vi.mocked(fetch).mockImplementation(async () =>
      jsonResponse(200, statusDto({ status: "FAILED", errorCode: "NO_USAGE_DATA" })),
    );

    const { result } = renderHook(() => useScanPoll("job-1"));

    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    expect(result.current.data?.status).toBe("FAILED");
    expect(result.current.data?.errorCode).toBe("NO_USAGE_DATA");

    const callsAtTerminal = vi.mocked(fetch).mock.calls.length;

    await act(async () => {
      await vi.advanceTimersByTimeAsync(20_000);
    });
    expect(fetch).toHaveBeenCalledTimes(callsAtTerminal);
  });

  it("stops polling after its own 10-minute deadline even if the status never settles (Review Focus 5: does not depend on the server's reaper)", async () => {
    vi.mocked(fetch).mockImplementation(async () => jsonResponse(200, statusDto({ status: "ROSTER_READY" })));

    const { result } = renderHook(() => useScanPoll("job-1"));

    await act(async () => {
      await vi.advanceTimersByTimeAsync(10 * 60 * 1000 + 1);
    });

    expect(result.current.error).toBe("timeout");

    const callsAtDeadline = vi.mocked(fetch).mock.calls.length;

    await act(async () => {
      await vi.advanceTimersByTimeAsync(20_000);
    });
    expect(fetch).toHaveBeenCalledTimes(callsAtDeadline);
  });

  it("does nothing when jobId is null (no scan created yet)", async () => {
    renderHook(() => useScanPoll(null));

    await act(async () => {
      await vi.advanceTimersByTimeAsync(5000);
    });
    expect(fetch).not.toHaveBeenCalled();
  });
});
