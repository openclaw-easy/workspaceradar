/**
 * App -- the minimal state machine on the session response (Task 21 flagged this unwired; Task
 * 22 brief: "Unauthenticated -> Connect; authenticated -> Dashboard"). No router library.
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

  it("shows Dashboard when the session is authenticated", async () => {
    vi.mocked(fetch).mockImplementation(async () =>
      jsonResponse(200, {
        tenantId: "tenant-1",
        adminEmail: "admin@example.com",
        primaryDomain: "example.com",
        currency: "EUR",
        planType: "FLEXIBLE",
        renewalDate: null,
      }),
    );

    await act(async () => {
      render(<App />);
    });

    expect(screen.queryByRole("link", { name: /connect google workspace/i })).toBeNull();
  });
});
