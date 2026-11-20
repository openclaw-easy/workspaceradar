/**
 * Seats -- the container that fetches one page of `GET /api/v1/scans/{id}/seats` at a time and
 * hands it to `SeatTable` (Task 23 brief). Covers the edge cases the brief calls out beyond
 * `SeatTable`'s own rendering tests: the `state` filter changing the request, and pagination
 * boundaries (first page, last page, a single page where paging controls would mislead).
 *
 * The last test is Task 24's wiring proof: activating a row opens `EvidenceDrawer` for that
 * seat, and closing it (Escape) hands focus back to the row -- `EvidenceDrawer`'s own test file
 * covers the drawer's content and focus-trap behaviour in isolation; this only proves the two
 * are actually connected end to end.
 */
import { act, screen, within } from "../test/render";
import { MemoryRouter } from "react-router";
import { renderAt } from "../test/router";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import Seats from "./Seats";
import type { SeatPageDto } from "../api/types";

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

function emptyResponse(status: number): Response {
  return new Response(null, { status });
}

function seatPage(overrides: Partial<SeatPageDto>): SeatPageDto {
  return {
    jobId: "job-1",
    status: "COMPLETE",
    snapshotDate: "2026-09-16",
    degradedVerdictCount: 0,
    planType: "FLEXIBLE",
    renewalDate: null,
    page: 0,
    size: 50,
    totalCount: 1,
    archivedSkippedCount: 0,
    skuNames: {},
    seats: [
      {
        seatId: "seat-1",
        primaryEmail: "a.person@example.com",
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
        lastLoginMisleading: false,
        why: "Dormant: no activity signal in the last 120 days.",
        atRisk: null,
        neverUsed: false,
        neverSignedIn: false,
      },
    ],
    ...overrides,
  };
}

describe("Seats", () => {
  beforeEach(() => {
    vi.stubGlobal("fetch", vi.fn());
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("fetches the first page for the given job on mount", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(200, seatPage({})));

    await act(async () => {
      renderAt("/people", <Seats jobId="job-1" sessionCurrency="EUR" />);
    });

    expect(await screen.findByRole("rowheader", { name: "a.person@example.com" })).toBeVisible();
    const calledUrl = vi.mocked(fetch).mock.calls[0][0] as string;
    expect(calledUrl).toContain("/api/v1/scans/job-1/seats");
    expect(calledUrl).toContain("page=0");
    expect(calledUrl).toContain("size=50");
  });

  it("says the leaver checklist could not be built, and never that there are no leavers", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(200, seatPage({ leavers: [], leaversUnavailable: true })));

    await act(async () => {
      renderAt("/people", <Seats jobId="job-1" sessionCurrency="EUR" />);
    });

    expect(await screen.findByRole("rowheader", { name: "a.person@example.com" })).toBeVisible();
    expect(screen.getByText("The leaver checklist could not be built right now. Reload to try again.")).toBeVisible();
    expect(screen.queryByRole("heading", { name: "Leavers" })).toBeNull();
  });

  it("shows nothing about leavers when the list is empty, since an older scan lists none", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(200, seatPage({ leavers: [] })));

    await act(async () => {
      renderAt("/people", <Seats jobId="job-1" sessionCurrency="EUR" />);
    });

    expect(await screen.findByRole("rowheader", { name: "a.person@example.com" })).toBeVisible();
    expect(screen.queryByText(/leaver/i)).toBeNull();
  });

  it("offers one filter control: the common views as chips, only the narrower ones in the menu", async () => {
    vi.mocked(fetch).mockResolvedValue(jsonResponse(200, seatPage({})));
    await act(async () => {
      renderAt("/people", <Seats jobId="job-1" sessionCurrency="EUR" />);
    });
    const group = screen.getByRole("group", { name: "Quick filters" });
    for (const name of ["All", "Dormant", "Active", "Unknown", "Never used"]) {
      expect(within(group).getByRole("button", { name })).toBeVisible();
    }
    const menu = screen.getByLabelText("More views");
    const options = [...menu.querySelectorAll("option")].map((o) => o.textContent);
    expect(options).toEqual([
      "More views",
      "Dormant, suspended",
      "Dormant, not suspended",
      "Idle (dormant, holds a licence)",
      "Suspended, still licensed",
      "In use, but not signed in recently",
      "At risk",
      "Likely unused by renewal",
      "Never signed in",
    ]);
    expect(screen.queryByLabelText("Show")).toBeNull();
  });

  it("never shows the old filter's rows under the new filter while the new page loads (B25)", async () => {
    vi.mocked(fetch)
      .mockResolvedValueOnce(jsonResponse(200, seatPage({})))
      .mockImplementationOnce(() => new Promise<Response>(() => {})); // the new filter's page never lands

    await act(async () => {
      renderAt("/people", <Seats jobId="job-1" sessionCurrency="EUR" />);
    });
    await screen.findByRole("rowheader", { name: "a.person@example.com" });

    const user = userEvent.setup();
    await user.click(screen.getByRole("button", { name: "Active" }));

    expect(screen.queryByRole("rowheader", { name: "a.person@example.com" })).toBeNull();
    expect(screen.getByText("Loading seats…")).toBeVisible();
  });

  it("changes the request when the state filter changes, resetting an already-advanced page back to 0", async () => {
    // Task 23 fix round, Important 2: the first version of this test started at page 0 and
    // never advanced, so it passed identically whether or not `handleStateFilterChange` actually
    // reset the page -- the assertion could not distinguish "reset happened" from "was already
    // 0". This version moves to page 1 first (via a real Next click, echoed back by the mock the
    // same way the real server echoes `page` post-clamping), confirms that request really did
    // carry `page=1`, and only then changes the filter and asserts the reset back to `page=0`.
    vi.mocked(fetch).mockImplementation(async (input) => {
      const url = typeof input === "string" ? input : input.toString();
      const requestedPage = Number(new URL(url, "http://localhost").searchParams.get("page") ?? "0");
      return jsonResponse(200, seatPage({ page: requestedPage, size: 1, totalCount: 3 }));
    });

    await act(async () => {
      renderAt("/people", <Seats jobId="job-1" sessionCurrency="EUR" />);
    });
    await screen.findByRole("rowheader", { name: "a.person@example.com" });

    const user = userEvent.setup();
    await user.click(screen.getByRole("button", { name: /next/i }));
    await screen.findByText(/page 2 of 3/i);

    const midUrl = vi.mocked(fetch).mock.calls.at(-1)?.[0] as string;
    expect(midUrl).toContain("page=1");

    await user.click(screen.getByRole("button", { name: "Dormant" }));

    await act(async () => {
      await Promise.resolve();
    });

    const lastUrl = vi.mocked(fetch).mock.calls.at(-1)?.[0] as string;
    expect(lastUrl).toContain("state=DORMANT");
    expect(lastUrl).toContain("page=0");
  });

  it("asks the server for the seats nobody ever signed in to", async () => {
    vi.mocked(fetch).mockResolvedValue(jsonResponse(200, seatPage({})));
    await act(async () => {
      renderAt("/people?filter=NEVER_SIGNED_IN", <Seats jobId="job-1" sessionCurrency="EUR" />);
    });
    expect(vi.mocked(fetch).mock.calls.map((c) => String(c[0]))).toContainEqual(expect.stringContaining("neverSignedIn=true"));
  });

  // Routed by URL (Global Constraints): only the seat list answers, so a request for anything else cannot pass as it.
  const serveSeats = () =>
    vi.mocked(fetch).mockImplementation(async (input) =>
      String(input).startsWith("/api/v1/scans/job-1/seats?") ? jsonResponse(200, seatPage({})) : new Response(null, { status: 404 }),
    );

  it("asks the server for exactly the seats Ask Radar's two answers counted", async () => {
    serveSeats();
    await act(async () => {
      renderAt("/people?filter=IDLE", <Seats jobId="job-1" sessionCurrency="EUR" />);
    });
    expect(vi.mocked(fetch).mock.calls.map((c) => String(c[0]))).toContainEqual("/api/v1/scans/job-1/seats?page=0&size=50&state=DORMANT&licensed=true");
  });

  it("lists suspended accounts that still hold a licence, whatever their dormancy", async () => {
    serveSeats();
    await act(async () => {
      renderAt("/people?filter=SUSPENDED_LICENSED", <Seats jobId="job-1" sessionCurrency="EUR" />);
    });
    expect(vi.mocked(fetch).mock.calls.map((c) => String(c[0]))).toContainEqual("/api/v1/scans/job-1/seats?page=0&size=50&suspended=true&licensed=true");
  });

  it("a quick-filter chip filters like the menu, marks itself pressed and keeps the menu in step", async () => {
    vi.mocked(fetch).mockImplementation(async () => jsonResponse(200, seatPage({ totalCount: 7 })));

    await act(async () => {
      renderAt("/people", <Seats jobId="job-1" sessionCurrency="EUR" />);
    });
    expect(await screen.findByText("7 seats")).toBeVisible();

    const user = userEvent.setup();
    await user.click(screen.getByRole("button", { name: "Never used" }));
    await act(async () => {
      await Promise.resolve();
    });

    const lastUrl = vi.mocked(fetch).mock.calls.at(-1)?.[0] as string;
    expect(lastUrl).toContain("neverUsed=true");
    expect(screen.getByRole("button", { name: "Never used" })).toHaveAttribute("aria-pressed", "true");
    expect(screen.getByRole("button", { name: "All" })).toHaveAttribute("aria-pressed", "false");
    expect(screen.getByRole("button", { name: "Never used" })).toHaveAttribute("aria-pressed", "true");
    expect(screen.getByLabelText("More views")).toHaveValue("");
  });

  it("hides pagination controls entirely when everything fits on one page", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(200, seatPage({ page: 0, size: 50, totalCount: 1 })));

    await act(async () => {
      renderAt("/people", <Seats jobId="job-1" sessionCurrency="EUR" />);
    });
    await screen.findByRole("rowheader", { name: "a.person@example.com" });

    expect(screen.queryByRole("navigation", { name: /seats pages/i })).toBeNull();
    expect(screen.queryByRole("button", { name: /previous/i })).toBeNull();
    expect(screen.queryByRole("button", { name: /next/i })).toBeNull();
  });

  it("disables Previous on the first page of a multi-page result, without hiding Next", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(200, seatPage({ page: 0, size: 1, totalCount: 3 })));

    await act(async () => {
      renderAt("/people", <Seats jobId="job-1" sessionCurrency="EUR" />);
    });
    await screen.findByRole("rowheader", { name: "a.person@example.com" });

    expect(screen.getByRole("button", { name: /previous/i })).toBeDisabled();
    expect(screen.getByRole("button", { name: /next/i })).toBeEnabled();
    expect(screen.getByText(/page 1 of 3/i)).toBeVisible();
  });

  it("disables Next on the last page of a multi-page result, without hiding Previous", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(200, seatPage({ page: 2, size: 1, totalCount: 3 })));

    await act(async () => {
      renderAt("/people", <Seats jobId="job-1" sessionCurrency="EUR" />);
    });
    await screen.findByRole("rowheader", { name: "a.person@example.com" });

    expect(screen.getByRole("button", { name: /next/i })).toBeDisabled();
    expect(screen.getByRole("button", { name: /previous/i })).toBeEnabled();
    expect(screen.getByText(/page 3 of 3/i)).toBeVisible();
  });

  it("requests the previous page when Previous is clicked", async () => {
    vi.mocked(fetch).mockImplementation(async () => jsonResponse(200, seatPage({ page: 1, size: 1, totalCount: 3 })));

    await act(async () => {
      renderAt("/people", <Seats jobId="job-1" sessionCurrency="EUR" />);
    });
    await screen.findByRole("rowheader", { name: "a.person@example.com" });

    const user = userEvent.setup();
    await user.click(screen.getByRole("button", { name: /previous/i }));

    await act(async () => {
      await Promise.resolve();
    });

    const lastUrl = vi.mocked(fetch).mock.calls.at(-1)?.[0] as string;
    expect(lastUrl).toContain("page=0");
  });

  it("requests the next page when Next is clicked", async () => {
    vi.mocked(fetch).mockImplementation(async () => jsonResponse(200, seatPage({ page: 0, size: 1, totalCount: 3 })));

    await act(async () => {
      renderAt("/people", <Seats jobId="job-1" sessionCurrency="EUR" />);
    });
    await screen.findByRole("rowheader", { name: "a.person@example.com" });

    const user = userEvent.setup();
    await user.click(screen.getByRole("button", { name: /next/i }));

    await act(async () => {
      await Promise.resolve();
    });

    const lastUrl = vi.mocked(fetch).mock.calls.at(-1)?.[0] as string;
    expect(lastUrl).toContain("page=1");
  });

  it("shows a notice rather than a blank screen when the seats request fails", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(emptyResponse(500));

    await act(async () => {
      renderAt("/people", <Seats jobId="job-1" sessionCurrency="EUR" />);
    });

    expect(await screen.findByRole("alert")).toHaveTextContent(/couldn't load/i);
  });

  /**
   * `noticeFor` carries four distinct messages, but only the generic `error` default case
   * (the test above) was ever exercised -- the other three are real, differently-worded copy
   * (the same discipline `Dashboard`'s own state handling gets) that no test verified actually
   * renders for the status code it names.
   */
  it("shows the session-expired notice, not the generic one, on a 401", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(emptyResponse(401));

    await act(async () => {
      renderAt("/people", <Seats jobId="job-1" sessionCurrency="EUR" />);
    });

    expect(await screen.findByRole("alert")).toHaveTextContent(/session expired/i);
  });

  it("shows the scan-vanished notice, not the generic one, on a 404", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(emptyResponse(404));

    await act(async () => {
      renderAt("/people", <Seats jobId="job-1" sessionCurrency="EUR" />);
    });

    expect(await screen.findByRole("alert")).toHaveTextContent(/can't find that scan/i);
  });

  it("shows the scan-failed notice, not the generic one, on a 409", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(409, { errorCode: "NO_USAGE_DATA" }));

    await act(async () => {
      renderAt("/people", <Seats jobId="job-1" sessionCurrency="EUR" />);
    });

    expect(await screen.findByRole("alert")).toHaveTextContent(/didn't finish/i);
  });

  it("opens the evidence drawer for a row and returns focus to it on close", async () => {
    vi.mocked(fetch).mockImplementation(async (input) => {
      const url = typeof input === "string" ? input : input.toString();
      if (url.includes("/seats?")) return jsonResponse(200, seatPage({}));
      if (url.includes("/signals")) {
        return jsonResponse(200, {
          seatId: "seat-1",
          jobId: "job-1",
          primaryEmail: "a.person@example.com",
          state: "DORMANT",
          confidence: "HIGH",
          daysInactive: 120,
          lastActivityAt: "2026-05-20T09:00:00Z",
          determiningSignal: "gmail:timestamp_last_interaction",
          sampledDates: [],
        });
      }
      if (url.includes("/evidence")) {
        return jsonResponse(200, { seatId: "seat-1", jobId: null, page: 0, size: 20, totalCount: 0, rows: [] });
      }
      throw new Error(`unexpected fetch: ${url}`);
    });

    const user = userEvent.setup();
    await act(async () => {
      renderAt("/people", <Seats jobId="job-1" sessionCurrency="EUR" />);
    });

    const row = await screen.findByRole("rowheader", { name: "a.person@example.com" });
    const rowElement = row.closest("tr") as HTMLElement;
    await user.click(rowElement);

    const dialog = await screen.findByRole("dialog");
    expect(dialog).toBeVisible();

    // B4: the drawer asks for this table's scan, not whichever finished last.
    const drawerUrls = vi.mocked(fetch).mock.calls.map((c) => String(c[0])).filter((u) => /\/(signals|evidence)/.test(u));
    expect(drawerUrls).toHaveLength(2);
    drawerUrls.forEach((u) => expect(new URL(u, "http://localhost").searchParams.get("jobId")).toBe("job-1"));

    await user.keyboard("{Escape}");

    expect(screen.queryByRole("dialog")).toBeNull();
    expect(rowElement).toHaveFocus();
  });
});

describe("Seats -- the last-login drill-down", () => {
  beforeEach(() => {
    vi.stubGlobal("fetch", vi.fn());
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  function urlOf(call: number): URL {
    return new URL(vi.mocked(fetch).mock.calls[call][0] as string, "http://localhost");
  }

  it("opening on the drill-down filter asks for exactly those seats, not a dormancy state", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(200, seatPage({})));

    await act(async () => {
      renderAt("/people?filter=MISSED_BY_LAST_LOGIN", <Seats jobId="job-1" sessionCurrency="EUR" />);
    });

    const url = urlOf(0);
    expect(url.searchParams.get("lastLoginMisleading")).toBe("true");
    // It is a subset of ACTIVE, not a state. Sending it as `state=` would be a 400 from the
    // backend's enum binding -- and sending nothing would silently show every seat.
    expect(url.searchParams.has("state")).toBe(false);
    expect(screen.getByLabelText("More views")).toHaveValue("MISSED_BY_LAST_LOGIN");
  });

  it("choosing it from the menu sends the same request", async () => {
    // A fresh Response per call: a body can only be read once, and this test fetches twice.
    vi.mocked(fetch).mockImplementation(async () => jsonResponse(200, seatPage({})));
    const user = userEvent.setup();

    await act(async () => {
      renderAt("/people", <Seats jobId="job-1" sessionCurrency="EUR" />);
    });
    expect(urlOf(0).searchParams.has("lastLoginMisleading")).toBe(false);

    await user.selectOptions(screen.getByLabelText("More views"), "MISSED_BY_LAST_LOGIN");

    const last = urlOf(vi.mocked(fetch).mock.calls.length - 1);
    expect(last.searchParams.get("lastLoginMisleading")).toBe("true");
    expect(last.searchParams.has("state")).toBe(false);
  });

  it("switching back to a real state drops the drill-down parameter", async () => {
    // A fresh Response per call: a body can only be read once, and this test fetches twice.
    vi.mocked(fetch).mockImplementation(async () => jsonResponse(200, seatPage({})));
    const user = userEvent.setup();

    await act(async () => {
      renderAt("/people?filter=MISSED_BY_LAST_LOGIN", <Seats jobId="job-1" sessionCurrency="EUR" />);
    });
    await user.click(screen.getByRole("button", { name: "Dormant" }));

    const last = urlOf(vi.mocked(fetch).mock.calls.length - 1);
    expect(last.searchParams.get("state")).toBe("DORMANT");
    // A leftover lastLoginMisleading=true would intersect to zero rows (a divergent seat is
    // ACTIVE by definition) and the admin would see an empty "Dormant" list.
    expect(last.searchParams.has("lastLoginMisleading")).toBe(false);
  });
});

describe("Seats -- at-risk and never-used filters (Task 11)", () => {
  beforeEach(() => {
    vi.stubGlobal("fetch", vi.fn());
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  function urlOf(call: number): URL {
    return new URL(vi.mocked(fetch).mock.calls[call][0] as string, "http://localhost");
  }

  it("choosing the 'At risk' filter fetches atRisk=true, not a state", async () => {
    vi.mocked(fetch).mockImplementation(async () => jsonResponse(200, seatPage({})));
    const user = userEvent.setup();

    await act(async () => {
      renderAt("/people", <Seats jobId="job-1" sessionCurrency="EUR" />);
    });
    await screen.findByRole("rowheader", { name: "a.person@example.com" });

    await user.selectOptions(screen.getByLabelText("More views"), "AT_RISK");

    const last = urlOf(vi.mocked(fetch).mock.calls.length - 1);
    expect(last.searchParams.get("atRisk")).toBe("true");
    expect(last.searchParams.has("state")).toBe(false);
  });

  it.each([
    ["DORMANT_SUSPENDED", "Dormant, suspended", { state: "DORMANT", suspended: "true", licensed: "true" }],
    ["DORMANT_ENABLED", "Dormant, not suspended", { state: "DORMANT", suspended: "false" }],
    ["AT_RISK_BEFORE_RENEWAL", "Likely unused by renewal", { beforeRenewal: "true" }],
  ] as const)("the brief's %s filter (%s) fetches exactly its own seats", async (filter, label, expected) => {
    vi.mocked(fetch).mockImplementation(async () => jsonResponse(200, seatPage({})));

    await act(async () => {
      renderAt(`/people?filter=${filter}`, <Seats jobId="job-1" sessionCurrency="EUR" />);
    });
    await screen.findByRole("rowheader", { name: "a.person@example.com" });

    const url = urlOf(0);
    const params = Object.fromEntries([...url.searchParams.entries()].filter(([k]) => k !== "page" && k !== "size"));
    expect(params).toEqual(expected);
    expect(screen.getByRole("option", { name: label })).toHaveValue(filter);
  });

  it("choosing the 'Never used' filter fetches neverUsed=true, not a state", async () => {
    vi.mocked(fetch).mockImplementation(async () => jsonResponse(200, seatPage({})));
    const user = userEvent.setup();

    await act(async () => {
      renderAt("/people", <Seats jobId="job-1" sessionCurrency="EUR" />);
    });
    await screen.findByRole("rowheader", { name: "a.person@example.com" });

    await user.click(screen.getByRole("button", { name: "Never used" }));

    const last = urlOf(vi.mocked(fetch).mock.calls.length - 1);
    expect(last.searchParams.get("neverUsed")).toBe("true");
    expect(last.searchParams.has("state")).toBe(false);
  });

  /** Pre-launch audit: opened mid-scan, the list said "No seats on this page." and never updated. */
  it("says the scan is still running while nothing is judged, then shows the seats once it finishes", async () => {
    vi.mocked(fetch)
      .mockResolvedValueOnce(jsonResponse(200, seatPage({ status: "ROSTER_READY", seats: [], totalCount: 0 })))
      .mockResolvedValueOnce(jsonResponse(200, seatPage({})));

    const { rerender } = renderAt("/people", <Seats jobId="job-1" sessionCurrency="EUR" scanStatus="ROSTER_READY" />);
    expect(await screen.findByText(/still checking which seats have been used/i)).toBeVisible();
    expect(screen.queryByText(/no seats on this page/i)).toBeNull();

    rerender(
      <MemoryRouter initialEntries={["/people"]}>
        <Seats jobId="job-1" sessionCurrency="EUR" scanStatus="COMPLETE" />
      </MemoryRouter>,
    );

    expect(await screen.findByText("a.person@example.com")).toBeVisible();
    expect(fetch).toHaveBeenCalledTimes(2);
  });

  it("offers to reconnect when the session has expired", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(emptyResponse(401));
    renderAt("/people", <Seats jobId="job-1" sessionCurrency="EUR" />);
    expect(await screen.findByRole("link", { name: /reconnect google workspace/i })).toHaveAttribute(
      "href",
      "/oauth2/authorize",
    );
  });
});
