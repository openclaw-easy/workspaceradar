import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { AdminLogDto } from "../api/types";
import { act, render, screen, within } from "../test/render";
import AdminLogSection, { ADMIN_LOG_FOOTER, ADMIN_LOG_INTRO, ADMIN_LOG_NOT_READ, ADMIN_LOG_NOTHING, ADMIN_LOG_NOTHING_FULL, TRUNCATED } from "./AdminLogSection";

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
}

function view(over: Partial<AdminLogDto> = {}): AdminLogDto {
  return {
    jobId: "job-1",
    state: "READY",
    unavailableReason: null,
    windowEnd: "2026-11-19T08:00:00Z",
    full: false,
    unreadGroups: [],
    truncated: false,
    days: [
      {
        date: "2026-11-18",
        rows: [
          {
            at: "2026-11-18T08:25:00Z", time: "09:25", group: "SETTINGS", eventNames: ["CHANGE_APPLICATION_SETTING"],
            sentence: "admin@x.test changed 4 Gmail settings", settings: ["Autoforwarding changed (changed 3 times)", "Spam filter changed"],
            automatic: false, evidenceUrl: "/api/v1/scans/job-1/admin-log/evidence/CHANGE_APPLICATION_SETTING",
          },
          {
            at: "2026-11-18T07:00:00Z", time: "08:00", group: "SIGN_IN", eventNames: ["TURN_OFF_2_STEP_VERIFICATION"],
            sentence: "admin@x.test turned off 2-step verification for erin@x.test", settings: [], automatic: false, evidenceUrl: null,
          },
        ],
      },
      {
        date: "2026-11-10",
        rows: [
          {
            at: "2026-11-10T08:00:00Z", time: "09:00", group: "ACCOUNTS", eventNames: ["SUSPEND_USER"],
            sentence: "Google or an automated process suspended leaver@x.test", settings: [], automatic: true, evidenceUrl: null,
          },
        ],
      },
    ],
    ...over,
  };
}

async function show(response: Response) {
  vi.mocked(fetch).mockResolvedValueOnce(response);
  await act(async () => {
    render(<AdminLogSection jobId="job-1" />);
  });
}

describe("AdminLogSection", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));
  afterEach(() => vi.unstubAllGlobals());

  it("lists the scan's admin changes by day, newest first, with Google's event names and the evidence link", async () => {
    await show(jsonResponse(200, view()));
    expect(vi.mocked(fetch).mock.calls[0][0]).toBe("/api/v1/scans/job-1/admin-log");
    expect(screen.getByRole("heading", { name: "Admin changes" })).toBeVisible();
    expect(screen.getByText(ADMIN_LOG_INTRO)).toBeVisible();
    expect(screen.getByText(ADMIN_LOG_FOOTER)).toBeVisible();
    const days = screen.getAllByRole("listitem").map((li) => li.textContent);
    expect(days[0]).toContain("09:25");
    expect(screen.getByText("TURN_OFF_2_STEP_VERIFICATION")).toBeVisible();
    expect(screen.getByRole("link", { name: "Google's response" })).toHaveAttribute("href", "/api/v1/scans/job-1/admin-log/evidence/CHANGE_APPLICATION_SETTING");
    expect(screen.getByText("automatic")).toBeVisible();
  });

  it("collapses a day's settings into one row that opens to one line per setting", async () => {
    await show(jsonResponse(200, view()));
    expect(screen.queryByText("Spam filter changed")).not.toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: /admin@x\.test changed 4 Gmail settings/ }));
    expect(screen.getByText("Autoforwarding changed (changed 3 times)")).toBeVisible();
    expect(screen.getByText("Spam filter changed")).toBeVisible();
  });

  it("filters by kind", async () => {
    await show(jsonResponse(200, view()));
    await userEvent.click(screen.getByRole("button", { name: "Accounts and leavers" }));
    expect(screen.getByText(/suspended leaver@x\.test/)).toBeVisible();
    expect(screen.queryByText(/2-step verification/)).not.toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Access and sign-in" }));
    expect(screen.getByText(/turned off 2-step verification/)).toBeVisible();
    expect(screen.queryByText(/Gmail settings/)).not.toBeInTheDocument();
  });

  it("shows six months on request, and says how long setting changes are kept", async () => {
    await show(jsonResponse(200, view()));
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(200, view({ full: true })));
    await userEvent.click(screen.getByRole("button", { name: "Show 6 months" }));
    expect(vi.mocked(fetch).mock.calls[1][0]).toBe("/api/v1/scans/job-1/admin-log?full=true");
    expect(await screen.findByText("Setting changes are kept for 35 days.")).toBeVisible();
  });

  it("a partly read log names the groups it could not read and never says there were none", async () => {
    await show(jsonResponse(200, view({ unreadGroups: ["SETTINGS", "LICENSING"], days: [] })));
    expect(
      screen.getByText(
        "Part of Google's admin log could not be read on this scan (app settings, automatic licensing). Changes of those kinds are not listed, which does not mean there were none.",
      ),
    ).toBeVisible();
    expect(screen.queryByText(ADMIN_LOG_NOTHING)).not.toBeInTheDocument();
  });

  it("says when the log could not be read at all, and when there was nothing", async () => {
    await show(jsonResponse(200, view({ state: "UNAVAILABLE", days: [] })));
    expect(screen.getByText(ADMIN_LOG_NOT_READ)).toBeVisible();
  });

  it("an empty read log says nothing changed of the kinds Radar reads", async () => {
    await show(jsonResponse(200, view({ days: [] })));
    expect(screen.getByText(ADMIN_LOG_NOTHING)).toBeVisible();
  });

  it("renders nothing while the scan runs, for a scan from before the read, or when the endpoint is missing", async () => {
    for (const r of [jsonResponse(200, view({ state: "PENDING", days: [] })), jsonResponse(200, view({ state: "NOT_RECORDED", days: [] })), jsonResponse(404, {})]) {
      vi.mocked(fetch).mockResolvedValueOnce(r);
      let container!: HTMLElement;
      await act(async () => {
        container = render(<AdminLogSection jobId="job-1" />).container;
      });
      expect(within(container).queryByRole("heading")).toBeNull();
    }
  });

  it("says when only the newest rows are shown", async () => {
    await show(jsonResponse(200, view({ truncated: true })));
    expect(screen.getByText(TRUNCATED)).toBeVisible();
  });

  it("an empty six-month read says six months, not 30 days", async () => {
    await show(jsonResponse(200, view()));
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(200, view({ full: true, days: [] })));
    await userEvent.click(screen.getByRole("button", { name: "Show 6 months" }));
    expect(await screen.findByText(ADMIN_LOG_NOTHING_FULL)).toBeVisible();
  });
});
