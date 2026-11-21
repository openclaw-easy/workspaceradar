import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { GoogleFlaggedDto } from "../api/types";
import { act, render, screen, within } from "../test/render";
import { SINCE_SCAN_FLAGGED_LABEL, SINCE_SCAN_LATEST_FAILED, SINCE_SCAN_PARTLY, sinceScanCaption } from "./AdminLogCopy";
import GoogleFlaggedSection from "./GoogleFlaggedSection";

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
}

function flagged(over: Partial<GoogleFlaggedDto> = {}): GoogleFlaggedDto {
  return {
    jobId: "job-1", state: "READY", unavailableReason: null, months: 1, since: "2026-10-21", incomplete: false,
    rows: [
      { at: "2026-11-17T09:00:00Z", date: "2026-11-17", eventName: "account_disabled_password_leak", sentence: "Google disabled small@example.com after a password leak", seatId: "s1" },
      { at: "2026-11-02T09:00:00Z", date: "2026-11-02", eventName: "suspicious_login", sentence: "Google flagged a suspicious sign-in to bob@example.com", seatId: "s2" },
    ],
    ...over,
  };
}

/** Answers by URL: the 30-day view and the 6-month one, each as given. */
function route(thirty: () => Response, six: () => Response = thirty) {
  vi.mocked(fetch).mockImplementation(async (input) => {
    const url = String(input);
    if (url === "/api/v1/scans/job-1/google-flagged?months=6") return six();
    if (url === "/api/v1/scans/job-1/google-flagged") return thirty();
    return json(404, {});
  });
}

async function show() {
  await act(async () => {
    render(<GoogleFlaggedSection jobId="job-1" />);
  });
}

describe("GoogleFlaggedSection", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));
  afterEach(() => vi.unstubAllGlobals());

  it("lists Google's warnings by day with Google's event name in small type", async () => {
    route(() => json(200, flagged()));
    await show();
    expect(screen.getByRole("heading", { name: "Flagged by Google" })).toBeVisible();
    expect(screen.getByText(/^Google's own warnings from its sign-in log\./)).toBeVisible();
    const items = screen.getAllByRole("listitem").map((li) => li.textContent);
    expect(items).toEqual([
      "17 November 2026: Google disabled small@example.com after a password leak.account_disabled_password_leak",
      "2 November 2026: Google flagged a suspicious sign-in to bob@example.com.suspicious_login",
    ]);
  });

  it("wraps a long address or event name rather than clipping it at a phone's width", async () => {
    route(() => json(200, flagged()));
    await show();
    for (const li of screen.getAllByRole("listitem")) expect(li).toHaveStyle({ overflowWrap: "anywhere" });
  });

  it("asks for six months on request", async () => {
    route(() => json(200, flagged({ rows: [] })), () => json(200, flagged({ months: 6, rows: [] })));
    await show();
    expect(screen.getByText("No warnings in Google's sign-in log in the last 30 days.")).toBeVisible();
    await userEvent.click(screen.getByRole("button", { name: "Show 6 months of Google's warnings" }));
    expect(await screen.findByText("No warnings in Google's sign-in log in the last 6 months.")).toBeVisible();
    expect(vi.mocked(fetch).mock.calls.map((c) => String(c[0]))).toContain("/api/v1/scans/job-1/google-flagged?months=6");
    expect(screen.queryByRole("button", { name: "Show 6 months of Google's warnings" })).toBeNull();
  });

  it("never reads a partly read log as no warnings", async () => {
    route(() => json(200, flagged({ incomplete: true, rows: [] })));
    await show();
    expect(screen.getByText(/^Part of Google's sign-in log could not be read on this scan\./)).toBeVisible();
    expect(screen.queryByText(/No warnings/)).toBeNull();
  });

  it("says a log it could not read could not be read", async () => {
    route(() => json(200, flagged({ state: "UNAVAILABLE", rows: [], since: null })));
    await show();
    expect(screen.getByText(/could not be read on this scan, so no warnings are shown\. That does not mean there were none\./)).toBeVisible();
    expect(screen.queryByRole("button")).toBeNull();
  });

  it("says when it could not load, never blank", async () => {
    route(() => json(500, {}));
    await show();
    expect(screen.getByRole("heading", { name: "Flagged by Google" })).toBeVisible();
    expect(screen.getByText("Could not load Google's warnings right now.")).toBeVisible();
  });

  it("keeps the 30-day rows, with a note, when the six-month read fails", async () => {
    route(() => json(200, flagged()), () => json(500, {}));
    await show();
    await userEvent.click(screen.getByRole("button", { name: "Show 6 months of Google's warnings" }));
    expect(await screen.findByText("Could not load Google's warnings right now.")).toBeVisible();
    expect(screen.getByText(/after a password leak/)).toBeVisible();
    expect(screen.getByRole("button", { name: "Show 6 months of Google's warnings" })).toBeVisible();
  });

  it.each(["PENDING", "NOT_RECORDED"] as const)("draws nothing while %s", async (state) => {
    route(() => json(200, flagged({ state, rows: [] })));
    await show();
    expect(screen.queryByRole("heading")).toBeNull();
  });

  it("steps aside for an answer of the wrong shape, or a 404", async () => {
    route(() => json(200, { state: "READY" }));
    await show();
    expect(screen.queryByRole("heading")).toBeNull();
  });

  it("shows Google's warnings the daily check found since this scan, in their own block", async () => {
    route(() =>
      json(
        200,
        flagged({
          sinceScan: {
            checkedAt: "2026-11-20T06:00:00Z", checkedOn: "2026-11-20", checkedTime: "07:00", incomplete: true,
            rows: [{ at: "2026-11-20T05:00:00Z", date: "2026-11-20", eventName: "account_disabled_hijacked", sentence: "Google disabled carol@example.com as hijacked", seatId: "s3" }],
          },
        }),
      ),
    );
    await show();
    const since = screen.getByRole("region", { name: SINCE_SCAN_FLAGGED_LABEL });
    expect(within(since).getByText(/Google disabled carol@example.com as hijacked/)).toBeInTheDocument();
    expect(within(since).getByText(SINCE_SCAN_PARTLY)).toBeInTheDocument();
    expect(within(since).getByText(sinceScanCaption("20 November 2026", "07:00"))).toBeInTheDocument();
  });

  it("draws no empty list when the daily check has only a note", async () => {
    route(() => json(200, flagged({ sinceScan: { checkedAt: "x", checkedOn: "2026-11-20", checkedTime: "07:00", incomplete: true, rows: [], latestCheckFailed: true } })));
    await show();
    const since = screen.getByRole("region", { name: SINCE_SCAN_FLAGGED_LABEL });
    expect(within(since).queryByRole("list")).toBeNull();
    expect(within(since).getByText(SINCE_SCAN_LATEST_FAILED)).toBeInTheDocument();
  });
});
