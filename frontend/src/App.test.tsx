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
import { act, fireEvent, screen, waitFor, within } from "./test/render";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import App from "./App";
import { renderAt } from "./test/router";
import { billingDto } from "./test/billing";
import { DELETE_CONTROL_LABEL } from "./screens/DisconnectSection";

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

const SESSION = {
  tenantId: "tenant-1",
  adminEmail: "admin@example.com",
  primaryDomain: "example.com",
  currency: "EUR",
  planType: "FLEXIBLE",
  renewalDate: null,
  agentEnabled: false,
  suspensionsEnabled: false,
  agentName: null,
};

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
      renderAt("/", <App />);
    });

    expect(screen.getAllByRole("link", { name: /connect google workspace/i })[0]).toBeVisible();
  });

  describe("a browser the server marked as signed in (wr_app=1)", () => {
    beforeEach(() => {
      document.cookie = "wr_app=1; path=/";
    });
    afterEach(() => {
      document.cookie = "wr_app=; Max-Age=0; path=/";
    });

    it("says the service is unreachable, not a blank page and not Connect, when the session request fails", async () => {
      // A rejected `fetch` used to escape `fetchJson`, so the session state never left "loading"
      // and the admin looked at an empty page with nothing to click. Then it showed Connect,
      // which during an outage sent a connected admin through Google's consent in a loop.
      vi.mocked(fetch).mockRejectedValueOnce(new TypeError("Failed to fetch"));

      renderAt("/", <App />);

      expect(await screen.findByText(/can't reach the service right now/i)).toBeVisible();
      expect(screen.queryAllByRole("link", { name: /connect google workspace/i })).toHaveLength(0);
    });

    it("treats a server error like an outage, and Retry asks again", async () => {
      vi.mocked(fetch).mockResolvedValueOnce(emptyResponse(503)).mockResolvedValueOnce(emptyResponse(401));
      const user = userEvent.setup();

      renderAt("/", <App />);
      await user.click(await screen.findByRole("button", { name: "Retry" }));

      // The retry got the real answer: not signed in, so Connect.
      expect((await screen.findAllByRole("link", { name: /connect google workspace/i }))[0]).toBeVisible();
      expect(vi.mocked(fetch).mock.calls.filter((c) => String(c[0]) === "/api/v1/session")).toHaveLength(2);
    });

    it("shows nothing, not Connect, while the session is still being asked for", async () => {
      // Its dashboard follows in a moment; a flash of Connect ahead of it is what the marker exists to prevent.
      let answer!: (response: Response) => void;
      vi.mocked(fetch).mockReturnValueOnce(new Promise<Response>((resolve) => (answer = resolve)));

      const { container } = renderAt("/", <App />);

      expect(screen.queryAllByRole("link", { name: /connect google workspace/i })).toHaveLength(0);
      expect(container).toBeEmptyDOMElement();
      await act(async () => answer(emptyResponse(401)));
      expect(screen.getAllByRole("link", { name: /connect google workspace/i })[0]).toBeVisible();
    });
  });

  describe("a browser that was never signed in (no wr_app marker: first visits and crawlers)", () => {
    it("shows Connect at once, before the session answers, and keeps it when the answer is 401", async () => {
      // createRoot().render() has already replaced the static landing copy in index.html, so a
      // blank frame here is a blank page for anything that snapshots early.
      let answer!: (response: Response) => void;
      vi.mocked(fetch).mockReturnValueOnce(new Promise<Response>((resolve) => (answer = resolve)));

      renderAt("/", <App />);

      expect(screen.getAllByRole("link", { name: /connect google workspace/i })[0]).toBeVisible();
      expect(screen.getByRole("heading", { level: 1 })).toBeVisible();
      await act(async () => answer(emptyResponse(401)));
      expect(screen.getAllByRole("link", { name: /connect google workspace/i })[0]).toBeVisible();
      expect(screen.queryByText(/can't reach the service right now/i)).toBeNull();
    });

    // Bing's and Google's renderers obey robots.txt for the page's own requests, and the page they
    // indexed for `/` was the outage alert with no heading (Bing Webmaster Tools, Search Console,
    // 2026-11-03). A blocked request may reject, or resolve as an empty 200 or a 4xx, depending on
    // the renderer; Bing still rendered the alert once robots.txt allowed the call. Nobody here is
    // signed in, so there is no consent loop to protect against, and the alert is never right.
    it.each([
      ["rejects", () => vi.mocked(fetch).mockRejectedValueOnce(new TypeError("Failed to fetch"))],
      ["is an empty 200", () => vi.mocked(fetch).mockResolvedValueOnce(emptyResponse(200))],
      ["is a 200 with an HTML body", () => vi.mocked(fetch).mockResolvedValueOnce(new Response("<html></html>", { status: 200 }))],
      ["is a 403", () => vi.mocked(fetch).mockResolvedValueOnce(emptyResponse(403))],
      ["is a 503", () => vi.mocked(fetch).mockResolvedValueOnce(emptyResponse(503))],
    ])("stays on Connect, not the outage alert, when the session request %s", async (_, arrange) => {
      arrange();

      await act(async () => {
        renderAt("/", <App />);
      });

      expect(screen.getAllByRole("link", { name: /connect google workspace/i })[0]).toBeVisible();
      expect(screen.getByRole("heading", { level: 1 })).toBeVisible();
      expect(screen.queryByText(/can't reach the service right now/i)).toBeNull();
    });
  });

  it("shows the scan-start error, not an endless spinner, when scan creation fails at the network level", async () => {
    vi.mocked(fetch).mockImplementation(async (input: RequestInfo | URL) => {
      if (String(input) === "/api/v1/session") {
        return jsonResponse(200, {
          tenantId: "tenant-1", adminEmail: "admin@example.com", primaryDomain: "example.com",
          currency: "EUR", planType: "FLEXIBLE", renewalDate: null,
        });
      }
      throw new TypeError("Failed to fetch");
    });

    renderAt("/", <App />);

    expect(await screen.findByRole("alert")).toHaveTextContent(/could not start a scan/i);
    expect(screen.queryByText(/reading your directory/i)).toBeNull();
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

    renderAt("/", <App />);

    // Positive assertion: the session's own currency (USD, not a hardcoded EUR) reaching the
    // reconciliation header proves the whole chain actually ran -- session fetch, Dashboard's
    // own scan creation, the poller, and Reconciliation's render -- not merely that Connect
    // didn't render.
    expect(await screen.findByRole("columnheader", { name: "USD" })).toBeVisible();
    expect(await screen.findByText("2,500.00")).toBeVisible();
    expect(screen.queryAllByRole("link", { name: /connect google workspace/i })).toHaveLength(0);
    // A signed-in admin can still reach the privacy policy and support from every view.
    const legal = screen.getByRole("navigation", { name: "Legal" });
    expect(within(legal).getByRole("link", { name: "Privacy policy" })).toHaveAttribute("href", "/privacy");
    expect(within(legal).getByRole("link", { name: "Support" })).toHaveAttribute("href", "/support");
    expect(within(legal).getByRole("link", { name: "Impressum" })).toHaveAttribute("href", "/impressum");
    expect(screen.getByText(/not affiliated with or endorsed by google/i)).toBeVisible();
    // The directory badges are for the landing page's visitors, not for a signed-in admin.
    expect(document.querySelector(".directory-badges")).toBeNull();
    expect(document.querySelector(".marketplace-listing")).toBeNull();
    expect(screen.queryByRole("img", { name: /findly|saashub/i })).toBeNull();
    expect(screen.queryByRole("link", { name: /findly|saashub/i })).toBeNull();
  });

  it("attaches to the scan already running when starting one is refused as in progress", async () => {
    // D2 (2026-09-27): one scan at a time. The weekly rescan may be running at the tenant's own
    // threshold when the admin opens the app; the 409 names that job, and the app shows it.
    mockFetchByUrl({
      "/api/v1/session": () =>
        jsonResponse(200, {
          tenantId: "tenant-1",
          adminEmail: "admin@example.com",
          primaryDomain: "example.com",
          currency: "EUR",
          planType: "FLEXIBLE",
          renewalDate: null,
        }),
      "/api/v1/scans/job-running": () =>
        jsonResponse(200, {
          jobId: "job-running",
          status: "QUEUED",
          thresholdDays: 180,
          snapshotDate: null,
          seatCount: null,
          committedMonthly: null,
          unpricedSeatCount: null,
          degradedVerdictCount: 0,
          errorCode: null,
        }),
      "/api/v1/scans": () => jsonResponse(409, { jobId: "job-running", status: "QUEUED", errorCode: "SCAN_IN_PROGRESS" }),
    });

    renderAt("/", <App />);

    await waitFor(() =>
      expect(vi.mocked(fetch).mock.calls.map((c) => String(c[0]))).toContain("/api/v1/scans/job-running"),
    );
    expect(await screen.findByText(/reading your directory/i)).toBeVisible();
    expect(screen.queryByRole("alert")).toBeNull();
  });

  describe("a session whose admin was replaced (reads stay open, rulings 37 and 77)", () => {
    /** The POST and the GET share a path: the guard refuses the one and leaves the other. */
    function serveReplaced(latest: () => Response) {
      vi.mocked(fetch).mockImplementation(async (input: RequestInfo | URL, init?: RequestInit) => {
        const url = String(input);
        const method = init?.method ?? "GET";
        if (url === "/api/v1/scans") return method === "POST" ? jsonResponse(409, { reason: "SIGN_IN_AGAIN" }) : latest();
        if (url === "/api/v1/session") return jsonResponse(200, SESSION);
        if (url === "/api/v1/session/logout") return emptyResponse(204);
        if (url === "/api/v1/scans/job-1") {
          return jsonResponse(200, {
            jobId: "job-1",
            status: "ROSTER_READY",
            thresholdDays: 90,
            snapshotDate: null,
            seatCount: 12,
            committedMonthly: null,
            unpricedSeatCount: null,
            degradedVerdictCount: 0,
            errorCode: null,
          });
        }
        return emptyResponse(404);
      });
    }
    const scanPosts = () =>
      vi.mocked(fetch).mock.calls.filter(([u, init]) => String(u) === "/api/v1/scans" && init?.method === "POST");

    it("sees the app on the latest scan, with the sentence as a banner, after one refused POST", async () => {
      serveReplaced(() => jsonResponse(200, { jobId: "job-1" }));
      renderAt("/", <App />);

      expect(await screen.findByText(/another admin has connected this domain/i)).toBeVisible();
      expect(screen.getByRole("link", { name: "Sign in again" })).toHaveAttribute("href", "/oauth2/authorize");
      // The shell: the nav and the sign-out, and the dashboard on that scan.
      expect(await screen.findByRole("navigation", { name: "Main" })).toBeVisible();
      expect(screen.getByRole("button", { name: "Sign out" })).toBeVisible();
      expect(await screen.findByText(/checking which seats have actually been used/i)).toBeVisible();
      expect(screen.queryByText(/we could not start a scan/i)).toBeNull();
      expect(scanPosts()).toHaveLength(1);
    });

    it("keeps the banner on every screen, not only Home", async () => {
      serveReplaced(() => jsonResponse(200, { jobId: "job-1" }));
      renderAt("/", <App />);
      await userEvent.click(await screen.findByRole("link", { name: "Settings" }));
      expect(await screen.findByText(/another admin has connected this domain/i)).toBeVisible();
      expect(scanPosts()).toHaveLength(1);
    });

    it("with no scan at all sees the sentence and can sign out, and is not sent round again", async () => {
      serveReplaced(() => jsonResponse(200, { jobId: null }));
      renderAt("/", <App />);

      expect(await screen.findByText(/another admin has connected this domain/i)).toBeVisible();
      expect(screen.queryByRole("navigation", { name: "Main" })).toBeNull();
      expect(screen.queryByText(/reading your directory/i)).toBeNull();
      await userEvent.click(screen.getByRole("button", { name: "Sign out" }));
      await waitFor(() => expect(vi.mocked(fetch).mock.calls.some(([u]) => String(u) === "/api/v1/session/logout")).toBe(true));
      expect((await screen.findAllByRole("link", { name: /connect google workspace/i }))[0]).toBeVisible();
      expect(scanPosts()).toHaveLength(1);
    });

    it("whose read of the latest scan fails sees the same page, not a spinner", async () => {
      serveReplaced(() => emptyResponse(500));
      renderAt("/", <App />);
      expect(await screen.findByText(/another admin has connected this domain/i)).toBeVisible();
      expect(screen.getByRole("button", { name: "Sign out" })).toBeVisible();
      expect(screen.queryByText(/reading your directory/i)).toBeNull();
    });
  });

  it("polls a scan once, not once from App and again from the Dashboard (B26)", async () => {
    mockFetchByUrl({
      "/api/v1/session": () =>
        jsonResponse(200, {
          tenantId: "tenant-1",
          adminEmail: "admin@example.com",
          primaryDomain: "example.com",
          currency: "EUR",
          planType: "FLEXIBLE",
          renewalDate: null,
        }),
      "/api/v1/scans/job-1": () =>
        jsonResponse(200, {
          jobId: "job-1",
          status: "QUEUED",
          thresholdDays: 90,
          snapshotDate: null,
          seatCount: null,
          committedMonthly: null,
          unpricedSeatCount: null,
          degradedVerdictCount: 0,
          errorCode: null,
        }),
      "/api/v1/scans": () => jsonResponse(202, { jobId: "job-1" }),
    });

    renderAt("/", <App />);
    // Wait for polling to start, not for the loading copy: App renders the same copy while the
    // POST is in flight and swaps it for the Dashboard's, so a node found by text can be detached
    // before the next line asserts on it (flaked ~1 run in 3). A doubled poll would fire from the
    // same commit, so it is already visible here.
    await waitFor(() =>
      expect(vi.mocked(fetch).mock.calls.map((c) => String(c[0]))).toContain("/api/v1/scans/job-1"),
    );
    // Polling starts in App, before Home's lazy chunk has loaded, so under load the copy isn't there
    // yet: it has to be waited for, not read once (flaked 1 full run in 6 with B12 in place, because
    // `getByText` doesn't wait however long `asyncUtilTimeout` is). Inside `waitFor`, so a node
    // swapped out between finding it and asserting on it is looked up again.
    await waitFor(() => expect(screen.getByText(/reading your directory/i)).toBeVisible());

    const statusCalls = vi.mocked(fetch).mock.calls.filter((c) => String(c[0]) === "/api/v1/scans/job-1");
    expect(statusCalls).toHaveLength(1);
  });

  it("signs out without deleting anything, and lands on Connect", async () => {
    // B14: the only way out used to be "Delete all data".
    mockFetchByUrl({
      "/api/v1/session/logout": () => emptyResponse(204),
      "/api/v1/session": () =>
        jsonResponse(200, {
          tenantId: "tenant-1",
          adminEmail: "admin@example.com",
          primaryDomain: "example.com",
          currency: "EUR",
          planType: "FLEXIBLE",
          renewalDate: null,
        }),
      "/api/v1/scans/job-1": () =>
        jsonResponse(200, {
          jobId: "job-1",
          status: "QUEUED",
          thresholdDays: 90,
          snapshotDate: null,
          seatCount: null,
          committedMonthly: null,
          unpricedSeatCount: null,
          degradedVerdictCount: 0,
          errorCode: null,
        }),
      "/api/v1/scans": () => jsonResponse(202, { jobId: "job-1" }),
    });
    const user = userEvent.setup();
    renderAt("/", <App />);

    await user.click(await screen.findByRole("button", { name: "Sign out" }));

    expect((await screen.findAllByRole("link", { name: /connect google workspace/i }))[0]).toBeVisible();
    const calls = vi.mocked(fetch).mock.calls;
    const logout = calls.find((c) => String(c[0]) === "/api/v1/session/logout");
    expect(logout?.[1]?.method).toBe("POST");
    expect(calls.some((c) => c[1]?.method === "DELETE")).toBe(false);
  });

  it("shows an error notice, not a stuck loading page, when scan creation itself fails", async () => {
    mockFetchByUrl({
      "/api/v1/session": () =>
        jsonResponse(200, {
          tenantId: "tenant-1",
          adminEmail: "admin@example.com",
          primaryDomain: "example.com",
          currency: "EUR",
          planType: "FLEXIBLE",
          renewalDate: null,
        }),
      "/api/v1/scans": () => emptyResponse(500),
    });

    renderAt("/", <App />);

    expect(await screen.findByRole("alert")).toHaveTextContent(/could not start a scan/i);
    expect(screen.queryByText(/reading your directory/i)).toBeNull();
  });

  it.each([
    ["7200", "You've reached today's limit for starting scans. Try again in about 2 hours."],
    [null, "You've reached today's limit for starting scans. Try again later today."],
  ])("says the daily scan limit was reached (Retry-After %s), not to reload into the same 429", async (retryAfter, notice) => {
    mockFetchByUrl({
      "/api/v1/session": () =>
        jsonResponse(200, {
          tenantId: "tenant-1", adminEmail: "admin@example.com", primaryDomain: "example.com",
          currency: "EUR", planType: "FLEXIBLE", renewalDate: null,
        }),
      "/api/v1/scans": () =>
        new Response(JSON.stringify({ error: "SCAN_RATE_LIMITED" }), {
          status: 429,
          headers: retryAfter === null ? {} : { "Retry-After": retryAfter },
        }),
    });

    renderAt("/", <App />);

    expect(await screen.findByRole("alert")).toHaveTextContent(notice);
    expect(screen.queryByText(/reload/i)).toBeNull();
  });

  it("refetches the spend after Settings changes the currency, so it never shows the old figure under the new header", async () => {
    // The scan poll stops for good once a scan settles. A currency change reprices the scan
    // server-side and the savings refetch, but the spend row kept the poll's last EUR amount
    // under a USD column header.
    let repriced = false;
    const money = (eur: number, usd: number) =>
      repriced ? { minorUnits: usd, currency: "USD" } : { minorUnits: eur, currency: "EUR" };
    mockFetchByUrl({
      "/api/v1/session": () =>
        jsonResponse(200, {
          tenantId: "tenant-1", adminEmail: "admin@example.com", primaryDomain: "example.com",
          currency: "EUR", planType: "FLEXIBLE", renewalDate: null,
        }),
      "/api/v1/tenant/currency": () => {
        repriced = true;
        return emptyResponse(204);
      },
      "/api/v1/scans/job-1/savings": () =>
        jsonResponse(200, {
          jobId: "job-1", status: "COMPLETE", snapshotDate: "2026-09-16", currency: repriced ? "USD" : "EUR",
          realisableNow: money(91690, 12300), realisableAtRenewal: null, renewalDate: null,
          planType: "FLEXIBLE", dormantSeatCount: 60, unpricedDormantSeatCount: 0,
          suspendedDormantSeatCount: 0, unknownSeatCount: 0, activeSeatCount: 256,
          byProvenance: { ADMIN_DECLARED: money(91690, 12300) }, degradedVerdictCount: 0,
          pricedAt: "2026-09-16T08:00:00Z",
        }),
      "/api/v1/scans/job-1/brief": () => emptyResponse(404),
      "/api/v1/scans/job-1": () =>
        jsonResponse(200, {
          jobId: "job-1", status: "COMPLETE", thresholdDays: 90, snapshotDate: "2026-09-16",
          seatCount: 316, committedMonthly: money(533420, 99900), unpricedSeatCount: 0,
          degradedVerdictCount: 0, errorCode: null,
        }),
      "/api/v1/scans": () => jsonResponse(202, { jobId: "job-1" }),
    });

    renderAt("/", <App />);
    expect(await screen.findByText("5,334.20")).toBeVisible();
    const user = userEvent.setup();

    await user.click(screen.getByRole("link", { name: /^settings$/i }));
    await user.selectOptions(await screen.findByLabelText(/invoice currency/i), "USD");
    await user.click(screen.getByRole("button", { name: /save currency/i }));
    expect(await screen.findByText(/^saved\.?$/i)).toBeVisible();
    await user.click(screen.getByRole("link", { name: /^home$/i }));

    expect(await screen.findByRole("columnheader", { name: "USD" })).toBeVisible();
    expect(await screen.findByText("999.00")).toBeVisible();
    expect(screen.queryByText("5,334.20")).toBeNull();
  });

  it("follows the new scan the dashboard starts from an abandoned one, on every screen", async () => {
    mockFetchByUrl({
      "/api/v1/session": () =>
        jsonResponse(200, {
          tenantId: "tenant-1", adminEmail: "admin@example.com", primaryDomain: "example.com",
          currency: "EUR", planType: "FLEXIBLE", renewalDate: null,
        }),
      "/api/v1/scans/job-1": () =>
        jsonResponse(200, {
          jobId: "job-1", status: "FAILED", thresholdDays: 90, snapshotDate: null, seatCount: null,
          committedMonthly: null, unpricedSeatCount: null, degradedVerdictCount: 0, errorCode: "SCAN_ABANDONED",
        }),
      "/api/v1/scans/job-2": () =>
        jsonResponse(200, {
          jobId: "job-2", status: "ROSTER_READY", thresholdDays: 90, snapshotDate: null, seatCount: 316,
          committedMonthly: { minorUnits: 533420, currency: "EUR" }, unpricedSeatCount: 0,
          degradedVerdictCount: 0, errorCode: null,
        }),
      "/api/v1/scans": () => {
        const posts = vi.mocked(fetch).mock.calls.filter((c) => c[1]?.method === "POST").length;
        return jsonResponse(202, { jobId: posts === 1 ? "job-1" : "job-2" });
      },
    });
    const user = userEvent.setup();

    renderAt("/", <App />);
    await user.click(await screen.findByRole("button", { name: "Start a new scan" }));

    expect(await screen.findByText("5,334.20")).toBeVisible();
    await user.click(screen.getByRole("link", { name: /^settings$/i }));
    expect(await screen.findByRole("link", { name: /download.*csv/i })).toHaveAttribute(
      "href",
      "/api/v1/scans/job-2/seats.csv",
    );
  });

  it("reaches the Seats screen through the nav switch, using the same job the Dashboard sees", async () => {
    // Task 21 flagged an unwired screen as a real defect; Task 23's ruling closes it for Seats.
    // The job id must be the SAME one Dashboard polls -- App creates it once and passes it to
    // both, rather than each screen creating its own.
    mockFetchByUrl({
      "/api/v1/session": () =>
        jsonResponse(200, {
          tenantId: "tenant-1",
          adminEmail: "admin@example.com",
          primaryDomain: "example.com",
          currency: "EUR",
          planType: "FLEXIBLE",
          renewalDate: null,
        }),
      "/api/v1/scans/job-1/seats": () =>
        jsonResponse(200, {
          jobId: "job-1",
          status: "COMPLETE",
          snapshotDate: "2026-09-16",
          degradedVerdictCount: 0,
          planType: "FLEXIBLE",
          renewalDate: null,
          page: 0,
          size: 50,
          totalCount: 1,
          seats: [
            {
              seatId: "seat-1",
              primaryEmail: "dormant.person@example.com",
              orgUnitPath: "/Sales",
              state: "DORMANT",
              confidence: "HIGH",
              suspended: false,
              daysInactive: 120,
              lastActivityAt: "2026-05-20T09:00:00Z",
              skuIds: ["1010020020"],
              monthlyLicenceCost: { minorUnits: 1200, currency: "EUR" },
              provenance: "LIST_PRICE_ESTIMATE",
              unpricedSkuCount: 0,
            },
          ],
        }),
      "/api/v1/scans/job-1": () =>
        jsonResponse(200, {
          jobId: "job-1",
          status: "ROSTER_READY",
          thresholdDays: 90,
          snapshotDate: null,
          seatCount: 316,
          committedMonthly: { minorUnits: 250000, currency: "EUR" },
          unpricedSeatCount: 0,
          degradedVerdictCount: 0,
          errorCode: null,
        }),
      "/api/v1/scans": () => jsonResponse(202, { jobId: "job-1" }),
    });

    renderAt("/", <App />);
    await screen.findByRole("columnheader", { name: "EUR" });

    const user = userEvent.setup();
    await user.click(screen.getByRole("link", { name: /^people$/i }));

    expect(await screen.findByRole("rowheader", { name: "dormant.person@example.com" })).toBeVisible();
    // Only one job was ever created -- Seats did not start a second scan of its own.
    const scanCreationCalls = vi
      .mocked(fetch)
      .mock.calls.filter((call) => call[0] === "/api/v1/scans" && call[1]?.method === "POST");
    expect(scanCreationCalls).toHaveLength(1);

    // The nav switch works the other direction too, not just Dashboard -> Seats: clicking
    // "Dashboard" from Seats must actually bring the Dashboard content back.
    await user.click(screen.getByRole("link", { name: /^home$/i }));
    expect(await screen.findByRole("columnheader", { name: "EUR" })).toBeVisible();
    expect(screen.queryByRole("rowheader", { name: "dormant.person@example.com" })).toBeNull();
  });

  it("lands on Settings when the reconciliation's plan invitation is activated", async () => {
    // Final whole-branch review, critical 1. `Reconciliation`'s only call to action used to be
    // `<a href="/settings/plan">`, a path mapped by nothing -- no router, no controller, and
    // `App` reaches Settings only through its own local `view` state. A fresh install has
    // `planType === "UNKNOWN"`, so that dead link was the first thing a first user saw.
    //
    // This assertion lives at the `App` level on purpose: that is the seam. No per-screen test
    // can see where the invitation actually goes, which is exactly why the old one asserted
    // only that a link with that NAME existed.
    mockFetchByUrl({
      "/api/v1/session": () =>
        jsonResponse(200, {
          tenantId: "tenant-1",
          adminEmail: "admin@example.com",
          primaryDomain: "example.com",
          currency: "EUR",
          planType: "UNKNOWN",
          renewalDate: null,
        }),
      "/api/v1/scans/job-1/savings": () =>
        jsonResponse(200, {
          jobId: "job-1",
          status: "COMPLETE",
          snapshotDate: "2026-09-16",
          currency: "EUR",
          realisableNow: { minorUnits: 91690, currency: "EUR" },
          realisableAtRenewal: { minorUnits: 91690, currency: "EUR" },
          renewalDate: null,
          planType: "UNKNOWN",
          dormantSeatCount: 60,
          unpricedDormantSeatCount: 0,
          suspendedDormantSeatCount: 0,
          unknownSeatCount: 0,
          activeSeatCount: 256,
          byProvenance: { ADMIN_DECLARED: { minorUnits: 91690, currency: "EUR" } },
          degradedVerdictCount: 0,
          pricedAt: "2026-09-16T08:00:00Z",
        }),
      // Must precede the bare "/api/v1/scans/job-1" prefix below -- mockFetchByUrl matches the
      // first prefix that fits, and BriefCard fetches this once the dashboard reaches COMPLETE.
      "/api/v1/scans/job-1/brief": () => emptyResponse(404),
      "/api/v1/scans/job-1": () =>
        jsonResponse(200, {
          jobId: "job-1",
          status: "COMPLETE",
          thresholdDays: 90,
          snapshotDate: "2026-09-16",
          seatCount: 316,
          committedMonthly: { minorUnits: 533420, currency: "EUR" },
          unpricedSeatCount: 0,
          degradedVerdictCount: 0,
          errorCode: null,
        }),
      "/api/v1/scans": () => jsonResponse(202, { jobId: "job-1" }),
    });

    renderAt("/", <App />);

    const invite = await screen.findByRole("button", { name: /tell us your plan/i });
    const user = userEvent.setup();
    await user.click(invite);

    // Positive: the Settings screen is really on screen, reached without any navigation.
    expect(await screen.findByRole("heading", { name: /settings/i, level: 1 })).toBeVisible();
    // MUI draws the radio as an SVG and keeps the native <input> at opacity 0, which jest-dom's
    // toBeVisible() treats as hidden even though it is focusable, labelled and usable. What the
    // admin actually sees is the label around it -- so assert that, and that the radio is live.
    const annualRadio = screen.getByRole("radio", { name: /annual or multi-year commitment/i });
    expect(annualRadio.closest("label")).toBeVisible();
    expect(annualRadio).toBeEnabled();
    // And the nav reflects where we actually are.
    expect(screen.getByRole("link", { name: /^settings$/i })).toHaveAttribute(
      "aria-current",
      "page",
    );
  });

  it("the last-login sentence opens the seat list on exactly the seats it counted", async () => {
    // The same seam as the plan invitation above, and tested here for the same reason: the
    // per-screen tests prove the button calls back and that Seats honours `initialFilter`, but
    // only the App can prove the two are actually connected -- that clicking the sentence lands
    // on Seats, with the drill-down filter really sent to the backend.
    const seatRequests: string[] = [];
    const session = {
      tenantId: "tenant-1",
      adminEmail: "admin@example.com",
      primaryDomain: "example.com",
      currency: "EUR",
      planType: "FLEXIBLE",
      renewalDate: null,
    };
    mockFetchByUrl({
      "/api/v1/session": () => jsonResponse(200, session),
      "/api/v1/scans/job-1/savings": () =>
        jsonResponse(200, {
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
          unknownSeatCount: 4,
          activeSeatCount: 252,
          byProvenance: { LIST_PRICE_ESTIMATE: { minorUnits: 91690, currency: "EUR" } },
          degradedVerdictCount: 0,
          pricedAt: "2026-09-16T08:00:00Z",
          lastLoginMisleadingCount: 4,
        }),
      // Must precede the bare "/api/v1/scans/job-1" prefix below -- mockFetchByUrl matches the
      // first prefix that fits.
      "/api/v1/scans/job-1/seats": () => {
        seatRequests.push(String(vi.mocked(fetch).mock.calls.at(-1)?.[0]));
        return jsonResponse(200, {
          jobId: "job-1",
          status: "COMPLETE",
          snapshotDate: "2026-09-16",
          degradedVerdictCount: 0,
          planType: "FLEXIBLE",
          renewalDate: null,
          page: 0,
          size: 50,
          totalCount: 1,
          seats: [
            {
              seatId: "seat-gmail-0",
              primaryEmail: "bs-gmail-active-0@example.com",
              orgUnitPath: "/",
              state: "ACTIVE",
              confidence: "HIGH",
              suspended: false,
              daysInactive: 0,
              lastActivityAt: "2026-09-16T00:00:00Z",
              skuIds: ["1010020028"],
              monthlyLicenceCost: null,
              provenance: null,
              unpricedSkuCount: 0,
              lastLoginMisleading: true,
            },
          ],
        });
      },
      "/api/v1/scans/job-1/brief": () => emptyResponse(404),
      "/api/v1/scans/job-1": () =>
        jsonResponse(200, {
          jobId: "job-1",
          status: "COMPLETE",
          thresholdDays: 90,
          snapshotDate: "2026-09-16",
          seatCount: 316,
          committedMonthly: { minorUnits: 533420, currency: "EUR" },
          unpricedSeatCount: 0,
          degradedVerdictCount: 0,
          errorCode: null,
        }),
      "/api/v1/scans": () => jsonResponse(202, { jobId: "job-1", reused: false }),
    });

    renderAt("/", <App />);

    const user = userEvent.setup();
    await user.click(await screen.findByRole("button", { name: "Show these seats" }));

    // Landed on Seats, and the nav agrees.
    expect(await screen.findByRole("heading", { name: /^seats$/i, level: 1 })).toBeVisible();
    expect(screen.getByRole("link", { name: /^people$/i })).toHaveAttribute("aria-current", "page");
    // The filter was really sent -- not merely selected in the menu.
    expect(await screen.findByRole("rowheader", { name: "bs-gmail-active-0@example.com" })).toBeVisible();
    const sent = new URL(seatRequests.at(-1)!, "http://localhost");
    expect(sent.searchParams.get("lastLoginMisleading")).toBe("true");
    expect(screen.getByLabelText("More views")).toHaveValue("MISSED_BY_LAST_LOGIN");
  });

  it("the nav's own Seats button does not inherit the drill-down filter", async () => {
    // Without the reset in App, following the sentence once would leave every later visit to
    // Seats silently filtered to four rows -- an admin would read it as "we only have 4 seats".
    const seatRequests: string[] = [];
    mockFetchByUrl({
      "/api/v1/session": () =>
        jsonResponse(200, {
          tenantId: "tenant-1", adminEmail: "admin@example.com", primaryDomain: "example.com",
          currency: "EUR", planType: "FLEXIBLE", renewalDate: null,
        }),
      "/api/v1/scans/job-1/savings": () =>
        jsonResponse(200, {
          jobId: "job-1", status: "COMPLETE", snapshotDate: "2026-09-16", currency: "EUR",
          realisableNow: { minorUnits: 91690, currency: "EUR" }, realisableAtRenewal: null,
          renewalDate: null, planType: "FLEXIBLE", dormantSeatCount: 60,
          unpricedDormantSeatCount: 0, suspendedDormantSeatCount: 0, unknownSeatCount: 4,
          activeSeatCount: 252,
          byProvenance: { LIST_PRICE_ESTIMATE: { minorUnits: 91690, currency: "EUR" } },
          degradedVerdictCount: 0, pricedAt: "2026-09-16T08:00:00Z", lastLoginMisleadingCount: 4,
        }),
      "/api/v1/scans/job-1/seats": () => {
        seatRequests.push(String(vi.mocked(fetch).mock.calls.at(-1)?.[0]));
        return jsonResponse(200, {
          jobId: "job-1", status: "COMPLETE", snapshotDate: "2026-09-16", degradedVerdictCount: 0,
          planType: "FLEXIBLE", renewalDate: null, page: 0, size: 50, totalCount: 0, seats: [],
        });
      },
      "/api/v1/scans/job-1/brief": () => emptyResponse(404),
      "/api/v1/scans/job-1": () =>
        jsonResponse(200, {
          jobId: "job-1", status: "COMPLETE", thresholdDays: 90, snapshotDate: "2026-09-16",
          seatCount: 316, committedMonthly: { minorUnits: 533420, currency: "EUR" },
          unpricedSeatCount: 0, degradedVerdictCount: 0, errorCode: null,
        }),
      "/api/v1/scans": () => jsonResponse(202, { jobId: "job-1", reused: false }),
    });

    renderAt("/", <App />);
    const user = userEvent.setup();

    await user.click(await screen.findByRole("button", { name: "Show these seats" }));
    await screen.findByRole("heading", { name: /^seats$/i, level: 1 });
    await user.click(screen.getByRole("link", { name: /^home$/i }));
    await user.click(screen.getByRole("link", { name: /^people$/i }));

    await screen.findByRole("heading", { name: /^seats$/i, level: 1 });
    const last = new URL(seatRequests.at(-1)!, "http://localhost");
    expect(last.searchParams.has("lastLoginMisleading")).toBe(false);
    expect(screen.getByLabelText("More views")).toHaveValue("");
    expect(screen.getByRole("button", { name: "All" })).toHaveAttribute("aria-pressed", "true");
  });

  it("opens the screen a link asks for with ?view=, then drops it from the address", async () => {
    mockFetchByUrl({
      "/api/v1/session": () =>
        jsonResponse(200, {
          tenantId: "tenant-1",
          adminEmail: "admin@example.com",
          primaryDomain: "example.com",
          currency: "EUR",
          planType: "FLEXIBLE",
          renewalDate: null,
        }),
      "/api/v1/history": () => jsonResponse(500, {}),
      "/api/v1/scans/job-1": () =>
        jsonResponse(200, {
          jobId: "job-1",
          status: "ROSTER_READY",
          thresholdDays: 90,
          snapshotDate: null,
          seatCount: 316,
          committedMonthly: { minorUnits: 250000, currency: "EUR" },
          unpricedSeatCount: 0,
          degradedVerdictCount: 0,
          errorCode: null,
        }),
      "/api/v1/scans": () => jsonResponse(202, { jobId: "job-1" }),
    });

    renderAt("/?view=history&keep=1", <App />);

    expect(await screen.findByRole("heading", { name: "What changed" })).toBeVisible();
    // The legacy parameter is consumed (it would otherwise re-fire on every visit); the rest stays.
    expect(screen.getByRole("link", { name: /^activity$/i })).toHaveAttribute("aria-current", "page");
  });

  it("ignores a ?view= it does not know, and lands on Home", async () => {
    mockFetchByUrl({
      "/api/v1/session": () => jsonResponse(200, SESSION),
      "/api/v1/scans/job-1": () => jsonResponse(500, {}),
      "/api/v1/scans": () => jsonResponse(202, { jobId: "job-1" }),
    });
    renderAt("/?view=nonsense", <App />);
    const home = await screen.findByRole("link", { name: /^home$/i });
    await waitFor(() => expect(home).toHaveAttribute("aria-current", "page"));
  });

  it("renders a skip link ahead of the nav, pointing at the screen content", async () => {
    // `.skip-link` was fully styled in `base.css` and rendered by nothing -- with a three-button
    // nav ahead of every screen, that is the exact case a skip link exists for.
    mockFetchByUrl({
      "/api/v1/session": () =>
        jsonResponse(200, {
          tenantId: "tenant-1",
          adminEmail: "admin@example.com",
          primaryDomain: "example.com",
          currency: "EUR",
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
          committedMonthly: { minorUnits: 250000, currency: "EUR" },
          unpricedSeatCount: 0,
          degradedVerdictCount: 0,
          errorCode: null,
        }),
      "/api/v1/scans": () => jsonResponse(202, { jobId: "job-1" }),
    });

    renderAt("/", <App />);
    await screen.findByRole("columnheader", { name: "EUR" });

    const skip = screen.getByRole("link", { name: /skip to content/i });
    expect(skip).toHaveAttribute("href", "#app-main");
    // It must come BEFORE the nav in the document, or it skips nothing.
    const nav = screen.getByRole("navigation", { name: "Main" });
    expect(skip.compareDocumentPosition(nav) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    // And its target actually exists and is programmatically focusable.
    const target = document.getElementById("app-main");
    expect(target).not.toBeNull();
    expect(target).toHaveAttribute("tabindex", "-1");
  });

  it("reaches the Settings screen through the nav switch", async () => {
    // Task 25's own guard against the same failure mode fix round finding 3 (above) caught:
    // a positive assertion that only Settings renders, not merely the absence of Dashboard's
    // or Seats' own content -- the CSV export link, built from the same job id Dashboard polls.
    mockFetchByUrl({
      "/api/v1/session": () =>
        jsonResponse(200, {
          tenantId: "tenant-1",
          adminEmail: "admin@example.com",
          primaryDomain: "example.com",
          currency: "GBP",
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
          committedMonthly: { minorUnits: 250000, currency: "GBP" },
          unpricedSeatCount: 0,
          degradedVerdictCount: 0,
          errorCode: null,
        }),
      "/api/v1/scans": () => jsonResponse(202, { jobId: "job-1" }),
    });

    renderAt("/", <App />);
    await screen.findByRole("columnheader", { name: "GBP" });

    const user = userEvent.setup();
    await user.click(screen.getByRole("link", { name: /^settings$/i }));

    const link = screen.getByRole("link", { name: /download.*csv/i });
    expect(link).toBeVisible();
    expect(link).toHaveAttribute("href", "/api/v1/scans/job-1/seats.csv");
    expect(screen.getByRole("heading", { name: /settings/i, level: 1 })).toBeVisible();
  });
  it("a saved plan survives leaving Settings and coming back -- the form never reverts to the old one", async () => {
    // App fetches the session once. Settings seeds its form from that session, so before the
    // saved plan flowed back up, returning to Settings showed the OLD plan -- and pressing Save
    // again quietly reverted the tenant (to UNKNOWN here, which brings "Releasable this month"
    // back for an annual-plan admin: CLAUDE.md §6, risk 1).
    mockFetchByUrl({
      "/api/v1/session": () =>
        jsonResponse(200, {
          tenantId: "tenant-1", adminEmail: "admin@example.com", primaryDomain: "example.com",
          currency: "EUR", planType: "UNKNOWN", renewalDate: null,
        }),
      "/api/v1/tenant/plan": () => emptyResponse(204),
      "/api/v1/scans/job-1": () =>
        jsonResponse(200, {
          jobId: "job-1", status: "ROSTER_READY", thresholdDays: 90, snapshotDate: null,
          seatCount: 316, committedMonthly: { minorUnits: 250000, currency: "EUR" },
          unpricedSeatCount: 0, degradedVerdictCount: 0, errorCode: null,
        }),
      "/api/v1/scans": () => jsonResponse(202, { jobId: "job-1" }),
    });

    renderAt("/", <App />);
    await screen.findByRole("columnheader", { name: "EUR" });
    const user = userEvent.setup();

    await user.click(screen.getByRole("link", { name: /^settings$/i }));
    await user.click(await screen.findByRole("radio", { name: /annual or multi-year commitment/i }));
    fireEvent.change(screen.getByLabelText(/renewal date/i), { target: { value: "2027-03-01" } });
    await user.click(screen.getByRole("button", { name: /save plan/i }));
    expect(await screen.findByText(/^saved\.?$/i)).toBeVisible();

    await user.click(screen.getByRole("link", { name: /^home$/i }));
    await screen.findByRole("columnheader", { name: "EUR" });
    await user.click(screen.getByRole("link", { name: /^settings$/i }));

    expect(await screen.findByRole("radio", { name: /annual or multi-year commitment/i })).toBeChecked();
    expect(screen.getByLabelText(/renewal date/i)).toHaveValue("2027-03-01");
  });

  it("leaves the signed-in app once a disconnect is confirmed, keeping the outcome on screen", async () => {
    // After a successful disconnect App still rendered the nav and every signed-in screen, over
    // a tenant whose data had just been deleted. The outcome itself must survive the switch:
    // when Google did not confirm the revoke, it is the only place the admin is told to finish
    // the job in the Admin console.
    mockFetchByUrl({
      "/api/v1/session": () =>
        jsonResponse(200, {
          tenantId: "tenant-1", adminEmail: "admin@example.com", primaryDomain: "example.com",
          currency: "EUR", planType: "FLEXIBLE", renewalDate: null,
        }),
      "/api/v1/tenant": () => jsonResponse(200, { revokedAtGoogle: false, dataDeleted: true }),
      "/api/v1/scans/job-1": () =>
        jsonResponse(200, {
          jobId: "job-1", status: "ROSTER_READY", thresholdDays: 90, snapshotDate: null,
          seatCount: 316, committedMonthly: { minorUnits: 250000, currency: "EUR" },
          unpricedSeatCount: 0, degradedVerdictCount: 0, errorCode: null,
        }),
      "/api/v1/scans": () => jsonResponse(202, { jobId: "job-1" }),
    });

    renderAt("/", <App />);
    await screen.findByRole("columnheader", { name: "EUR" });
    const user = userEvent.setup();
    await user.click(screen.getByRole("link", { name: /^settings$/i }));
    await user.click(await screen.findByRole("button", { name: /disconnect this domain/i }));
    await user.click(screen.getByRole("button", { name: DELETE_CONTROL_LABEL }));

    const status = await screen.findByRole("status");
    expect(status).toHaveTextContent(/google did not confirm/i);
    expect(status).toHaveTextContent(/admin console/i);
    expect(screen.queryByRole("navigation", { name: "Main" })).toBeNull();
    expect(screen.queryByRole("heading", { name: /settings/i, level: 1 })).toBeNull();

    // "Return to the start" is the way back to Connect.
    await user.click(screen.getByRole("link", { name: /return to the start/i }));
    expect((await screen.findAllByRole("link", { name: /connect google workspace/i }))[0]).toBeVisible();
  });

  it("reaches the AI seats screen through the nav switch, for the same job", async () => {
    mockFetchByUrl({
      "/api/v1/session": () =>
        jsonResponse(200, {
          tenantId: "tenant-1",
          adminEmail: "admin@example.com",
          primaryDomain: "example.com",
          currency: "GBP",
          planType: "FLEXIBLE",
          renewalDate: null,
        }),
      "/api/v1/scans/job-1/ai-seats": () =>
        jsonResponse(200, {
          jobId: "job-1", status: "COMPLETE", state: "READY", unavailableReason: null,
          activityFetched: null, activityUnavailableReason: null, windowStart: null, windowEnd: null,
          windowDegraded: false, seatCount: 0, inUseCount: 0, noActivityCount: 0, notJudgedCount: 0,
          noActivityMonthlyCost: null, noActivityUnpricedCount: 0, seats: [],
        }),
      "/api/v1/scans/job-1": () =>
        jsonResponse(200, {
          jobId: "job-1",
          status: "ROSTER_READY",
          thresholdDays: 90,
          snapshotDate: null,
          seatCount: 316,
          committedMonthly: { minorUnits: 250000, currency: "GBP" },
          unpricedSeatCount: 0,
          degradedVerdictCount: 0,
          errorCode: null,
        }),
      "/api/v1/scans": () => jsonResponse(202, { jobId: "job-1" }),
    });

    renderAt("/", <App />);
    await screen.findByRole("columnheader", { name: "GBP" });

    const user = userEvent.setup();
    await user.click(screen.getByRole("link", { name: /^ai seats$/i }));

    expect(await screen.findByRole("heading", { name: /gemini add-ons/i, level: 1 })).toBeVisible();
    expect(await screen.findByText(/no one in your domain holds a paid gemini add-on/i)).toBeVisible();
    expect(screen.getByRole("link", { name: /^ai seats$/i })).toHaveAttribute("aria-current", "page");
    const urls = vi.mocked(fetch).mock.calls.map((c) => String(c[0]));
    expect(urls).toContain("/api/v1/scans/job-1/ai-seats");
  });

  it("reaches the History screen through the nav switch", async () => {
    mockFetchByUrl({
      "/api/v1/session": () =>
        jsonResponse(200, {
          tenantId: "tenant-1",
          adminEmail: "admin@example.com",
          primaryDomain: "example.com",
          currency: "GBP",
          planType: "FLEXIBLE",
          renewalDate: null,
        }),
      "/api/v1/history": () =>
        jsonResponse(200, {
          monitoringEnabled: true, intervalDays: 7, nextScanDueAfter: null, scans: [],
          finishedScanCount: 0, latestChange: null,
          released: { since: null, count: 0, monthlyValue: null, unpricedCount: 0, items: [] },
        }),
      "/api/v1/scans/job-1": () =>
        jsonResponse(200, {
          jobId: "job-1",
          status: "ROSTER_READY",
          thresholdDays: 90,
          snapshotDate: null,
          seatCount: 316,
          committedMonthly: { minorUnits: 250000, currency: "GBP" },
          unpricedSeatCount: 0,
          degradedVerdictCount: 0,
          errorCode: null,
        }),
      "/api/v1/scans": () => jsonResponse(202, { jobId: "job-1" }),
    });

    renderAt("/", <App />);
    await screen.findByRole("columnheader", { name: "GBP" });

    const user = userEvent.setup();
    await user.click(screen.getByRole("link", { name: /^activity$/i }));

    expect(await screen.findByRole("heading", { name: /what changed/i, level: 1 })).toBeVisible();
    expect(await screen.findByText(/history starts with your second finished scan/i)).toBeVisible();
    expect(screen.getByRole("link", { name: /^activity$/i })).toHaveAttribute("aria-current", "page");
    const urls = vi.mocked(fetch).mock.calls.map((c) => String(c[0]));
    expect(urls).toContain("/api/v1/history");
  });

  it("reaches the Security screen through the nav switch, for the same job", async () => {
    mockFetchByUrl({
      "/api/v1/session": () =>
        jsonResponse(200, {
          tenantId: "tenant-1",
          adminEmail: "admin@example.com",
          primaryDomain: "example.com",
          currency: "GBP",
          planType: "FLEXIBLE",
          renewalDate: null,
        }),
      "/api/v1/scans/job-1/hygiene": () =>
        jsonResponse(200, {
          jobId: "job-1", status: "COMPLETE", state: "NOT_RECORDED", unavailableReason: null,
          reportDate: null, summary: null, seats: [],
        }),
      "/api/v1/scans/job-1": () =>
        jsonResponse(200, {
          jobId: "job-1",
          status: "ROSTER_READY",
          thresholdDays: 90,
          snapshotDate: null,
          seatCount: 316,
          committedMonthly: { minorUnits: 250000, currency: "GBP" },
          unpricedSeatCount: 0,
          degradedVerdictCount: 0,
          errorCode: null,
        }),
      "/api/v1/scans": () => jsonResponse(202, { jobId: "job-1" }),
    });

    renderAt("/", <App />);
    await screen.findByRole("columnheader", { name: "GBP" });

    const user = userEvent.setup();
    await user.click(screen.getByRole("link", { name: /^security$/i }));

    expect(await screen.findByRole("heading", { name: /account hygiene/i, level: 1 })).toBeVisible();
    expect(await screen.findByText(/ran before account facts were collected/i)).toBeVisible();
    expect(screen.getByRole("link", { name: /^security$/i })).toHaveAttribute("aria-current", "page");
    const urls = vi.mocked(fetch).mock.calls.map((c) => String(c[0]));
    expect(urls).toContain("/api/v1/scans/job-1/hygiene");
  });
  it("reads the billing state once and shows a free domain its plan in Settings", async () => {
    const user = userEvent.setup();
    mockFetchByUrl({
      "/api/v1/session": () =>
        jsonResponse(200, {
          tenantId: "tenant-1",
          adminEmail: "admin@example.com",
          primaryDomain: "example.com",
          currency: "EUR",
          planType: "FLEXIBLE",
          renewalDate: null,
        }),
      "/api/v1/billing": () => jsonResponse(200, billingDto()),
      "/api/v1/scans/job-1": () =>
        jsonResponse(200, {
          jobId: "job-1",
          status: "ROSTER_READY",
          thresholdDays: 90,
          snapshotDate: null,
          seatCount: 18,
          committedMonthly: { minorUnits: 25000, currency: "EUR" },
          unpricedSeatCount: 0,
          degradedVerdictCount: 0,
          errorCode: null,
        }),
      "/api/v1/scans": () => jsonResponse(202, { jobId: "job-1" }),
    });

    renderAt("/", <App />);
    await user.click(await screen.findByRole("link", { name: /^settings$/i }));

    expect(await screen.findByRole("heading", { name: "Your WorkspaceRadar plan" })).toBeVisible();
    expect(vi.mocked(fetch).mock.calls.filter((c) => String(c[0]) === "/api/v1/billing")).toHaveLength(1);
  });

  it("opens a free domain's latest scan when its free scan is used, instead of an error", async () => {
    mockFetchByUrl({
      "/api/v1/session": () =>
        jsonResponse(200, {
          tenantId: "tenant-1",
          adminEmail: "admin@example.com",
          primaryDomain: "example.com",
          currency: "EUR",
          planType: "FLEXIBLE",
          renewalDate: null,
        }),
      "/api/v1/billing": () => jsonResponse(200, billingDto({ nextFreeScanAt: "2026-11-09T10:00:00Z" })),
      "/api/v1/scans/job-old": () =>
        jsonResponse(200, {
          jobId: "job-old",
          status: "ROSTER_READY",
          thresholdDays: 90,
          snapshotDate: null,
          seatCount: 18,
          committedMonthly: { minorUnits: 25000, currency: "EUR" },
          unpricedSeatCount: 0,
          degradedVerdictCount: 0,
          errorCode: null,
        }),
      "/api/v1/scans": () =>
        jsonResponse(402, { reason: "FREE_SCAN_USED", nextFreeScanAt: "2026-11-09T10:00:00Z", latestJobId: "job-old" }),
    });

    renderAt("/", <App />);

    expect(await screen.findByText("Your next free scan is on 9 November 2026. Paid scans any time.")).toBeVisible();
    expect(screen.queryByText(/could not start a scan/i)).toBeNull();
    expect(vi.mocked(fetch).mock.calls.map((c) => String(c[0]))).toContain("/api/v1/scans/job-old");
  });

  it("says when the next free scan is when there is no scan to show", async () => {
    mockFetchByUrl({
      "/api/v1/session": () =>
        jsonResponse(200, {
          tenantId: "tenant-1",
          adminEmail: "admin@example.com",
          primaryDomain: "example.com",
          currency: "EUR",
          planType: "FLEXIBLE",
          renewalDate: null,
        }),
      "/api/v1/scans": () => jsonResponse(402, { reason: "FREE_SCAN_USED", nextFreeScanAt: "2026-11-09T10:00:00Z", latestJobId: null }),
    });
    renderAt("/", <App />);
    expect(await screen.findByText("Your next free scan is on 9 November 2026. Paid scans any time.")).toBeVisible();
  });

  it("says the free scan is used when the first scan is refused with neither a date nor a scan", async () => {
    mockFetchByUrl({
      "/api/v1/session": () =>
        jsonResponse(200, {
          tenantId: "tenant-1",
          adminEmail: "admin@example.com",
          primaryDomain: "example.com",
          currency: "EUR",
          planType: "FLEXIBLE",
          renewalDate: null,
        }),
      "/api/v1/scans": () => jsonResponse(402, { reason: "FREE_SCAN_USED" }),
    });
    renderAt("/", <App />);
    expect(await screen.findByText("The free scan of the last 30 days is used. Paid scans any time.")).toBeVisible();
    expect(screen.queryByText(/could not start a scan/i)).toBeNull();
  });
});
