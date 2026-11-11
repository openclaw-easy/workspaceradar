/**
 * The address is the view: each screen has a path, the old `?view=` and `/p/:id` links land where
 * they should, and the nav says where you are with `aria-current`.
 */
import { screen, waitFor } from "./test/render";
import { renderAt } from "./test/router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { useLocation } from "react-router";
import App from "./App";

/** Prints where the memory history is, so a test can assert the redirect target itself. */
function Where() {
  const { pathname, search } = useLocation();
  return <output data-testid="where">{pathname + search}</output>;
}

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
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

function signedIn() {
  vi.mocked(fetch).mockImplementation(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input);
    if (url === "/api/v1/session") return json(200, SESSION);
    if (url === "/api/v1/scans" && init?.method === "POST") return json(202, { jobId: "job-1" });
    if (url === "/api/v1/scans/job-1") {
      return json(200, {
        jobId: "job-1",
        status: "COMPLETE",
        thresholdDays: 90,
        snapshotDate: "2026-10-01",
        seatCount: 10,
        committedMonthly: { minorUnits: 10000, currency: "EUR" },
        unpricedSeatCount: 0,
        degradedVerdictCount: 0,
        errorCode: null,
      });
    }
    return new Response(null, { status: 404 });
  });
}

/** The path and query the app is at, read from the nav's own state: the active link. */
function activeLink() {
  return screen.getAllByRole("link").find((a) => a.getAttribute("aria-current") === "page");
}

describe("routes", () => {
  beforeEach(() => {
    vi.stubGlobal("fetch", vi.fn());
  });
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("shows the Seats screen at /people, with People active", async () => {
    signedIn();
    renderAt("/people", <App />);
    expect(await screen.findByRole("heading", { name: /^seats$/i, level: 1 })).toBeVisible();
    expect(activeLink()).toHaveAccessibleName("People");
  });

  it("opens /people on the filter in its query", async () => {
    signedIn();
    renderAt("/people?filter=DORMANT_ENABLED", <App />);
    expect(await screen.findByLabelText("More views")).toHaveValue("DORMANT_ENABLED");
  });

  it("shows the AI seats screen at /people/ai, with AI seats active and People not", async () => {
    signedIn();
    renderAt("/people/ai", <App />);
    await waitFor(() => expect(activeLink()).toHaveAccessibleName("AI seats"));
    expect(screen.getByRole("link", { name: "People" })).not.toHaveAttribute("aria-current");
  });

  it("shows the Activity screen at /activity", async () => {
    signedIn();
    renderAt("/activity", <App />);
    expect(await screen.findByRole("heading", { name: "What changed" })).toBeVisible();
    expect(activeLink()).toHaveAccessibleName("Activity");
  });

  it("shows Security and Settings at their paths", async () => {
    signedIn();
    renderAt("/security", <App />);
    await waitFor(() => expect(activeLink()).toHaveAccessibleName("Security"));
  });

  it("shows Settings at /settings", async () => {
    signedIn();
    renderAt("/settings", <App />);
    expect(await screen.findByRole("heading", { name: /settings/i, level: 1 })).toBeVisible();
    expect(activeLink()).toHaveAccessibleName("Settings");
  });

  it.each(["/unknown", "/", "/people/nowhere"])("sends %s to /home", async (path) => {
    signedIn();
    renderAt(path, <App />);
    await waitFor(() => expect(activeLink()).toHaveAccessibleName("Home"));
  });

  it("lands /p/abc on Home", async () => {
    signedIn();
    renderAt(
      "/p/abc",
      <>
        <App />
        <Where />
      </>,
    );
    await waitFor(() => expect(screen.getByTestId("where")).toHaveTextContent("/home?proposal=abc"));
    expect(activeLink()).toHaveAccessibleName("Home");
  });

  describe("a proposal link opened signed out", () => {
    afterEach(() => sessionStorage.clear());

    it("keeps the proposal for after the sign-in", async () => {
      vi.mocked(fetch).mockResolvedValue(new Response(null, { status: 401 }));
      renderAt("/p/abc%20d", <App />);
      await waitFor(() => expect(sessionStorage.getItem("wr.pendingProposal")).toBe("abc d"));
    });

    it("keeps nothing for any other path", async () => {
      vi.mocked(fetch).mockResolvedValue(new Response(null, { status: 401 }));
      renderAt("/people", <App />);
      await waitFor(() => expect(fetch).toHaveBeenCalled());
      expect(sessionStorage.getItem("wr.pendingProposal")).toBeNull();
    });

    it("opens Home on it once signed in, and only once", async () => {
      sessionStorage.setItem("wr.pendingProposal", "abc");
      signedIn();
      renderAt(
        "/home",
        <>
          <App />
          <Where />
        </>,
      );
      await waitFor(() => expect(screen.getByTestId("where")).toHaveTextContent("/home?proposal=abc"));
      expect(sessionStorage.getItem("wr.pendingProposal")).toBeNull();
    });

    it("still lands without storage", async () => {
      const getItem = vi.spyOn(Storage.prototype, "getItem").mockImplementation(() => {
        throw new Error("blocked");
      });
      const setItem = vi.spyOn(Storage.prototype, "setItem").mockImplementation(() => {
        throw new Error("blocked");
      });
      try {
        vi.mocked(fetch).mockResolvedValue(new Response(null, { status: 401 }));
        const { unmount } = renderAt("/p/abc", <App />);
        await waitFor(() => expect(setItem).toHaveBeenCalled());
        unmount();
        signedIn();
        renderAt("/home", <><App /><Where /></>);
        await waitFor(() => expect(activeLink()).toHaveAccessibleName("Home"));
        expect(screen.getByTestId("where")).toHaveTextContent(/^\/home$/);
      } finally {
        getItem.mockRestore();
        setItem.mockRestore();
      }
    });
  });

  it("maps /?view=history to Activity", async () => {
    signedIn();
    renderAt(
      "/?view=history",
      <>
        <App />
        <Where />
      </>,
    );
    expect(await screen.findByRole("heading", { name: "What changed" })).toBeVisible();
    expect(screen.getByTestId("where")).toHaveTextContent("/activity?tab=history");
    expect(activeLink()).toHaveAccessibleName("Activity");
  });

  it.each([
    ["seats", "People"],
    ["ai", "AI seats"],
    ["security", "Security"],
    ["settings", "Settings"],
    ["dashboard", "Home"],
  ])("maps /?view=%s to %s", async (view, name) => {
    signedIn();
    renderAt(`/?view=${view}`, <App />);
    await waitFor(() => expect(activeLink()).toHaveAccessibleName(name));
  });

  it("has six nav links and exactly one is current", async () => {
    signedIn();
    renderAt("/home", <App />);
    const nav = await screen.findByRole("navigation", { name: "Main" });
    await waitFor(() => expect(activeLink()).toBeDefined());
    const links = Array.from(nav.querySelectorAll("a"));
    expect(links.map((a) => a.textContent)).toEqual(["Home", "People", "AI seats", "Activity", "Security", "Settings"]);
    expect(links.filter((a) => a.getAttribute("aria-current") === "page")).toHaveLength(1);
  });

  it("shows Connect at any path when signed out", async () => {
    vi.mocked(fetch).mockResolvedValue(new Response(null, { status: 401 }));
    renderAt("/settings", <App />);
    expect((await screen.findAllByRole("link", { name: /connect google workspace/i }))[0]).toBeVisible();
    expect(screen.queryByRole("navigation", { name: "Main" })).toBeNull();
  });
});
