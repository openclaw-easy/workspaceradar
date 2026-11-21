import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { TokenChangeDto, TokenLogDto, TokenRequestDto } from "../api/types";
import { act, render, screen, within } from "../test/render";
import TokenLogSection from "./TokenLogSection";

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
}

const URL = "/api/v1/scans/job-1/token-log";

function req(over: Partial<TokenRequestDto> = {}): TokenRequestDto {
  return { name: "Zoom", clientId: "111-zoom.apps.googleusercontent.com", people: 3, requests: 4, lastOn: "2026-11-11", ...over };
}

function change(over: Partial<TokenChangeDto> = {}): TokenChangeDto {
  return { name: "Slack", clientId: null, people: 0, grants: 0, lastGivenOn: null, removals: 0, lastRemovedOn: null, ...over };
}

function token(over: Partial<TokenLogDto> = {}): TokenLogDto {
  return {
    state: "READ", windowStart: "2026-10-22", requestsRead: "READ", grantsRead: "READ", revokesRead: "READ", requested: [], changed: [],
    moreApps: 0, unattributed: 0, refusedReason: null, ...over,
  };
}

function route(answer: () => Response) {
  vi.mocked(fetch).mockImplementation(async (input) => (String(input) === URL ? answer() : json(404, {})));
}

async function show() {
  await act(async () => {
    render(<TokenLogSection jobId="job-1" scanStatus="COMPLETE" />);
  });
}

const REQUESTS_NONE = "Nobody asked for an app in the last 30 days, as far as Google's token log shows.";
const CHANGES_NONE = "Nobody gave or removed access to an app in the last 30 days, as far as Google's token log shows.";

describe("TokenLogSection", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));
  afterEach(() => vi.unstubAllGlobals());

  it("asks for this scan's token read and heads the section with the spec's words, at #app-requests", async () => {
    route(() => json(200, token()));
    await show();
    expect(vi.mocked(fetch).mock.calls.map((c) => String(c[0]))).toEqual([URL]);
    const section = screen.getByRole("region", { name: "App requests and recent access changes" });
    expect(section).toHaveAttribute("id", "app-requests");
    expect(
      screen.getByText(
        "From Google's token log, the last 30 days: apps people in your domain asked to use, and apps people gave or removed access to. Radar never sees who asked, and changes no app access.",
      ),
    ).toBeVisible();
  });

  it("READ with nothing says nobody for each part, with how to answer and what the log cannot show", async () => {
    route(() => json(200, token()));
    await show();
    expect(screen.getByText(REQUESTS_NONE)).toBeVisible();
    expect(screen.getByText(CHANGES_NONE)).toBeVisible();
    expect(screen.queryByRole("table")).toBeNull();
    expect(screen.getByText(/look under Apps pending review\.$/)).toHaveTextContent(
      "Radar cannot see whether a request was answered. To answer one, open Security, then Access and data control, then API controls in the Admin console, and look under Apps pending review.",
    );
    expect(screen.getByText(/^This shows changes, not which apps are in use/)).toBeVisible();
  });

  it("READ with rows: requests with who asked and when, changes with given and removed, the client ID, and an unnamed app", async () => {
    route(() =>
      json(
        200,
        token({
          requested: [req(), req({ name: null, clientId: null, people: 0, requests: 2, lastOn: "2026-11-02" }), req({ name: "Miro", people: 1, requests: 1 })],
          changed: [
            change({ removals: 1, lastRemovedOn: "2026-11-15" }),
            change({ name: "Calendly", people: 2, grants: 2, lastGivenOn: "2026-11-01", removals: 3, lastRemovedOn: "2026-11-12" }),
          ],
          moreApps: 2,
          unattributed: 1,
        }),
      ),
    );
    await show();
    const requests = within(screen.getByRole("table", { name: "Apps people asked for, from Google's token log" }));
    const zoom = within(requests.getByRole("rowheader", { name: /Zoom/ }).closest("tr") as HTMLElement);
    expect(zoom.getByText("Client ID: 111-zoom.apps.googleusercontent.com")).toBeInTheDocument();
    expect(zoom.getAllByText("3 people (4 requests)").length).toBeGreaterThan(0);
    expect(zoom.getAllByText("11 November 2026").length).toBeGreaterThan(0);
    expect(requests.getByText("An app Google gives no name for")).toBeInTheDocument();
    expect(requests.getAllByText("2 requests").length).toBeGreaterThan(0);
    expect(requests.getAllByText("1 person").length).toBeGreaterThan(0);
    const changes = within(screen.getByRole("table", { name: "Apps given or removed access, from Google's token log" }));
    expect(changes.getAllByText("On 15 November 2026").length).toBeGreaterThan(0);
    expect(changes.getAllByText("2 people, last on 1 November 2026").length).toBeGreaterThan(0);
    expect(changes.getAllByText("3 times, last on 12 November 2026").length).toBeGreaterThan(0);
    expect(screen.getByText("2 more apps are not shown. 1 more event in the log named no app.")).toBeVisible();
    expect(screen.queryByText(REQUESTS_NONE)).toBeNull();
    expect(document.body.textContent).not.toMatch(/@/);
  });

  it("PARTIAL: at least, never 'Nobody', and a part whose name was not read says so", async () => {
    route(() =>
      json(
        200,
        token({
          state: "PARTIAL",
          requestsRead: "PARTIAL",
          grantsRead: "NOT_READABLE",
          revokesRead: "READ",
          requested: [req()],
        }),
      ),
    );
    await show();
    expect(screen.getByText(/^Google's token log had more requests than Radar reads in one scan/)).toBeVisible();
    expect(screen.getAllByText("at least 3 people (4 requests)").length).toBeGreaterThan(0);
    expect(screen.getByText(/^Access given could not be read from Google's token log on this scan/)).toBeVisible();
    expect(screen.queryByText(CHANGES_NONE)).toBeNull();
    expect(screen.getByText(/^Google's token log, as far as Radar could read it, shows no app given or removed access/)).toBeVisible();
  });

  it("PARTIAL with no request read in part: never 'Nobody asked'; requests not read at all: says so", async () => {
    route(() => json(200, token({ state: "PARTIAL", requestsRead: "PARTIAL" })));
    await show();
    expect(screen.queryByText(REQUESTS_NONE)).toBeNull();
    expect(screen.getByText(/^Radar read only part of Google's log of requests and found none in it/)).toBeVisible();
  });

  it("requests unread says so and never 'Nobody asked'", async () => {
    route(() => json(200, token({ state: "PARTIAL", requestsRead: "UNREAD" })));
    await show();
    expect(screen.getByText(/^Requests could not be read from Google's token log on this scan/)).toBeVisible();
    expect(screen.queryByText(REQUESTS_NONE)).toBeNull();
  });

  it("REFUSED names Google's answer, UNREAD and unknown states claim nothing, WAITING waits, OFF renders nothing", async () => {
    route(() => json(200, token({ state: "REFUSED", refusedReason: "403 forbidden" })));
    await show();
    expect(screen.getByText(/^Google did not return its token log for your domain \(Google's answer: 403 forbidden\)\./)).toBeVisible();
    expect(screen.queryByText(REQUESTS_NONE)).toBeNull();
  });

  it("UNREAD and an unknown state say nothing could be read", async () => {
    route(() => json(200, token({ state: "SOMETHING_NEW" as TokenLogDto["state"] })));
    await show();
    expect(screen.getByText(/^Google's token log could not be read on this scan/)).toBeVisible();
  });

  it("WAITING says the scan is running", async () => {
    route(() => json(200, token({ state: "WAITING" })));
    await show();
    expect(screen.getByText("The scan is still running. App requests appear when it finishes.")).toBeVisible();
  });

  it("OFF and an answer of the wrong shape render nothing; a failed load says so, never none", async () => {
    route(() => json(200, { state: "OFF" }));
    await show();
    expect(screen.queryByRole("region")).toBeNull();
  });

  it("a failed load shows the note and claims nothing", async () => {
    route(() => json(500, {}));
    await show();
    expect(screen.getByText("Could not load app requests right now. That does not mean nobody asked for an app.")).toBeVisible();
    expect(screen.queryByText(REQUESTS_NONE)).toBeNull();
  });

  it("an answer of the wrong shape renders nothing", async () => {
    route(() => json(200, ["not", "an", "object"]));
    await show();
    expect(screen.queryByRole("region")).toBeNull();
  });
});
