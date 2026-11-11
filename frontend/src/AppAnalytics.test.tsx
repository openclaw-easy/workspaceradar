/**
 * Google Analytics may only ever load into a page that began signed out. Its own file because
 * it pretends to be workspaceradar.com, where the consent banner exists.
 */
import { screen } from "./test/render";
import { renderAt } from "./test/router";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import App from "./App";

vi.mock("./lib/analytics", async (importOriginal) => ({
  ...(await importOriginal<typeof import("./lib/analytics")>()),
  analyticsAllowedHere: () => true,
}));

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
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

describe("App and Google Analytics", () => {
  beforeEach(() => {
    vi.stubGlobal("fetch", vi.fn());
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    window.localStorage.clear();
  });

  it("a page that loads signed out offers the consent banner", async () => {
    mockFetchByUrl({ "/api/v1/session": () => jsonResponse(401, { error: "unauthenticated" }) });

    renderAt("/", <App />);

    expect(await screen.findByRole("region", { name: "Cookie consent" })).toBeInTheDocument();
  });

  it("signing out of the app shows Connect without the banner, so GA never joins the app's page", async () => {
    window.localStorage.setItem("wr-analytics-consent", "granted");
    mockFetchByUrl({
      "/api/v1/session/logout": () => new Response(null, { status: 204 }),
      "/api/v1/session": () =>
        jsonResponse(200, {
          tenantId: "tenant-1",
          adminEmail: "admin@example.com",
          primaryDomain: "example.com",
          currency: "EUR",
          planType: "FLEXIBLE",
          renewalDate: null,
        }),
      "/api/v1/scans": () => jsonResponse(202, { jobId: "job-1" }),
    });
    const user = userEvent.setup();
    renderAt("/", <App />);

    await user.click(await screen.findByRole("button", { name: "Sign out" }));

    expect((await screen.findAllByRole("link", { name: /connect google workspace/i }))[0]).toBeVisible();
    expect(screen.queryByRole("region", { name: "Cookie consent" })).toBeNull();
    expect(screen.queryByRole("button", { name: "Cookie settings" })).toBeNull();
    expect(document.querySelector("script[src*='googletagmanager']")).toBeNull();
  });
});
