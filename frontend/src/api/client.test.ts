import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { fetchJson } from "./client";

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

  it("maps 409 to a scanFailed result carrying the errorCode from the body", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(
      jsonResponse(409, { jobId: "abc", status: "FAILED", errorCode: "QUOTA_EXCEEDED" }),
    );

    const result = await fetchJson("/api/v1/scans/abc/savings");

    expect(result).toEqual({ kind: "scanFailed", errorCode: "QUOTA_EXCEEDED", jobId: "abc" });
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
});
