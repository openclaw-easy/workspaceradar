import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { approve, approveAll, fetchJson, reschedule, scheduleOptions, startScan } from "./client";

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

function emptyResponse(status: number): Response {
  return new Response(null, { status });
}

function textResponse(status: number, body: string): Response {
  return new Response(body, { status, headers: { "Content-Type": "text/html" } });
}

describe("fetchJson", () => {
  beforeEach(() => {
    vi.stubGlobal("fetch", vi.fn());
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("maps a 2xx response to an ok result carrying the parsed body", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(200, { jobId: "abc" }));

    const result = await fetchJson<{ jobId: string }>("/api/v1/scans/abc");

    expect(result).toEqual({ kind: "ok", value: { jobId: "abc" } });
  });

  it("maps 401 to an unauthenticated result, discarding any body", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(emptyResponse(401));

    const result = await fetchJson("/api/v1/session");

    expect(result).toEqual({ kind: "unauthenticated" });
  });

  it("maps 404 to a notFound result", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(emptyResponse(404));

    const result = await fetchJson("/api/v1/scans/missing");

    expect(result).toEqual({ kind: "notFound" });
  });

  it("maps a 400 to an error carrying the body's validation code", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(400, { error: "REASON_TOO_LONG" }));

    const result = await fetchJson("/api/v1/agent/proposals/p1/decision", { method: "POST" });

    expect(result).toEqual({ kind: "error", status: 400, error: "REASON_TOO_LONG" });
  });

  it("maps a 400 without a readable code to a bare error", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(textResponse(400, "<html>Bad Request</html>"));
    expect(await fetchJson("/x")).toEqual({ kind: "error", status: 400 });

    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(400, { error: 42 }));
    expect(await fetchJson("/x")).toEqual({ kind: "error", status: 400 });

    vi.mocked(fetch).mockResolvedValueOnce(emptyResponse(400));
    expect(await fetchJson("/x")).toEqual({ kind: "error", status: 400 });
  });

  it("maps 409 to a scanFailed result carrying the errorCode from the body", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(
      jsonResponse(409, { jobId: "abc", status: "FAILED", errorCode: "QUOTA_EXCEEDED" }),
    );

    const result = await fetchJson("/api/v1/scans/abc/savings");

    expect(result).toEqual({ kind: "scanFailed", errorCode: "QUOTA_EXCEEDED", jobId: "abc" });
  });

  it("maps billing's 409 to an error carrying its reason, not to a failed scan", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(409, { reason: "ALREADY_PAID" }));

    const result = await fetchJson("/api/v1/billing/checkout", { method: "POST" });

    expect(result).toEqual({ kind: "error", status: 409, reason: "ALREADY_PAID" });
  });

  it("maps an unmapped status (500) to an error result carrying the status", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(emptyResponse(500));

    const result = await fetchJson("/api/v1/scans/abc/savings");

    expect(result).toEqual({ kind: "error", status: 500 });
  });

  it("resolves rather than throwing when a 2xx body is not valid JSON (e.g. a proxy's HTML error page)", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(
      textResponse(200, "<html><body>502 Bad Gateway</body></html>"),
    );

    const result = await fetchJson("/api/v1/scans/abc");

    expect(result).toEqual({ kind: "error", status: 200 });
  });

  it("resolves rather than throwing when a 409 body is truncated JSON", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(textResponse(409, '{"jobId":"abc","status":"FAI'));

    const result = await fetchJson("/api/v1/scans/abc/savings");

    expect(result).toEqual({ kind: "error", status: 409 });
  });

  it("resolves to an error with status 0, rather than rejecting, when the request never reaches the server", async () => {
    // What `fetch` itself does offline, on a DNS failure or a CORS refusal: it rejects with a
    // TypeError and there is no response at all. Every caller is written assuming this promise
    // settles to a `FetchResult`, so a rejection here left spinners and disabled buttons forever.
    vi.mocked(fetch).mockRejectedValueOnce(new TypeError("Failed to fetch"));

    const result = await fetchJson("/api/v1/session");

    expect(result).toEqual({ kind: "error", status: 0 });
  });

  it("resolves to an error, rather than rejecting, when the body cannot be read (connection dropped mid-body)", async () => {
    const response = jsonResponse(200, { jobId: "abc" });
    vi.spyOn(response, "text").mockRejectedValueOnce(new TypeError("network error"));
    vi.mocked(fetch).mockResolvedValueOnce(response);

    const result = await fetchJson("/api/v1/scans/abc");

    expect(result).toEqual({ kind: "error", status: 200 });
  });

  it("a caller cannot read .value without narrowing kind first (compile-time check)", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(200, { jobId: "abc" }));

    const result = await fetchJson<{ jobId: string }>("/api/v1/scans/abc");

    if (result.kind === "ok") {
      expect(result.value.jobId).toBe("abc");
    } else {
      throw new Error("expected ok");
    }
  });
  it("keeps a 402's reason, and a 402 with no readable body is still a 402", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(402, { reason: "PAID_FEATURE" }));
    expect(await fetchJson("/api/v1/history")).toEqual({ kind: "error", status: 402, payment: { reason: "PAID_FEATURE" } });
    vi.mocked(fetch).mockResolvedValueOnce(new Response("<html>", { status: 402 }));
    expect(await fetchJson("/api/v1/history")).toEqual({ kind: "error", status: 402, payment: undefined });
  });

});

describe("startScan, refused for a replaced admin", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));
  afterEach(() => vi.unstubAllGlobals());

  it("says so: a reload would only be refused again", async () => {
    vi.mocked(fetch).mockResolvedValue(jsonResponse(409, { reason: "SIGN_IN_AGAIN" }));
    expect(await startScan({})).toEqual({ kind: "signInAgain" });
  });
});

describe("startScan", () => {
  beforeEach(() => {
    vi.stubGlobal("fetch", vi.fn());
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("posts the request and follows the job it started", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(202, { jobId: "job-2", reused: false }));

    const outcome = await startScan({ force: true });

    expect(outcome).toEqual({ kind: "started", jobId: "job-2" });
    const [url, init] = vi.mocked(fetch).mock.calls[0];
    expect(url).toBe("/api/v1/scans");
    expect(init?.method).toBe("POST");
    expect(JSON.parse(String(init?.body))).toEqual({ force: true });
  });

  it("follows the scan already running when refused as in progress", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(
      jsonResponse(409, { jobId: "job-1", status: "ROSTER_READY", errorCode: "SCAN_IN_PROGRESS" }),
    );

    expect(await startScan({})).toEqual({ kind: "started", jobId: "job-1" });
  });

  it("reports a 429 as rate-limited, with the server's Retry-After in seconds", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(
      new Response(JSON.stringify({ error: "SCAN_RATE_LIMITED" }), { status: 429, headers: { "Retry-After": "5400" } }),
    );

    expect(await startScan({})).toEqual({ kind: "rateLimited", retryAfterSeconds: 5400 });
  });

  it("reports a 429 with no usable Retry-After as rate-limited with no time", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(new Response(null, { status: 429, headers: { "Retry-After": "soon" } }));

    expect(await startScan({})).toEqual({ kind: "rateLimited", retryAfterSeconds: null });
  });

  it("reports anything else as failed", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(emptyResponse(500));

    expect(await startScan({})).toEqual({ kind: "failed" });
  });

  it("reads a used free scan's 402, naming the scan to show and when the next free one is", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(
      jsonResponse(402, { reason: "FREE_SCAN_USED", nextFreeScanAt: "2026-11-09T10:00:00Z", latestJobId: "job-old" }),
    );
    expect(await startScan({})).toEqual({ kind: "freeScanUsed", nextFreeScanAt: "2026-11-09T10:00:00Z", latestJobId: "job-old" });
  });

  it("treats any other 402 on a scan start as a failure", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(402, { reason: "PAID_FEATURE" }));
    expect(await startScan({})).toEqual({ kind: "failed" });
  });
});

describe("approvals and dates (scheduled actions spec §8)", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn().mockResolvedValue(new Response(null, { status: 204 }))));
  afterEach(() => vi.unstubAllGlobals());

  const sent = () => {
    const [url, init] = vi.mocked(fetch).mock.calls[0];
    return { url: String(url), method: init?.method, body: init?.body === undefined ? undefined : JSON.parse(String(init.body)) };
  };

  it("approves with exactly the body it always sent when no date is given", async () => {
    await approve("p 1");
    expect(sent()).toEqual({ url: "/api/v1/agent/proposals/p%201/decision", method: "POST", body: { decision: "APPROVE" } });
  });

  it("approves for a date", async () => {
    await approve("p1", "2026-12-15");
    expect(sent().body).toEqual({ decision: "APPROVE", scheduledFor: "2026-12-15" });
  });

  it("approves all with or without one date", async () => {
    await approveAll(["a", "b"]);
    expect(sent()).toEqual({ url: "/api/v1/agent/proposals/approve-all", method: "POST", body: { ids: ["a", "b"] } });
    vi.mocked(fetch).mockClear();
    await approveAll(["a"], "2027-05-25");
    expect(sent().body).toEqual({ ids: ["a"], scheduledFor: "2027-05-25" });
  });

  it("always sends the key on a date change, an explicit null for Run now (ruling 632)", async () => {
    await reschedule("p1", null);
    const now = sent();
    expect(now.method).toBe("PUT");
    expect(now.url).toBe("/api/v1/agent/proposals/p1/schedule");
    expect(vi.mocked(fetch).mock.calls[0][1]?.body).toBe('{"scheduledFor":null}');
    vi.mocked(fetch).mockClear();
    await reschedule("p1", "2026-12-20");
    expect(sent().body).toEqual({ scheduledFor: "2026-12-20" });
  });

  describe("scheduleOptions", () => {
    const dto = { today: "2026-11-21", earliest: "2026-11-22", latest: "2027-02-19", latestReason: "NINETY_DAYS", beforeRenewal: null, zone: "Europe/Berlin", dueTime: "06:00" };

    it("reads the window", async () => {
      vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(200, dto));
      expect(await scheduleOptions()).toEqual({ kind: "ok", options: dto });
      expect(String(vi.mocked(fetch).mock.calls[0][0])).toBe("/api/v1/agent/schedule-options");
    });

    it("tells no date left before an annual renewal apart (ruling 643)", async () => {
      vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(409, { reason: "RENEWAL_DATE_PASSED" }));
      expect(await scheduleOptions()).toEqual({ kind: "renewalPassed" });
    });

    it("offers no date on anything else: actions off, a failure, offline, or a window it cannot read", async () => {
      for (const response of [new Response(null, { status: 404 }), new Response(null, { status: 500 }), jsonResponse(409, { reason: "SIGN_IN_AGAIN" })]) {
        vi.mocked(fetch).mockResolvedValueOnce(response);
        expect(await scheduleOptions()).toEqual({ kind: "unavailable" });
      }
      vi.mocked(fetch).mockRejectedValueOnce(new TypeError("offline"));
      expect(await scheduleOptions()).toEqual({ kind: "unavailable" });
      for (const body of [null, {}, { ...dto, earliest: "tomorrow" }, { ...dto, earliest: "2027-03-01" }, { ...dto, beforeRenewal: 7 }, { ...dto, zone: null }, { ...dto, dueTime: null }, { ...dto, latestReason: 3 }]) {
        vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(200, body));
        expect(await scheduleOptions()).toEqual({ kind: "unavailable" });
      }
    });
  });
});
