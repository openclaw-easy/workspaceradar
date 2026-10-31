/**
 * Home: the dashboard as it always was while the agent is off, and the agent's front page while
 * it is on. The session says which; the brief card and the agent's lead never show together.
 */
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { SavingsDto, ScanStatusDto, SessionDto } from "../api/types";
import { homeDto, proposalDto } from "../test/agent";
import { jsonResponse } from "../test/billing";
import { renderAt } from "../test/router";
import { screen, waitFor } from "../test/render";
import Home from "./Home";

const session = (over: Partial<SessionDto> = {}): SessionDto => ({
  tenantId: "t1",
  adminEmail: "admin@example.com",
  primaryDomain: "example.com",
  currency: "EUR",
  planType: "FLEXIBLE",
  renewalDate: null,
  agentEnabled: false,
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

function serve(actionsEnabled = false) {
  vi.mocked(fetch).mockImplementation(async (input) => {
    const url = String(input);
    if (url.startsWith("/api/v1/agent/home")) return jsonResponse(200, homeDto({ agentName: "Radar", actionsEnabled, proposals: [proposalDto({ id: "p9" })] }));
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

  it("puts the agent's lead above the savings figure", async () => {
    renderHome(session({ agentEnabled: true, agentName: "Radar" }));
    const lead = await screen.findByRole("heading", { level: 2, name: "Four seats are idle" });
    const hero = await screen.findByRole("region", { name: /releasable this month/i });
    expect(lead.compareDocumentPosition(hero) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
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
});
