/**
 * Home: the dashboard as it always was while the agent is off, and the agent's front page while
 * it is on. The session says which; the brief card and the agent's lead never show together.
 */
import userEvent from "@testing-library/user-event";
import { useState } from "react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { useLocation } from "react-router";
import type { HomeDto, ProposalDto, SavingsDto, ScanStatus, ScanStatusDto, SessionDto } from "../api/types";
import { homeDto, profileDto, proposalDto, routineDto } from "../test/agent";
import { jsonResponse } from "../test/billing";
import { renderAt } from "../test/router";
import { screen, waitFor, within } from "../test/render";
import Home from "./Home";

const session = (over: Partial<SessionDto> = {}): SessionDto => ({
  tenantId: "t1",
  adminEmail: "admin@example.com",
  primaryDomain: "example.com",
  currency: "EUR",
  planType: "FLEXIBLE",
  renewalDate: null,
  agentEnabled: false,
  suspensionsEnabled: false,
  agentName: null,
  ...over,
});

const status: ScanStatusDto = {
  jobId: "job-1",
  status: "COMPLETE",
  thresholdDays: 90,
  snapshotDate: "2026-10-26",
  seatCount: 20,
  committedMonthly: { minorUnits: 28800, currency: "EUR" },
  unpricedSeatCount: 0,
  degradedVerdictCount: 0,
  errorCode: null,
};

const savings: SavingsDto = {
  jobId: "job-1",
  status: "COMPLETE",
  snapshotDate: "2026-10-26",
  currency: "EUR",
  realisableNow: { minorUnits: 5400, currency: "EUR" },
  realisableAtRenewal: null,
  renewalDate: null,
  planType: "FLEXIBLE",
  dormantSeatCount: 4,
  unpricedDormantSeatCount: 0,
  suspendedDormantSeatCount: 0,
  unknownSeatCount: 0,
  activeSeatCount: 16,
  byProvenance: { ADMIN_DECLARED: { minorUnits: 5400, currency: "EUR" } },
  degradedVerdictCount: 0,
  pricedAt: "2026-10-26T08:00:00Z",
  lastLoginMisleadingCount: 0,
};

function serve(actionsEnabled = false, routines = [routineDto()], watch: HomeDto["watch"] = []) {
  vi.mocked(fetch).mockImplementation(async (input, init) => {
    const url = String(input);
    if (init?.method === "PUT") return new Response(null, { status: 204 });
    if (url.startsWith("/api/v1/agent/home")) return jsonResponse(200, homeDto({ agentName: "Radar", actionsEnabled, routines, watch, proposals: [proposalDto({ id: "p9" })] }));
    if (url === "/api/v1/agent/profile") return jsonResponse(200, profileDto());
    if (url === "/api/v1/scans/job-1/savings") return jsonResponse(200, savings);
    if (url === "/api/v1/scans/job-1/brief") return jsonResponse(200, { jobId: "job-1", writtenBy: "TEMPLATE", headline: "This week's brief", actions: [] });
    return new Response(null, { status: 404 });
  });
}

function renderHome(s: SessionDto, path = "/home") {
  return renderAt(path, <Home session={s} jobId="job-1" poll={{ data: status, error: null }} sessionCurrency="EUR" />);
}

const fetched = (prefix: string) => vi.mocked(fetch).mock.calls.some(([u]) => String(u).startsWith(prefix));

describe("Home", () => {
  beforeEach(() => {
    vi.stubGlobal("fetch", vi.fn());
    vi.stubGlobal("matchMedia", vi.fn().mockReturnValue({ matches: true, addEventListener: () => {}, removeEventListener: () => {} }));
    serve();
  });
  afterEach(() => vi.unstubAllGlobals());

  it("is the dashboard, brief and all, while the agent is off", async () => {
    renderHome(session());
    expect(screen.getByRole("heading", { level: 1, name: "Licence savings" })).toBeVisible();
    expect(await screen.findByText("This week's brief")).toBeVisible();
    expect(fetched("/api/v1/agent/")).toBe(false);
  });

  it("is the agent's front page while the agent is on", async () => {
    renderHome(session({ agentEnabled: true, agentName: "Radar" }));
    expect(screen.getByRole("heading", { level: 1, name: "Radar" })).toBeVisible();
    expect(screen.getByText("Your agent")).toBeVisible();
    expect(await screen.findByRole("heading", { level: 2, name: "Four seats are idle" })).toBeVisible();
    expect(fetched("/api/v1/agent/home?jobId=job-1")).toBe(true);
    await waitFor(() => expect(fetched("/api/v1/scans/job-1/savings")).toBe(true));
    expect(fetched("/api/v1/scans/job-1/brief")).toBe(false);
  });

  it("lists add-ons on idle accounts under Worth watching, and says how to price an unpriced one", async () => {
    serve(false, [routineDto()], [{ kind: "ADDON_ON_IDLE_SEAT", count: 2, monthlyMinor: null, currency: null, estimated: false, daysToRenewal: null }]);
    renderHome(session({ agentEnabled: true, agentName: "Radar" }));
    expect(await screen.findByText("2 add-ons on idle accounts, set a price in Settings to see what it costs")).toBeVisible();
  });

  it("puts the agent's lead above the savings figure", async () => {
    renderHome(session({ agentEnabled: true, agentName: "Radar" }));
    const lead = await screen.findByRole("heading", { level: 2, name: "Four seats are idle" });
    const hero = await screen.findByRole("region", { name: /releasable this month/i });
    expect(lead.compareDocumentPosition(hero) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  });

  it("puts the profile card under the savings figure", async () => {
    renderHome(session({ agentEnabled: true, agentName: "Radar" }));
    const hero = await screen.findByRole("region", { name: /releasable this month/i });
    const card = await screen.findByRole("heading", { name: "Your domain as I see it" });
    expect(hero.compareDocumentPosition(card) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  });

  it("puts the upgrade notice under the savings figure, above the card", async () => {
    const recent = new Date(Date.now() - 86_400_000).toISOString();
    serve(false, [routineDto({ enabled: true, recipient: "admin@example.com", enabledVia: "UPGRADE", enabledAt: recent })]);
    renderHome(session({ agentEnabled: true, agentName: "Radar" }));
    const hero = await screen.findByRole("region", { name: /releasable this month/i });
    const notice = await screen.findByText(/Your weekly briefing is on: Mondays from 07:00 to admin@example\.com/);
    const card = await screen.findByRole("heading", { name: "Your domain as I see it" });
    expect(hero.compareDocumentPosition(notice) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(notice.compareDocumentPosition(card) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  });

  it("keeps the card open and saying Saved. when a plan save reprices the scan", async () => {
    serve();
    function Harness() {
      const [s, setS] = useState(session({ agentEnabled: true, agentName: "Radar" }));
      const [polling, setPolling] = useState(false);
      return (
        <Home
          session={s}
          jobId="job-1"
          poll={{ data: polling ? null : status, error: null }}
          sessionCurrency="EUR"
          onSessionChange={setS}
          onRepriced={() => {
            setPolling(true);
            setTimeout(() => setPolling(false), 20);
          }}
        />
      );
    }
    renderAt("/home", <Harness />);
    await userEvent.click(await screen.findByRole("button", { name: "Flexible" }));
    expect(await screen.findByText("Saved.")).toBeVisible();
    await new Promise((r) => setTimeout(r, 80));
    expect(screen.getByText("Saved.")).toBeVisible();
    expect(screen.getByRole("heading", { name: "Your domain as I see it" })).toBeVisible();
    const profileReads = vi.mocked(fetch).mock.calls.filter(([u, i]) => String(u) === "/api/v1/agent/profile" && !i?.method);
    expect(profileReads).toHaveLength(1);
  });

  it("has no profile card while the agent is off", async () => {
    renderHome(session());
    await screen.findByText("This week's brief");
    expect(screen.queryByRole("heading", { name: "Your domain as I see it" })).not.toBeInTheDocument();
    expect(fetched("/api/v1/agent/profile")).toBe(false);
  });

  it("falls back to a plain name when the session carries none", () => {
    renderHome(session({ agentEnabled: true, agentName: null }));
    expect(screen.getByRole("heading", { level: 1, name: "Your agent" })).toBeVisible();
  });

  it("hands ?proposal= to the panel", async () => {
    renderHome(session({ agentEnabled: true, agentName: "Radar" }), "/home?proposal=p9");
    await waitFor(() => expect(document.activeElement).toHaveAttribute("id", "proposal-p9"));
  });

  it("gives the panel the plan the session declared, so an approval says what it does to the bill", async () => {
    serve(true);
    renderHome(session({ agentEnabled: true, agentName: "Radar", planType: "ANNUAL_COMMITMENT", renewalDate: "2027-03-01" }));
    await userEvent.click(await screen.findByRole("button", { name: "Approve" }));
    expect(await screen.findByText(/until renewal on 1 March 2027/)).toBeVisible();
  });

  /** Rule 8: an admin always sees a pending change to their domain, whatever became of the latest scan. */
  describe("a held approval while the latest scan has not finished", () => {
    const HOLD_TEXT = "Waiting for Google's permission to suspend users.";
    const scope = proposalDto({ id: "h2", kind: "SUSPEND_USER", skuId: null, skuName: null, monthlyMinor: null, currency: null, realisable: "NONE", primaryEmail: "h2@example.com", state: "APPROVED", holdReason: "SCOPE_REQUIRED" });
    const stale = proposalDto({ id: "h3", primaryEmail: "h3@example.com", state: "APPROVED", holdReason: "SCAN_STALE" });

    function serveHeld(rows: ProposalDto[] | (() => ProposalDto[]), canSuspend = false, onDecision?: () => Response, home?: Response) {
      vi.mocked(fetch).mockImplementation(async (input) => {
        const url = String(input);
        if (url === "/api/v1/agent/proposals?state=APPROVED&page=0&size=200") return jsonResponse(200, typeof rows === "function" ? rows() : rows);
        if (home && url.startsWith("/api/v1/agent/home")) return home.clone();
        if (url === "/api/v1/agent/settings") return jsonResponse(200, { timeZone: "Europe/Berlin", namesInEmail: false, agentName: "Radar", actionsEnabled: true, canSuspend });
        if (url.endsWith("/decision") && onDecision) return onDecision();
        if (url === "/api/v1/agent/proposals/h2") return jsonResponse(200, scope);
        return new Response(null, { status: 404 });
      });
    }

    function renderAtStatus(scanStatus: ScanStatus, path = "/home", errorCode: string | null = null) {
      function Address() {
        const l = useLocation();
        return <output aria-label="address">{`${l.pathname}${l.search}`}</output>;
      }
      return renderAt(
        path,
        <>
          <Home
            session={session({ agentEnabled: true, agentName: "Radar" })}
            jobId="job-1"
            poll={{ data: { ...status, status: scanStatus, errorCode, committedMonthly: null }, error: null }}
            sessionCurrency="EUR"
          />
          <Address />
        </>,
      );
    }

    const BRANCHES: [ScanStatus, RegExp][] = [
      ["QUEUED", /Reading your directory/],
      ["ROSTER_READY", /Checking which seats have actually been used/],
      ["FAILED", /Something went wrong on our side/],
    ];

    it.each(BRANCHES)("%s: the card, why it waits, the way to grant, and the way to stop it, beside the scan's own state", async (scanStatus, scanText) => {
      serveHeld([scope, stale]);
      renderAtStatus(scanStatus);
      expect(await screen.findByRole("heading", { name: "Approved, not finished" })).toBeVisible();
      const card = await screen.findByRole("article", { name: "Suspend the account" });
      expect(within(card).getByText(HOLD_TEXT)).toBeVisible();
      expect(within(card).getByRole("link", { name: "Allow in Google" })).toHaveAttribute("href", "/oauth2/grant?return=%2Fhome%3Fproposal%3Dh2");
      expect(within(card).getByRole("button", { name: "Withdraw approval, h2@example.com" })).toBeVisible();
      expect(screen.getByRole("button", { name: "Withdraw approval, h3@example.com" })).toBeVisible();
      expect(screen.getAllByRole("article")).toHaveLength(2);
      expect(screen.getByText(scanText)).toBeVisible();
      // Home's own read waits for a finished scan.
      expect(fetched("/api/v1/agent/home")).toBe(false);
    });

    it.each(BRANCHES)("%s: withdrawing works and says so", async (scanStatus) => {
      let rows = [scope];
      serveHeld(() => rows, false, () => {
        rows = [];
        return new Response(null, { status: 204 });
      });
      renderAtStatus(scanStatus);
      await userEvent.click(await screen.findByRole("button", { name: "Withdraw approval, h2@example.com" }));
      expect(await screen.findByText("Approval withdrawn. That change won't run.")).toBeVisible();
      await waitFor(() => expect(screen.queryByRole("article", { name: "Suspend the account" })).toBeNull());
      expect(screen.queryByRole("heading", { name: "Approved, not finished" })).toBeNull();
    });

    it.each(BRANCHES)("%s: back from the grant, says so, cleans the address, and waits for that card", async (scanStatus) => {
      serveHeld([scope], true);
      renderAtStatus(scanStatus, "/home?proposal=h2&granted=1");
      expect(await screen.findByText(/Permission granted\./)).toBeVisible();
      expect(await screen.findByRole("article", { name: "Suspend the account" })).toBeVisible();
      expect(screen.queryByRole("link", { name: "Allow in Google" })).toBeNull();
      await waitFor(() => expect(screen.getByRole("status", { name: "address" })).toHaveTextContent("/home?proposal=h2"));
      expect(screen.getByRole("status", { name: "address" })).not.toHaveTextContent("granted");
      await waitFor(() => expect(document.activeElement).toHaveAttribute("id", "proposal-h2"));
    });

    it("says when they could not be read, on a scan that failed too", async () => {
      vi.mocked(fetch).mockImplementation(async (input) =>
        String(input) === "/api/v1/agent/proposals?state=APPROVED&page=0&size=200" ? new Response(null, { status: 500 }) : new Response(null, { status: 404 }),
      );
      renderAtStatus("FAILED");
      expect(await screen.findByText(/Your approved changes didn't load/)).toBeVisible();
    });

    it("shows nothing extra when none is pending", async () => {
      serveHeld([]);
      renderAtStatus("FAILED");
      await waitFor(() => expect(fetched("/api/v1/agent/proposals?state=APPROVED")).toBe(true));
      expect(screen.queryByRole("heading", { name: "Approved, not finished" })).toBeNull();
      expect(screen.getByText(/Something went wrong on our side/)).toBeVisible();
    });

    it("with the agent off on the server, the scan's state stands alone", async () => {
      vi.mocked(fetch).mockImplementation(async () => new Response(null, { status: 404 }));
      renderAtStatus("QUEUED");
      await waitFor(() => expect(fetched("/api/v1/agent/proposals?state=APPROVED")).toBe(true));
      expect(screen.queryByText(/didn't load/)).toBeNull();
      expect(screen.getByText(/Reading your directory/)).toBeVisible();
    });

    it("a finished scan whose Home read failed still shows them, under its Retry", async () => {
      serveHeld([scope], false, undefined, new Response(null, { status: 500 }));
      renderAtStatus("COMPLETE");
      expect(await screen.findByText("What your agent found didn't load.")).toBeVisible();
      expect(await screen.findByRole("article", { name: "Suspend the account" })).toBeVisible();
    });
  });
});
