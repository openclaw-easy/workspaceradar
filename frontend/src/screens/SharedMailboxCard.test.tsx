/**
 * SharedMailboxCard -- active role inboxes on paid seats. A suggestion, worded by plan, with the
 * candidates named; nothing shows while the scan runs or when there are none.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { SharedMailboxesDto } from "../api/types";
import { mailboxCopy } from "../lib/mailbox";
import { render, screen, within } from "../test/render";
import SharedMailboxCard from "./SharedMailboxCard";

const eur = (minorUnits: number) => ({ minorUnits, currency: "EUR" as const });

function dto(over: Partial<SharedMailboxesDto> = {}): SharedMailboxesDto {
  return {
    jobId: "job-1",
    state: "READY",
    candidates: [
      { seatId: "s1", primaryEmail: "info@example.com", monthlyCost: eur(1360), provenance: "LIST_PRICE_ESTIMATE" },
      { seatId: "s2", primaryEmail: "office@example.com", monthlyCost: eur(680), provenance: "LIST_PRICE_ESTIMATE" },
    ],
    monthlyValue: eur(2040),
    unpricedCount: 0,
    byProvenance: { LIST_PRICE_ESTIMATE: eur(2040) },
    realisation: "NOW",
    renewalDate: null,
    ...over,
  };
}

function mock(body: unknown, status = 200) {
  vi.mocked(fetch).mockImplementation(async () => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } }));
}

describe("mailboxCopy", () => {
  it("states the pattern, the free alternatives and the check, by plan", () => {
    const c = mailboxCopy(dto());
    expect(c.headline).toBe("20.40 EUR a month");
    expect(c.detail).toContain("2 paid seats look like a shared role inbox");
    expect(c.detail).toContain("A Google Group with a Collaborative Inbox, or an alias on someone's account, does the same for free.");
    expect(c.detail).toContain("Check who reads them first.");
    expect(mailboxCopy(dto({ realisation: "AT_RENEWAL", renewalDate: "2027-03-31" })).detail).toContain("at renewal on 31 March 2027, if you renew for fewer licences.");
  });

  it("with no declared plan, the annual case carries the condition too", () => {
    expect(mailboxCopy(dto({ realisation: "DEPENDS_ON_PLAN" })).detail).toContain("On an annual plan, from renewal, if you renew for fewer licences.");
  });

  it("speaks in the singular, and without a price names the count", () => {
    const one = dto({ candidates: [dto().candidates[0]], monthlyValue: null, byProvenance: {} });
    expect(mailboxCopy(one).headline).toBe("1 shared mailbox");
    expect(mailboxCopy(one).detail).toContain("1 paid seat looks like a shared role inbox: it receives mail");
  });
});

describe("SharedMailboxCard", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));
  afterEach(() => vi.unstubAllGlobals());

  it("names the candidates with their cost, the figure marked as an estimate", async () => {
    mock(dto());
    render(<SharedMailboxCard jobId="job-1" />);

    expect(await screen.findByRole("heading", { name: "Shared mailboxes on paid seats" })).toBeVisible();
    expect(screen.getByText("20.40 EUR a month").closest("[data-provenance]")).toHaveAttribute("data-provenance", "estimated");
    const list = within(screen.getByRole("list", { name: "Shared mailbox candidates" }));
    expect(list.getByText("info@example.com · 13.60 EUR")).toBeVisible();
    expect(screen.queryAllByRole("button")).toEqual([]);
  });

  it("shows the first six and counts the rest", async () => {
    const many = Array.from({ length: 8 }, (_, i) => ({ seatId: `s${i}`, primaryEmail: `info${i}@example.com`, monthlyCost: null, provenance: "UNPRICED" as const }));
    mock(dto({ candidates: many, monthlyValue: null, byProvenance: {} }));
    render(<SharedMailboxCard jobId="job-1" />);

    expect(await screen.findByText("and 2 more")).toBeVisible();
    expect(screen.queryByText("info7@example.com")).toBeNull();
  });

  it.each([
    ["there are none", dto({ candidates: [], monthlyValue: null })],
    ["the scan is still running", dto({ state: "PENDING", candidates: [] })],
  ])("shows nothing when %s", async (_why, body) => {
    mock(body);
    const { container } = render(<SharedMailboxCard jobId="job-1" />);
    await vi.waitFor(() => expect(vi.mocked(fetch)).toHaveBeenCalled());
    await new Promise((r) => setTimeout(r, 0));
    expect(container).toBeEmptyDOMElement();
  });
});
