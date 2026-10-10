import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { HistoryDto, ReleasedLicenceDto, ReleasedSummaryDto } from "../api/types";
import { act, render, screen, within } from "../test/render";
import History from "./History";
import { billingDto, WithBilling } from "../test/billing";

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
}

/** History fixtures that aren't about savings banked: no figure, nothing counting. */
const NO_BANK: ReleasedSummaryDto["banked"] = {
  realisation: "DEPENDS_ON_PLAN", monthlyValue: null, accruedToDate: null, countingFrom: null, nextEffectiveOn: null,
};

function released(overrides: Partial<ReleasedLicenceDto>): ReleasedLicenceDto {
  return {
    seatId: "s1",
    primaryEmail: "gone@example.com",
    skuId: "1010020027",
    skuName: null,
    monthlyCost: { minorUnits: 1380, currency: "EUR" },
    provenance: "LIST_PRICE_ESTIMATE",
    releasedBy: "2026-09-21T08:00:00Z",
    ...overrides,
  };
}

function history(overrides: Partial<HistoryDto>): HistoryDto {
  return {
    monitoringEnabled: true,
    intervalDays: 7,
    nextScanDueAfter: "2026-09-28T08:00:00Z",
    scans: [
      { jobId: "j2", startedAt: "2026-09-21T08:00:00Z", status: "COMPLETE", trigger: "SCHEDULED", thresholdDays: 90 },
      { jobId: "j1", startedAt: "2026-09-14T08:00:00Z", status: "COMPLETE", trigger: "MANUAL", thresholdDays: 90 },
    ],
    completedScanCount: 2,
    latestChange: {
      fromJobId: "j1",
      toJobId: "j2",
      fromStartedAt: "2026-09-14T08:00:00Z",
      toStartedAt: "2026-09-21T08:00:00Z",
      thresholdChanged: false,
      becameDormant: [{ seatId: "s2", primaryEmail: "quiet@example.com" }],
      returnedToActivity: [],
      released: [released({}), released({ seatId: "s3", primaryEmail: "unpriced@example.com", monthlyCost: null, provenance: "UNPRICED" })],
    },
    released: {
      since: "2026-09-14T08:00:00Z",
      count: 2,
      monthlyValue: { minorUnits: 1380, currency: "EUR" },
      unpricedCount: 1,
      byProvenance: {},
      items: [],
      banked: {
        realisation: "NOW",
        monthlyValue: { minorUnits: 1380, currency: "EUR" },
        accruedToDate: { minorUnits: 0, currency: "EUR" },
        countingFrom: "2026-09-21",
        nextEffectiveOn: null,
      },
    },
    neverUsedLicenceCount: 0,
    digestAvailable: false,
    digestRecipient: null,
    ...overrides,
  };
}

async function renderWith(response: Response) {
  vi.mocked(fetch).mockResolvedValueOnce(response);
  await act(async () => {
    render(<History />);
  });
}

describe("History", () => {
  beforeEach(() => {
    vi.stubGlobal("fetch", vi.fn());
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("shows licences released since the first scan, with their value and the unpriced count", async () => {
    await renderWith(jsonResponse(200, history({})));
    expect(vi.mocked(fetch).mock.calls[0][0]).toBe("/api/v1/history");
    expect(screen.getByText("2 licences")).toBeVisible();
    expect(screen.getByText(/released since 14 september 2026/i)).toBeVisible();
    // Scoped to the summary sentence: the latest-change list below shows the same figure.
    const summary = screen.getByText(/that those licences cost while/i);
    expect(summary).toBeVisible();
    expect(summary).toHaveTextContent("13.80 EUR a month");
    expect(screen.getByText(/1 more had no price/i)).toBeVisible();
    // Rule 9: we say what we saw, and that we don't know who did it.
    expect(screen.getByText(/we don't know who removed it or why/i)).toBeVisible();
  });

  it("lists the latest change in three columns, with each release's cost or its absence", async () => {
    await renderWith(jsonResponse(200, history({})));
    const releasedList = within(screen.getByRole("list", { name: "Released" }));
    expect(releasedList.getByText("gone@example.com")).toBeVisible();
    expect(releasedList.getByText(/13\.80 EUR a month/)).toBeVisible();
    expect(releasedList.getByText(/no price/)).toBeVisible();
    expect(within(screen.getByRole("list", { name: "Became dormant" })).getByText("quiet@example.com")).toBeVisible();
    expect(screen.queryByRole("list", { name: "In use again" })).toBeNull();
    expect(screen.getByText(/comparing 14 sept with 21 sept/i)).toBeVisible();
  });

  it("names a released licence by Google's product name, falling back to its SKU id", async () => {
    await renderWith(
      jsonResponse(
        200,
        history({
          latestChange: {
            ...history({}).latestChange!,
            released: [
              released({ skuName: "Google Workspace Business Starter" }),
              released({ seatId: "s9", primaryEmail: "other@example.com", skuId: "1010020028", skuName: null }),
            ],
          },
        }),
      ),
    );
    const releasedList = within(screen.getByRole("list", { name: "Released" }));
    expect(releasedList.getByText(/Business Starter ·/)).toBeVisible();
    expect(releasedList.queryByText(/Google Workspace/)).toBeNull();
    expect(releasedList.getByText(/SKU 1010020028 ·/)).toBeVisible();
  });

  it("puts the monitoring switches after the story, under their own heading", async () => {
    await renderWith(jsonResponse(200, history({})));
    const heading = screen.getByRole("heading", { name: "Monitoring" });
    const recent = screen.getByRole("heading", { name: "Recent scans" });
    // DOCUMENT_POSITION_FOLLOWING: the Monitoring heading comes after Recent scans.
    expect(recent.compareDocumentPosition(heading) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  });

  it("says how many seats have a licence bought at least 30 days ago and never used (Task 11)", async () => {
    await renderWith(jsonResponse(200, history({ neverUsedLicenceCount: 3 })));
    expect(screen.getByText("3 seats have a licence bought at least 30 days ago and never used.")).toBeVisible();
  });

  it("says nothing about never-used licences when there are none", async () => {
    await renderWith(jsonResponse(200, history({ neverUsedLicenceCount: 0 })));
    expect(screen.queryByText(/never used/i)).toBeNull();
  });

  it("says 1 seat in the singular", async () => {
    await renderWith(jsonResponse(200, history({ neverUsedLicenceCount: 1 })));
    expect(screen.getByText("1 seat has a licence bought at least 30 days ago and never used.")).toBeVisible();
  });

  it("marks list-price release values as estimated, per line and in the running total (Rule 3)", async () => {
    await renderWith(
      jsonResponse(
        200,
        history({
          released: {
            since: "2026-09-14T08:00:00Z",
            count: 2,
            monthlyValue: { minorUnits: 3580, currency: "EUR" },
            unpricedCount: 0,
            byProvenance: {},
            items: [
              released({}),
              released({ seatId: "s4", monthlyCost: { minorUnits: 2200, currency: "EUR" }, provenance: "ADMIN_DECLARED" }),
            ],
            banked: NO_BANK,
          },
        }),
      ),
    );

    const line = within(screen.getByRole("list", { name: "Released" })).getByText("13.80 EUR a month");
    expect(line).toHaveAttribute("data-provenance", "estimated");
    expect(line.getAttribute("title")).toMatch(/list price/i);
    expect(line.getAttribute("aria-description")).toMatch(/list price/i);

    const total = screen.getByText("35.80 EUR a month");
    expect(total).toHaveAttribute("data-provenance", "estimated");
  });

  it("leaves release values unmarked when they came from rates the admin declared", async () => {
    const declared = released({ provenance: "ADMIN_DECLARED" });
    await renderWith(
      jsonResponse(
        200,
        history({
          latestChange: { ...history({}).latestChange!, released: [declared] },
          released: {
            since: "2026-09-14T08:00:00Z",
            count: 1,
            monthlyValue: { minorUnits: 1380, currency: "EUR" },
            unpricedCount: 0,
            byProvenance: {},
            items: [declared],
            banked: NO_BANK,
          },
        }),
      ),
    );

    for (const figure of screen.getAllByText(/13\.80 EUR a month/)) {
      expect(figure).not.toHaveAttribute("data-provenance");
    }
  });

  it("says when two scans used different thresholds", async () => {
    const base = history({});
    await renderWith(jsonResponse(200, history({ latestChange: { ...base.latestChange!, thresholdChanged: true } })));
    expect(screen.getByText(/different inactivity thresholds/i)).toBeVisible();
  });

  it("says nothing changed rather than showing three empty lists", async () => {
    const base = history({});
    await renderWith(
      jsonResponse(
        200,
        history({ latestChange: { ...base.latestChange!, released: [], becameDormant: [], returnedToActivity: [] } }),
      ),
    );
    expect(screen.getByText("Nothing changed.")).toBeVisible();
    expect(screen.queryByRole("list", { name: "Released" })).toBeNull();
  });

  it("with fewer than two complete scans, explains there is nothing to compare -- never a zero", async () => {
    await renderWith(
      jsonResponse(
        200,
        history({
          completedScanCount: 1,
          latestChange: null,
          released: { since: "2026-09-14T08:00:00Z", count: 0, monthlyValue: null, unpricedCount: 0, byProvenance: {}, items: [], banked: NO_BANK },
        }),
      ),
    );
    expect(screen.getByText(/history starts with your second complete scan/i)).toBeVisible();
    expect(screen.queryByText(/0 licences/)).toBeNull();
    expect(screen.queryByText(/0\.00/)).toBeNull();
  });

  it("says when released licences had no price at all", async () => {
    await renderWith(
      jsonResponse(200, history({ released: { since: "2026-09-14T08:00:00Z", count: 1, monthlyValue: null, unpricedCount: 1, byProvenance: {}, items: [], banked: NO_BANK } })),
    );
    expect(screen.getByText(/none of them had a price/i)).toBeVisible();
  });

  it("lists recent scans with who started them", async () => {
    await renderWith(jsonResponse(200, history({})));
    const table = within(screen.getByRole("table", { name: "Recent scans" }));
    expect(table.getByText("Weekly rescan")).toBeVisible();
    expect(table.getByText("You")).toBeVisible();
    expect(table.getAllByText("Complete scan")).toHaveLength(2);
  });

  it("names the next weekly rescan, and turning it off saves and says nothing will be scanned", async () => {
    await renderWith(jsonResponse(200, history({})));
    expect(screen.getByText(/next rescan after 28 september 2026/i)).toBeVisible();

    vi.mocked(fetch).mockResolvedValueOnce(new Response(null, { status: 204 }));
    const toggle = screen.getByRole("switch", { name: /rescan every 7 days/i });
    expect(toggle).toBeChecked();
    await userEvent.setup().click(toggle);

    const [url, init] = vi.mocked(fetch).mock.calls[1];
    expect(url).toBe("/api/v1/tenant/monitoring");
    expect(init?.method).toBe("PUT");
    expect(JSON.parse(String(init?.body))).toEqual({ enabled: false });
    expect(toggle).not.toBeChecked();
    expect(screen.getByText(/nothing is scanned unless you start it/i)).toBeVisible();
  });

  it("puts the switch back when the save fails", async () => {
    await renderWith(jsonResponse(200, history({})));
    vi.mocked(fetch).mockResolvedValueOnce(new Response(null, { status: 500 }));
    const toggle = screen.getByRole("switch", { name: /rescan every 7 days/i });
    await userEvent.setup().click(toggle);

    expect(toggle).toBeChecked();
    expect(screen.getByText(/we couldn't save that/i)).toBeVisible();
  });

  it.each([
    [401, /session expired/i],
    [500, /couldn't load your scan history/i],
  ])("a %s response has its own message", async (status, copy) => {
    await renderWith(jsonResponse(status, {}));
    expect(screen.getByText(copy)).toBeVisible();
  });

  it("has no control that touches the Workspace (Rule 8): the one switch is our own rescan", async () => {
    await renderWith(jsonResponse(200, history({})));
    // Guard the guard: the full view rendered.
    expect(screen.getByRole("table", { name: "Recent scans" })).toBeVisible();
    expect(screen.queryAllByRole("button")).toHaveLength(0);
    expect(screen.getAllByRole("switch")).toHaveLength(1);
    expect(document.body.textContent?.toLowerCase()).not.toMatch(/\b(delete|revoke|unassign|remove (it|them|licen))/);
  });

  describe("change emails", () => {
    it("are not offered when the server cannot send them", async () => {
      await renderWith(jsonResponse(200, history({})));
      expect(screen.queryByRole("switch", { name: /email me when something changes/i })).toBeNull();
    });

    it("say what arrives before they are on, then switch on for the signed-in admin", async () => {
      await renderWith(jsonResponse(200, history({ digestAvailable: true })));
      const toggle = screen.getByRole("switch", { name: /email me when something changes/i });
      expect(toggle).not.toBeChecked();
      expect(screen.getByText(/counts and amounts only — no names/i)).toBeVisible();

      vi.mocked(fetch)
        .mockResolvedValueOnce(new Response(null, { status: 204 }))
        .mockResolvedValueOnce(jsonResponse(200, history({ digestAvailable: true, digestRecipient: "admin@example.com" })));
      await userEvent.setup().click(toggle);

      const [url, init] = vi.mocked(fetch).mock.calls[1];
      expect(url).toBe("/api/v1/tenant/digest");
      expect(init?.method).toBe("PUT");
      expect(JSON.parse(String(init?.body))).toEqual({ enabled: true });
      expect(toggle).toBeChecked();
      expect(screen.getByText(/sent to admin@example.com/i)).toBeVisible();
    });

    it("switch off", async () => {
      await renderWith(jsonResponse(200, history({ digestAvailable: true, digestRecipient: "admin@example.com" })));
      const toggle = screen.getByRole("switch", { name: /email me when something changes/i });
      expect(toggle).toBeChecked();

      vi.mocked(fetch)
        .mockResolvedValueOnce(new Response(null, { status: 204 }))
        .mockResolvedValueOnce(jsonResponse(200, history({ digestAvailable: true, digestRecipient: null })));
      await userEvent.setup().click(toggle);

      expect(JSON.parse(String(vi.mocked(fetch).mock.calls[1][1]?.body))).toEqual({ enabled: false });
      expect(toggle).not.toBeChecked();
    });

    it("keep showing what is in effect when the save fails", async () => {
      await renderWith(jsonResponse(200, history({ digestAvailable: true })));
      vi.mocked(fetch).mockResolvedValueOnce(new Response(null, { status: 500 }));
      const toggle = screen.getByRole("switch", { name: /email me when something changes/i });
      await userEvent.setup().click(toggle);

      expect(toggle).not.toBeChecked();
      expect(screen.getByText(/we couldn't save that/i)).toBeVisible();
    });

    it.each([
      ["the server doesn't know which admin this session is (409)", jsonResponse(409, { error: "SIGN_IN_AGAIN" })],
      ["the session has expired (401)", new Response(null, { status: 401 })],
    ])("ask the admin to sign in again when %s", async (_, response) => {
      await renderWith(jsonResponse(200, history({ digestAvailable: true })));
      vi.mocked(fetch).mockResolvedValueOnce(response);
      const toggle = screen.getByRole("switch", { name: /email me when something changes/i });
      await userEvent.setup().click(toggle);
      expect(toggle).not.toBeChecked();
      expect(screen.getByText(/sign in again to change this/i)).toBeVisible();
    });

    it("stay on when saved, even if reading the address back fails", async () => {
      await renderWith(jsonResponse(200, history({ digestAvailable: true })));
      vi.mocked(fetch)
        .mockResolvedValueOnce(new Response(null, { status: 204 }))
        .mockResolvedValueOnce(new Response(null, { status: 500 }));
      const toggle = screen.getByRole("switch", { name: /email me when something changes/i });
      await userEvent.setup().click(toggle);

      expect(toggle).toBeChecked();
      expect(screen.getByText(/sent to you, only when/i)).toBeVisible();
    });

    it("say they need the weekly rescan when it is off", async () => {
      await renderWith(jsonResponse(200, history({ digestAvailable: true, monitoringEnabled: false })));
      expect(screen.getByText(/it needs the weekly rescan, which is off/i)).toBeVisible();
    });

    it("add no control that touches the Workspace (Rule 8)", async () => {
      await renderWith(jsonResponse(200, history({ digestAvailable: true, digestRecipient: "admin@example.com" })));
      expect(screen.queryAllByRole("button")).toHaveLength(0);
      expect(screen.getAllByRole("switch")).toHaveLength(2);
      expect(document.body.textContent?.toLowerCase()).not.toMatch(/\b(delete|revoke|unassign|remove (it|them|licen))/);
    });
  });

  it("refetches when the scan status moves on", async () => {
    vi.mocked(fetch)
      .mockResolvedValueOnce(jsonResponse(200, history({ completedScanCount: 1, latestChange: null })))
      .mockResolvedValueOnce(jsonResponse(200, history({})));
    let rerender!: ReturnType<typeof render>["rerender"];
    await act(async () => {
      rerender = render(<History scanStatus="ROSTER_READY" />).rerender;
    });
    expect(screen.getByText(/history starts with your second complete scan/i)).toBeVisible();
    await act(async () => {
      rerender(<History scanStatus="COMPLETE" />);
    });
    expect(screen.getByText("2 licences")).toBeVisible();
  });

  it("shows a free domain the paid-plan card and never asks for the history", () => {
    render(
      <WithBilling billing={billingDto()}>
        <History />
      </WithBilling>,
    );
    expect(screen.getByRole("heading", { name: "History, weekly rescans and the change email" })).toBeVisible();
    expect(screen.getByRole("button", { name: "Upgrade" })).toBeVisible();
    expect(fetch).not.toHaveBeenCalled();
  });

  it("shows the paid-plan card and refreshes billing when the server says 402 to a domain billed as paid", async () => {
    const refresh = vi.fn(async () => billingDto());
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(402, { reason: "PAID_FEATURE" }));
    await act(async () => {
      render(
        <WithBilling billing={billingDto({ paid: true })} refresh={refresh}>
          <History />
        </WithBilling>,
      );
    });
    expect(screen.getByRole("heading", { name: "History, weekly rescans and the change email" })).toBeVisible();
    expect(screen.queryByText(/couldn't load/i)).toBeNull();
    expect(refresh).toHaveBeenCalledOnce();
  });

  it.each([
    ["no billing state", null],
    ["billing switched off", billingDto({ enabled: false })],
  ])("never locks with %s", async (_name, billing) => {
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(200, history({})));
    await act(async () => {
      render(
        <WithBilling billing={billing}>
          <History />
        </WithBilling>,
      );
    });
    expect(screen.queryByRole("button", { name: "Upgrade" })).toBeNull();
    expect(fetch).toHaveBeenCalled();
  });
});
