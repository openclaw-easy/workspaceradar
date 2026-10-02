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

  it("never starts a poll while the previous one is still in flight", async () => {
    // A fixed interval fired regardless, so a slow response could land after a newer one and
    // put the status backwards -- a late QUEUED overwriting ROSTER_READY. The next poll is
    // scheduled only once the current one has settled.
    let release: (response: Response) => void = () => {};
    vi.mocked(fetch)
      .mockImplementationOnce(() => new Promise<Response>((resolve) => (release = resolve)))
      .mockImplementation(async () => jsonResponse(200, statusDto({ status: "ROSTER_READY" })));

    const { result } = renderHook(() => useScanPoll("job-1"));

    await act(async () => {
      await vi.advanceTimersByTimeAsync(9000);
    });
    expect(fetch).toHaveBeenCalledTimes(1);

    await act(async () => {
      release(jsonResponse(200, statusDto({ status: "QUEUED" })));
      await vi.advanceTimersByTimeAsync(0);
    });
    expect(result.current.data?.status).toBe("QUEUED");
    expect(fetch).toHaveBeenCalledTimes(1);

    await act(async () => {
      await vi.advanceTimersByTimeAsync(2000);
    });
    expect(fetch).toHaveBeenCalledTimes(2);
    expect(result.current.data?.status).toBe("ROSTER_READY");
  });

  it("stops polling on unmount, and ignores a response that arrives afterwards", async () => {
    let release: (response: Response) => void = () => {};
    vi.mocked(fetch).mockImplementationOnce(() => new Promise<Response>((resolve) => (release = resolve)));

    const { result, unmount } = renderHook(() => useScanPoll("job-1"));
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    unmount();

    await act(async () => {
      release(jsonResponse(200, statusDto({ status: "ROSTER_READY" })));
      await vi.advanceTimersByTimeAsync(20_000);
    });
    expect(fetch).toHaveBeenCalledTimes(1);
    expect(result.current.data).toBeNull();
  });

  it("drops the old job's late response when jobId changes, and polls only the new job", async () => {
    let releaseOld: (response: Response) => void = () => {};
    vi.mocked(fetch).mockImplementation(async (input: RequestInfo | URL) => {
      if (String(input) === "/api/v1/scans/job-1") {
        return new Promise<Response>((resolve) => (releaseOld = resolve));
      }
      return jsonResponse(200, statusDto({ jobId: "job-2", status: "ROSTER_READY" }));
    });

    const { result, rerender } = renderHook(({ id }) => useScanPoll(id), { initialProps: { id: "job-1" } });
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    rerender({ id: "job-2" });
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    expect(result.current.data?.jobId).toBe("job-2");

    await act(async () => {
      releaseOld(jsonResponse(200, statusDto({ jobId: "job-1", status: "QUEUED" })));
      await vi.advanceTimersByTimeAsync(10_000);
    });
    expect(result.current.data?.jobId).toBe("job-2");
    const urls = vi.mocked(fetch).mock.calls.map((call) => String(call[0]));
    expect(urls.filter((url) => url === "/api/v1/scans/job-1")).toHaveLength(1);
  });

  it("does nothing when jobId is null (no scan created yet)", async () => {
    renderHook(() => useScanPoll(null));

    await act(async () => {
      await vi.advanceTimersByTimeAsync(5000);
    });
    expect(fetch).not.toHaveBeenCalled();
  });

  it("asks again when refreshKey changes, after it had stopped on a terminal status", async () => {
    // A currency or price change reprices a finished scan server-side. The poll had stopped for
    // good at COMPLETE, so without this the spend row kept the old figure under the new header.
    vi.mocked(fetch)
      .mockResolvedValueOnce(
        jsonResponse(200, statusDto({ status: "COMPLETE", committedMonthly: { minorUnits: 250000, currency: "EUR" } })),
      )
      .mockResolvedValueOnce(
        jsonResponse(200, statusDto({ status: "COMPLETE", committedMonthly: { minorUnits: 99900, currency: "USD" } })),
      );

    const { result, rerender } = renderHook(({ key }) => useScanPoll("job-1", key), { initialProps: { key: 0 } });
    await act(async () => {
      await vi.advanceTimersByTimeAsync(10_000);
    });
    expect(fetch).toHaveBeenCalledTimes(1);
    expect(result.current.data?.committedMonthly?.currency).toBe("EUR");

    rerender({ key: 1 });
    await act(async () => {
      await vi.advanceTimersByTimeAsync(10_000);
    });

    expect(fetch).toHaveBeenCalledTimes(2);
    expect(result.current.data?.committedMonthly).toEqual({ minorUnits: 99900, currency: "USD" });
  });

  it("clears a timeout the moment it is asked again, rather than showing it until the first answer", async () => {
    let answer: (response: Response) => void = () => {};
    vi.mocked(fetch)
      .mockImplementationOnce(async () => jsonResponse(200, statusDto({ status: "ROSTER_READY" })))
      .mockImplementation(() => new Promise<Response>((resolve) => (answer = resolve)));

    const { result, rerender } = renderHook(({ key }) => useScanPoll("job-1", key), { initialProps: { key: 0 } });
    await act(async () => {
      await vi.advanceTimersByTimeAsync(10 * 60 * 1000 + 1);
    });
    expect(result.current.error).toBe("timeout");

    rerender({ key: 1 });
    expect(result.current.error).toBeNull();
    // The figures already known stay on screen while it asks: a refresh is not a new scan.
    expect(result.current.data?.status).toBe("ROSTER_READY");

    await act(async () => {
      answer(jsonResponse(200, statusDto({ status: "COMPLETE" })));
      await vi.advanceTimersByTimeAsync(0);
    });
    expect(result.current.data?.status).toBe("COMPLETE");
  });

  it("never shows a previous job's status as the new job's", async () => {
    vi.mocked(fetch).mockImplementation(async (input: RequestInfo | URL) =>
      String(input) === "/api/v1/scans/job-1"
        ? jsonResponse(200, statusDto({ status: "FAILED", errorCode: "SCAN_ABANDONED" }))
        : new Promise<Response>(() => {}),
    );

    const { result, rerender } = renderHook(({ id }) => useScanPoll(id), { initialProps: { id: "job-1" } });
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    expect(result.current.data?.status).toBe("FAILED");

    rerender({ id: "job-2" });

    expect(result.current.data).toBeNull();
  });
});
