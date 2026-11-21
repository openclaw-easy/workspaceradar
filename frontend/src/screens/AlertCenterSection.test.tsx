import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { AlertCenterDto, AlertGroupDto } from "../api/types";
import { ALERT_GRANT_PARTIAL } from "../lib/actions";
import { act, screen, within } from "../test/render";
import { renderAt } from "../test/router";
import AlertCenterSection from "./AlertCenterSection";

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
}

const URL = "/api/v1/scans/job-1/alert-center";

function group(over: Partial<AlertGroupDto> = {}): AlertGroupDto {
  return {
    type: "Suspicious device activity", source: "Mobile device management", count: 2, latestOn: "2026-11-11", severity: "MEDIUM",
    open: 1, closed: 1, statusUnknown: 0, overlap: null, ...over,
  };
}

function dto(over: Partial<AlertCenterDto> = {}): AlertCenterDto {
  return {
    state: "READ", windowStart: "2026-10-22", windowEnd: "2026-11-21", groups: [], total: 0, high: 0, open: 0, partial: false,
    reason: null, refusedReason: null, consoleUrl: "https://admin.google.com/ac/ac", ...over,
  };
}

function route(answer: () => Response) {
  vi.mocked(fetch).mockImplementation(async (input) => (String(input) === URL ? answer() : json(404, {})));
}

async function show(path = "/security") {
  await act(async () => {
    renderAt(path, <AlertCenterSection jobId="job-1" scanStatus="COMPLETE" />);
  });
}

describe("AlertCenterSection", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));
  afterEach(() => vi.unstubAllGlobals());

  it("asks for this scan's alert read and heads the section with the spec's words, at #google-alerts", async () => {
    route(() => json(200, dto()));
    await show();
    expect(vi.mocked(fetch).mock.calls.map((c) => String(c[0]))).toEqual([URL]);
    const section = screen.getByRole("region", { name: "Google's alerts" });
    expect(section).toHaveAttribute("id", "google-alerts");
    expect(screen.getByText(/Radar only reads them\. It never deletes, closes or changes an alert\./)).toBeVisible();
  });

  it("OFFER quotes Google's wording, says Radar only reads, and the one button is the app's own grant, back to this section", async () => {
    route(() => json(200, dto({ state: "OFFER", windowStart: null, windowEnd: null })));
    await show();
    expect(screen.getByText(/Google's screen will say Radar can "See and delete your domain's alerts"/)).toBeVisible();
    expect(screen.getByText(/it never deletes, restores or changes an alert/)).toBeVisible();
    const button = screen.getByRole("link", { name: "Allow Radar to read Google's alerts" });
    expect(button).toHaveAttribute("href", "/oauth2/grant?feature=ALERT_CENTER&return=%2Fsecurity%3Fgrant%3DALERT_CENTER%23google-alerts");
    expect(screen.queryByText(/no alerts/)).toBeNull();
  });

  it("READ with no alerts says so, dated, with the edition note and the console link", async () => {
    route(() => json(200, dto()));
    await show();
    expect(screen.getByText("From 22 October 2026 to 21 November 2026, the day of this scan.")).toBeVisible();
    expect(screen.getByText("Google's alert center has no alerts for your domain from 22 October 2026 to 21 November 2026.")).toBeVisible();
    expect(screen.getByText(/exist only on some editions/)).toBeVisible();
    expect(screen.getByRole("link", { name: "Open the alert center in the Admin console" })).toHaveAttribute("href", "https://admin.google.com/ac/ac");
  });

  it("READ lists each type with count, severity, status and latest day, and marks what is said elsewhere", async () => {
    route(() =>
      json(200, dto({
        total: 4, high: 1, open: 2,
        groups: [
          group({ type: "Leaked password", source: "Google identity", count: 1, severity: "HIGH", open: 1, closed: 0, overlap: "ACCOUNT_WARNING", latestOn: "2026-11-12" }),
          group(),
          group({ type: "User granted Admin privilege", source: "User Changes", count: 1, severity: null, open: 0, closed: 0, statusUnknown: 1, overlap: "ADMIN_CHANGE" }),
        ],
      })),
    );
    await show();
    expect(screen.getByText("4 alerts, 1 of high severity, 2 still open.")).toBeVisible();
    const table = within(screen.getByRole("table", { name: "Google's alerts by type" }));
    const leaked = table.getByRole("rowheader", { name: /^Leaked password/ });
    expect(leaked).toHaveTextContent("Also under Google's account warnings, with the account.");
    const row = leaked.closest("tr")!;
    expect(within(row).getAllByText("High").length).toBeGreaterThan(0);
    expect(table.getAllByText("1 open, 1 closed").length).toBeGreaterThan(0);
    expect(table.getAllByText("Not given").length).toBeGreaterThan(0);
    expect(table.getByRole("rowheader", { name: /^User granted Admin privilege/ })).toHaveTextContent("Also under admin changes, with who made it.");
    expect(table.getAllByText("11 November 2026").length).toBeGreaterThan(0);
  });

  it("PARTIAL at the page cap says at least, never no alerts", async () => {
    route(() => json(200, dto({ state: "PARTIAL", partial: true, reason: "PAGE_CAP", total: 2, groups: [group()] })));
    await show();
    expect(screen.getByText(/had more alerts than Radar reads in one scan/)).toBeVisible();
    expect(screen.getByText("At least 2 alerts.")).toBeVisible();
    expect(screen.getAllByText("at least 2").length).toBeGreaterThan(0);
  });

  it("PARTIAL for any other reason does not claim there were too many (review M-1)", async () => {
    route(() => json(200, dto({ state: "PARTIAL", partial: true, reason: "TIME_BUDGET", total: 2, groups: [group()] })));
    await show();
    expect(screen.getByText("Part of Google's alert list could not be read on this scan, so each count is at least what is shown.")).toBeVisible();
    expect(screen.queryByText(/had more alerts than/)).toBeNull();
  });

  it("NOT_ALLOWED says Google refused the permission, with its code, and offers it again (ruling 924)", async () => {
    route(() => json(200, dto({ state: "NOT_ALLOWED", refusedReason: "HTTP_403:insufficientPermissions" })));
    await show();
    expect(screen.getByText(/Google did not accept Radar's permission to read the alerts on this scan \(Google's answer: HTTP_403:insufficientPermissions\)/)).toBeVisible();
    expect(screen.getByRole("link", { name: "Allow it again" })).toHaveAttribute("href", "/oauth2/grant?feature=ALERT_CENTER&return=%2Fsecurity%3Fgrant%3DALERT_CENTER%23google-alerts");
    expect(screen.queryByText(/has no alerts/)).toBeNull();
    expect(screen.queryByText(/next scan/)).toBeNull();
  });

  it.each([
    ["REFUSED", { refusedReason: "HTTP_403:forbidden" }, /Google did not let Radar read the alert center \(Google's answer: HTTP_403:forbidden\)/],
    ["UNREAD", { reason: "API_DISABLED" }, /could not be read on this scan.*does not mean there are no alerts/],
    ["NOT_READABLE", {}, /did not offer its alert list.*does not mean there are no alerts/],
    ["WAITING", {}, /still running/],
    ["NEXT_SCAN", {}, /Radar has the permission and reads Google's alerts on the next scan\./],
    ["SOMETHING_NEW", {}, /could not be read on this scan/],
  ] as const)("%s says what it is, never no alerts", async (state, extra, words) => {
    route(() => json(200, dto({ state: state as AlertCenterDto["state"], ...extra })));
    await show();
    expect(screen.getByText(words)).toBeVisible();
    expect(screen.queryByText(/has no alerts/)).toBeNull();
    expect(screen.queryByRole("table")).toBeNull();
  });

  it("OFF renders nothing, and a failed load says it is not none", async () => {
    route(() => json(200, dto({ state: "OFF" })));
    await show();
    expect(document.getElementById("google-alerts")).toBeNull();
    route(() => json(500, {}));
    await show();
    expect(screen.getByText("Could not load Google's alerts right now. That does not mean there are no alerts.")).toBeVisible();
  });

  it("a console link the answer did not get from Google's admin console is not linked", async () => {
    route(() => json(200, dto({ consoleUrl: "https://evil.example/ac" })));
    await show();
    expect(screen.queryByRole("link", { name: "Open the alert center in the Admin console" })).toBeNull();
  });

  it("answers its own grant's return trip, and only that one", async () => {
    route(() => json(200, dto({ state: "NEXT_SCAN" })));
    await show("/security?grant=ALERT_CENTER&granted=1");
    expect(screen.getByText("Permission granted.")).toBeVisible();
  });

  it("a partial grant names the alerts box", async () => {
    route(() => json(200, dto({ state: "OFFER" })));
    await show("/security?grant=ALERT_CENTER&grant_error=partial");
    expect(screen.getByText(ALERT_GRANT_PARTIAL)).toBeVisible();
  });

  it("another permission's return trip is not this section's", async () => {
    route(() => json(200, dto({ state: "OFFER" })));
    await show("/security?granted=1");
    expect(screen.queryByText("Permission granted.")).toBeNull();
  });
});
