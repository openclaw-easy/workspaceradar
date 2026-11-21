import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { AdminLogDto } from "../api/types";
import { act, render, screen, within } from "../test/render";
import AdminLogSection from "./AdminLogSection";
import { ADMIN_LOG_FOOTER, ADMIN_LOG_INTRO, ADMIN_LOG_INTRO_FULL, FILTER_EMPTY, LOAD_FAILED, ADMIN_LOG_NOT_READ, ADMIN_LOG_NOTHING, ADMIN_LOG_NOTHING_FULL, SINCE_SCAN_ADMIN_LABEL, SINCE_SCAN_HEADING, SINCE_SCAN_LATEST_FAILED, SINCE_SCAN_NOTHING, SINCE_SCAN_PARTLY, sinceScanCaption, TRUNCATED } from "./AdminLogCopy";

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

  it("brings itself into view for /security#admin-changes once its own read has rendered the card (spec 2026-11-20 §2.4)", async () => {
    const original = Element.prototype.scrollIntoView;
    const scroll = vi.fn();
    Element.prototype.scrollIntoView = scroll;
    window.history.replaceState(null, "", "/security#admin-changes");
    try {
      let land: (r: Response) => void = () => {};
      vi.mocked(fetch).mockImplementation((input) =>
        String(input) === "/api/v1/scans/job-1/admin-log" ? new Promise<Response>((resolve) => (land = resolve)) : Promise.resolve(new Response(null, { status: 404 })),
      );
      render(<AdminLogSection jobId="job-1" />);
      expect(scroll).not.toHaveBeenCalled();
      await act(async () => land(jsonResponse(200, view())));
      expect(scroll).toHaveBeenCalledTimes(1);
      expect(scroll.mock.contexts[0]).toBe(document.getElementById("admin-changes"));
      expect(document.getElementById("admin-changes")).toHaveAttribute("aria-labelledby", "admin-log-heading");
    } finally {
      Element.prototype.scrollIntoView = original;
      window.history.replaceState(null, "", "/");
    }
  });

  it("scrolls for /security#admin-changes when a pending log turns READY on a later read", async () => {
    const original = Element.prototype.scrollIntoView;
    const scroll = vi.fn();
    Element.prototype.scrollIntoView = scroll;
    window.history.replaceState(null, "", "/security#admin-changes");
    try {
      let reads = 0;
      vi.mocked(fetch).mockImplementation(async (input) =>
        String(input) === "/api/v1/scans/job-1/admin-log"
          ? jsonResponse(200, ++reads === 1 ? view({ state: "PENDING", days: [] }) : view())
          : new Response(null, { status: 404 }),
      );
      let rerender: (ui: React.ReactElement) => void = () => {};
      await act(async () => {
        rerender = render(<AdminLogSection jobId="job-1" scanStatus="RUNNING" />).rerender;
      });
      expect(document.getElementById("admin-changes")).toBeNull();
      expect(scroll).not.toHaveBeenCalled();
      await act(async () => rerender(<AdminLogSection jobId="job-1" scanStatus="COMPLETE" />));
      expect(scroll).toHaveBeenCalledTimes(1);
      expect(scroll.mock.contexts[0]).toBe(document.getElementById("admin-changes"));
    } finally {
      Element.prototype.scrollIntoView = original;
      window.history.replaceState(null, "", "/");
    }
  });

  it("opens straight in the 6-month view for ?adminLog=full, the view Ask Radar's mail-access count is of (ruling 366)", async () => {
    window.history.replaceState(null, "", "/security?adminLog=full#admin-changes");
    try {
      vi.mocked(fetch).mockImplementation(async (input) =>
        String(input) === "/api/v1/scans/job-1/admin-log?full=true" ? jsonResponse(200, view({ full: true })) : new Response(null, { status: 404 }),
      );
      await act(async () => {
        render(<AdminLogSection jobId="job-1" />);
      });
      expect(vi.mocked(fetch).mock.calls.map((c) => String(c[0]))).toEqual(["/api/v1/scans/job-1/admin-log?full=true"]);
      expect(screen.getByText(ADMIN_LOG_INTRO_FULL)).toBeVisible();
      expect(screen.queryByRole("button", { name: "Show 6 months of admin changes" })).not.toBeInTheDocument();
    } finally {
      window.history.replaceState(null, "", "/");
    }
  });

  it("lists the scan's admin changes by day, newest first, with Google's event names and the evidence link", async () => {
    await show(jsonResponse(200, view()));
    expect(vi.mocked(fetch).mock.calls[0][0]).toBe("/api/v1/scans/job-1/admin-log");
    expect(screen.getByRole("heading", { name: "Admin changes" })).toBeVisible();
    expect(screen.getByText(ADMIN_LOG_INTRO)).toBeVisible();
    expect(screen.getByText(ADMIN_LOG_FOOTER)).toBeVisible();
    const days = screen.getAllByRole("listitem").map((li) => li.textContent);
    expect(days[0]).toContain("09:25");
    expect(screen.getByText("TURN_OFF_2_STEP_VERIFICATION")).toBeVisible();
    expect(screen.getByRole("link", { name: /^Google's response\s*\(opens in a new tab\)$/ })).toHaveAttribute("href", "/api/v1/scans/job-1/admin-log/evidence/CHANGE_APPLICATION_SETTING");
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
    await userEvent.click(screen.getByRole("button", { name: "Show 6 months of admin changes" }));
    expect(vi.mocked(fetch).mock.calls[1][0]).toBe("/api/v1/scans/job-1/admin-log?full=true");
    expect(await screen.findByText("Setting changes are kept for 35 days.")).toBeVisible();
    expect(screen.getByText(ADMIN_LOG_INTRO_FULL)).toBeVisible();
    expect(screen.queryByText(ADMIN_LOG_INTRO)).not.toBeInTheDocument();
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
    await userEvent.click(screen.getByRole("button", { name: "Show 6 months of admin changes" }));
    expect(await screen.findByText(ADMIN_LOG_NOTHING_FULL)).toBeVisible();
  });

  it("a filter with no matching rows says so", async () => {
    await show(jsonResponse(200, view({ days: [view().days[1]] })));
    await userEvent.click(screen.getByRole("button", { name: "Settings" }));
    expect(screen.getByText(FILTER_EMPTY)).toBeVisible();
  });

  it("a failed read says so, never blank and never none", async () => {
    await show(jsonResponse(500, {}));
    expect(screen.getByText(LOAD_FAILED)).toBeVisible();
    expect(screen.queryByText(ADMIN_LOG_NOTHING)).not.toBeInTheDocument();
  });

  it("a failed six-month read keeps the 30-day list with the note, and can be asked again", async () => {
    await show(jsonResponse(200, view()));
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(500, {}));
    await userEvent.click(screen.getByRole("button", { name: "Show 6 months of admin changes" }));
    expect(await screen.findByText(LOAD_FAILED)).toBeVisible();
    expect(screen.getByText(ADMIN_LOG_INTRO)).toBeVisible();
    expect(screen.getByText(/changed 4 Gmail settings/)).toBeVisible();
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(200, view({ full: true })));
    await userEvent.click(screen.getByRole("button", { name: "Show 6 months of admin changes" }));
    expect(await screen.findByText(ADMIN_LOG_INTRO_FULL)).toBeVisible();
    expect(screen.queryByText(LOAD_FAILED)).not.toBeInTheDocument();
  });

  it("shows a loading note while the six-month read is out", async () => {
    await show(jsonResponse(200, view()));
    let answer!: (r: Response) => void;
    vi.mocked(fetch).mockReturnValueOnce(new Promise<Response>((resolve) => (answer = resolve)));
    await userEvent.click(screen.getByRole("button", { name: "Show 6 months of admin changes" }));
    expect(screen.getByRole("status")).toHaveTextContent("Loading admin changes");
    await act(async () => answer(jsonResponse(200, view({ full: true }))));
    expect(screen.queryByRole("status")).toBeNull();
  });

  it("shows what the daily check found since this scan above the list, set apart, with its time and a partial note", async () => {
    await show(
      jsonResponse(
        200,
        view({
          sinceScan: {
            checkedAt: "2026-11-20T06:00:00Z", checkedOn: "2026-11-20", checkedTime: "07:00", unreadGroups: ["SETTINGS"],
            days: [
              {
                date: "2026-11-20",
                rows: [
                  {
                    at: "2026-11-20T05:40:00Z", time: "06:40", group: "ADMIN_ACCESS", eventNames: ["ASSIGN_ROLE"],
                    sentence: "admin@x.test assigned an account Radar matches at the next scan an admin role", settings: [], automatic: false, evidenceUrl: null,
                  },
                ],
              },
            ],
          },
        }),
      ),
    );
    const since = screen.getByRole("region", { name: SINCE_SCAN_ADMIN_LABEL });
    expect(within(since).getByText(sinceScanCaption("20 November 2026", "07:00"))).toBeInTheDocument();
    expect(within(since).getByText(SINCE_SCAN_PARTLY)).toBeInTheDocument();
    expect(within(since).getByText("admin@x.test assigned an account Radar matches at the next scan an admin role")).toBeInTheDocument();
    expect(within(since).queryByRole("link")).toBeNull();
    expect(screen.getByText("admin@x.test turned off 2-step verification for erin@x.test")).toBeInTheDocument();
  });

  it("draws no daily-check block when the answer has none", async () => {
    await show(jsonResponse(200, view()));
    expect(screen.queryByRole("region", { name: SINCE_SCAN_ADMIN_LABEL })).toBeNull();
  });

  it("says nothing new, and that the latest check did not finish, and shows the block when the scan's own read failed", async () => {
    const since = { checkedAt: "2026-11-20T06:00:00Z", checkedOn: "2026-11-20", checkedTime: "07:00", unreadGroups: [], days: [], truncated: false, latestCheckFailed: true };
    await show(jsonResponse(200, view({ state: "UNAVAILABLE", days: [], sinceScan: since })));
    expect(screen.getByText(ADMIN_LOG_NOT_READ)).toBeInTheDocument();
    const block = screen.getByRole("region", { name: SINCE_SCAN_ADMIN_LABEL });
    expect(within(block).getByRole("heading", { name: SINCE_SCAN_HEADING })).toBeInTheDocument();
    expect(within(block).getByText(SINCE_SCAN_NOTHING)).toBeInTheDocument();
    expect(within(block).getByText(SINCE_SCAN_LATEST_FAILED)).toBeInTheDocument();
  });

  it("says when the daily check's rows are cut", async () => {
    const row = { at: "2026-11-20T05:40:00Z", time: "06:40", group: "ACCOUNTS" as const, eventNames: ["SUSPEND_USER"], sentence: "a suspended b", settings: [], automatic: false, evidenceUrl: null };
    await show(jsonResponse(200, view({ sinceScan: { checkedAt: "x", checkedOn: "2026-11-20", checkedTime: "07:00", unreadGroups: [], days: [{ date: "2026-11-20", rows: [row] }], truncated: true } })));
    expect(within(screen.getByRole("region", { name: SINCE_SCAN_ADMIN_LABEL })).getByText(TRUNCATED)).toBeInTheDocument();
  });
});
