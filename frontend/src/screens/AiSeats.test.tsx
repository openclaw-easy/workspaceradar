import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { AiSeatDto, AiSeatsDto } from "../api/types";
import { act, render, screen, within } from "../test/render";
import { AI_COVERAGE_NOTE } from "../lib/copy";
import AiSeats from "./AiSeats";
import { billingDto, WithBilling } from "../test/billing";

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
}

function seat(overrides: Partial<AiSeatDto>): AiSeatDto {
  return {
    seatId: "seat-1",
    primaryEmail: "ada@example.com",
    skuId: "1010470009",
    skuName: "AI Expanded Access",
    verdict: "IN_USE",
    notJudgedReason: null,
    geminiEventCount: 3,
    lastGeminiActivityAt: "2026-09-01T10:00:00Z",
    monthlyCost: null,
    provenance: "UNPRICED",
    ...overrides,
  };
}

function view(overrides: Partial<AiSeatsDto>): AiSeatsDto {
  return {
    jobId: "job-1",
    status: "COMPLETE",
    state: "READY",
    unavailableReason: null,
    activityFetched: true,
    activityUnavailableReason: null,
    windowStart: "2026-06-23T00:00:00Z",
    windowEnd: "2026-09-22T00:00:00Z",
    windowDegraded: false,
    seatCount: 3,
    inUseCount: 1,
    noActivityCount: 1,
    notJudgedCount: 1,
    noActivityMonthlyCost: { minorUnits: 2000, currency: "EUR" },
    noActivityUnpricedCount: 0,
    seats: [
      seat({}),
      seat({
        seatId: "seat-2",
        primaryEmail: "bob@example.com",
        verdict: "NO_ACTIVITY_IN_APPS",
        geminiEventCount: 0,
        lastGeminiActivityAt: null,
        monthlyCost: { minorUnits: 2000, currency: "EUR" },
        provenance: "ADMIN_DECLARED",
      }),
      seat({
        seatId: "seat-3",
        primaryEmail: "new@example.com",
        verdict: "NOT_JUDGED",
        notJudgedReason: "ACCOUNT_TOO_NEW",
        geminiEventCount: 0,
        lastGeminiActivityAt: null,
      }),
    ],
    ...overrides,
  };
}

async function renderWith(response: Response) {
  vi.mocked(fetch).mockResolvedValueOnce(response);
  await act(async () => {
    render(<AiSeats jobId="job-1" />);
  });
}

function rowFor(email: string): HTMLElement {
  return screen.getByRole("rowheader", { name: email }).closest("tr") as HTMLElement;
}

describe("AiSeats", () => {
  beforeEach(() => {
    vi.stubGlobal("fetch", vi.fn());
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("fetches this job's AI view", async () => {
    await renderWith(jsonResponse(200, view({})));
    expect(vi.mocked(fetch).mock.calls[0][0]).toBe("/api/v1/scans/job-1/ai-seats");
  });

  it("shows each seat's verdict, events and cost, and the four counts", async () => {
    await renderWith(jsonResponse(200, view({})));

    const used = within(rowFor("ada@example.com"));
    expect(used.getByText("Used Gemini")).toBeVisible();
    expect(used.getByText("3")).toBeVisible();
    expect(used.getByText("SKU 1010470009")).toBeVisible();

    const idle = within(rowFor("bob@example.com"));
    expect(idle.getByText("No Gemini activity in Workspace apps")).toBeVisible();
    expect(idle.getByText("20.00 EUR")).toBeVisible();

    const fresh = within(rowFor("new@example.com"));
    expect(fresh.getByText(/not judged: account is newer than the window/i)).toBeVisible();

    expect(screen.getByText("Hold a Gemini add-on").previousSibling).toHaveTextContent("3");
    expect(screen.getByText("Not judged").previousSibling).toHaveTextContent("1");
  });

  it.each([
    ["FIRST_OBSERVATION", /not judged: first scan, so when the add-on was assigned is unknown/i],
    ["ASSIGNED_RECENTLY", /not judged: add-on first seen inside the window/i],
  ] as const)("says why a %s seat was not judged", async (reason, copy) => {
    const seats = [seat({ verdict: "NOT_JUDGED", notJudgedReason: reason, geminiEventCount: 0, lastGeminiActivityAt: null })];
    await renderWith(jsonResponse(200, view({ seats })));
    expect(within(rowFor("ada@example.com")).getByText(copy)).toBeVisible();
  });

  it("states the cost of seats with no activity, as its own figure, next to the coverage caveat", async () => {
    await renderWith(jsonResponse(200, view({})));

    expect(screen.getByText("20.00 EUR a month")).toBeVisible();
    expect(screen.getByText(/not added to your licence savings/i)).toBeVisible();
    expect(screen.getByText(AI_COVERAGE_NOTE)).toBeVisible();
    // The window is shown with its last covered day, not the exclusive end instant.
    expect(screen.getByText(/activity checked from 23 june 2026 to 21 september 2026/i)).toBeVisible();
  });

  it("never calls a seat unused -- the log only covers Gemini inside Workspace apps", async () => {
    const { container } = await (async () => {
      vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(200, view({ windowDegraded: true })));
      let result!: ReturnType<typeof render>;
      await act(async () => {
        result = render(<AiSeats jobId="job-1" />);
      });
      return result;
    })();
    // Guard the guard: the screen really rendered the no-activity seat.
    expect(screen.getByRole("rowheader", { name: "bob@example.com" })).toBeVisible();
    expect(container.textContent?.toLowerCase()).not.toMatch(/\bunused\b/);
    expect(screen.getByText(/shorter than your scan threshold/i)).toBeVisible();
  });

  it("says when no-activity seats are unpriced, and points at Settings instead of showing zero", async () => {
    await renderWith(
      jsonResponse(200, view({ noActivityMonthlyCost: null, noActivityUnpricedCount: 1 })),
    );
    expect(screen.getByText(/google publishes no list price for gemini add-ons/i)).toBeVisible();
    expect(screen.queryByText(/a month$/)).toBeNull();
    expect(screen.queryByText(/\b0\.00\b/)).toBeNull();
  });

  it("counts unpriced seats alongside a partial total", async () => {
    await renderWith(jsonResponse(200, view({ noActivityUnpricedCount: 2 })));
    expect(screen.getByText(/2 more seats have no price yet/i)).toBeVisible();
    expect(screen.getByText(/google publishes no list price/i)).toBeVisible();
  });

  it("asks for the activity permission when the log was refused, rather than judging anyone", async () => {
    await renderWith(
      jsonResponse(
        200,
        view({
          activityFetched: false,
          activityUnavailableReason: "PERMISSION_DENIED",
          inUseCount: 0,
          noActivityCount: 0,
          notJudgedCount: 1,
          noActivityMonthlyCost: null,
          seats: [seat({ verdict: "NOT_JUDGED", notJudgedReason: "ACTIVITY_UNAVAILABLE", geminiEventCount: null, lastGeminiActivityAt: null })],
        }),
      ),
    );
    expect(screen.getByText(/gemini activity permission has not been granted/i)).toBeVisible();
    expect(screen.getByRole("link", { name: /reconnect google workspace/i })).toHaveAttribute("href", "/oauth2/authorize");
    expect(within(rowFor("ada@example.com")).getByText(/activity log could not be read/i)).toBeVisible();
    // No cost line when nothing was judged no-activity.
    expect(screen.queryByText(/not added to your licence savings/i)).toBeNull();
  });

  it("explains an unreadable log without a reconnect prompt when it was not a permission problem", async () => {
    await renderWith(
      jsonResponse(200, view({ activityFetched: false, activityUnavailableReason: "TRANSIENT_ERROR" })),
    );
    expect(screen.getByText(/could not be read on this scan/i)).toBeVisible();
    expect(screen.queryByRole("link", { name: /reconnect/i })).toBeNull();
  });

  it("states a domain with no add-ons as a fact", async () => {
    await renderWith(jsonResponse(200, view({ seatCount: 0, inUseCount: 0, noActivityCount: 0, notJudgedCount: 0, seats: [] })));
    expect(screen.getByText(/no one in your domain holds a paid gemini add-on/i)).toBeVisible();
    expect(screen.queryByRole("table")).toBeNull();
  });

  it.each([
    ["PENDING", /still running/i],
    ["NOT_RECORDED", /ran before ai seats were checked/i],
  ] as const)("%s is never shown as an empty list", async (state, copy) => {
    await renderWith(jsonResponse(200, view({ state, seatCount: 0, seats: [] })));
    expect(screen.getByText(copy)).toBeVisible();
    expect(screen.queryByText(/no one in your domain/i)).toBeNull();
  });

  it("an unreadable listing is unknown, not empty -- with a reconnect prompt when access was refused", async () => {
    await renderWith(jsonResponse(200, view({ state: "UNAVAILABLE", unavailableReason: "PERMISSION_DENIED", seatCount: 0, seats: [] })));
    expect(screen.getByText(/couldn't read which gemini add-ons your domain holds/i)).toBeVisible();
    expect(screen.getByRole("link", { name: /reconnect google workspace/i })).toBeVisible();
    expect(screen.queryByText(/no one in your domain/i)).toBeNull();
  });

  it("an AI stage error is unknown too, and says the licence figures are unaffected", async () => {
    await renderWith(jsonResponse(200, view({ state: "UNAVAILABLE", unavailableReason: "AI_STAGE_ERROR", seatCount: 0, seats: [] })));
    expect(screen.getByText(/can't say whether anyone holds a gemini add-on/i)).toBeVisible();
    expect(screen.getByText(/licence figures are not affected/i)).toBeVisible();
    expect(screen.queryByRole("link", { name: /reconnect/i })).toBeNull();
  });

  it.each([
    [401, /session expired/i],
    [409, /stopped before it finished/i],
    [500, /couldn't load the ai seat view/i],
  ])("a %s response has its own message", async (status, copy) => {
    await renderWith(jsonResponse(status, status === 409 ? { errorCode: "NO_USAGE_DATA" } : {}));
    expect(screen.getByText(copy)).toBeVisible();
  });

  it("has no control that removes anything (Rule 8)", async () => {
    await renderWith(jsonResponse(200, view({ noActivityUnpricedCount: 1 })));
    // Guard the guard: the full ready view is on screen.
    expect(screen.getByRole("table", { name: "AI seats" })).toBeVisible();
    expect(screen.queryAllByRole("button")).toHaveLength(0);
    expect(screen.queryAllByRole("checkbox")).toHaveLength(0);
    expect(document.body.textContent?.toLowerCase()).not.toMatch(/\b(remove|delete|revoke|unassign)\b/);
  });

  it("refetches when the scan status moves on, so a pending view fills in", async () => {
    vi.mocked(fetch)
      .mockResolvedValueOnce(jsonResponse(200, view({ state: "PENDING", status: "ROSTER_READY", seatCount: 0, seats: [] })))
      .mockResolvedValueOnce(jsonResponse(200, view({})));
    let rerender!: ReturnType<typeof render>["rerender"];
    await act(async () => {
      rerender = render(<AiSeats jobId="job-1" scanStatus="ROSTER_READY" />).rerender;
    });
    expect(screen.getByText(/still running/i)).toBeVisible();

    await act(async () => {
      rerender(<AiSeats jobId="job-1" scanStatus="COMPLETE" />);
    });
    expect(screen.getByRole("rowheader", { name: "bob@example.com" })).toBeVisible();
    expect(fetch).toHaveBeenCalledTimes(2);
  });

  it("shows a free domain the paid-plan card and never asks for the AI seat view", () => {
    render(
      <WithBilling billing={billingDto()}>
        <AiSeats jobId="job-1" />
      </WithBilling>,
    );
    expect(screen.getByRole("heading", { name: "AI seats view" })).toBeVisible();
    expect(screen.getByRole("button", { name: "Upgrade" })).toBeVisible();
    expect(fetch).not.toHaveBeenCalled();
  });

  it("shows the paid-plan card and refreshes billing when the server says 402 to a domain billed as paid", async () => {
    const refresh = vi.fn(async () => billingDto());
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(402, { reason: "PAID_FEATURE" }));
    await act(async () => {
      render(
        <WithBilling billing={billingDto({ paid: true })} refresh={refresh}>
          <AiSeats jobId="job-1" />
        </WithBilling>,
      );
    });
    expect(screen.getByRole("heading", { name: "AI seats view" })).toBeVisible();
    expect(refresh).toHaveBeenCalledOnce();
  });

  it.each([
    ["no billing state", null],
    ["billing switched off", billingDto({ enabled: false })],
  ])("never locks with %s", async (_name, billing) => {
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(200, view({})));
    await act(async () => {
      render(
        <WithBilling billing={billing}>
          <AiSeats jobId="job-1" />
        </WithBilling>,
      );
    });
    expect(screen.queryByRole("button", { name: "Upgrade" })).toBeNull();
    expect(fetch).toHaveBeenCalled();
  });
});
