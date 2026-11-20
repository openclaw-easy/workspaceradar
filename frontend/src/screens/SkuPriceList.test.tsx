/**
 * SkuPriceList -- the domain's licences with the price each is costed at. A declared rate wins
 * over the list price; neither is "Not priced", never zero (Rule 3). Read-only: picking a licence
 * only hands it to the form.
 */
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { TenantPricesDto } from "../api/types";
import { render, screen, within } from "../test/render";
import SkuPriceList from "./SkuPriceList";

const eur = (minorUnits: number) => ({ minorUnits, currency: "EUR" as const });

const prices: TenantPricesDto = {
  currency: "EUR",
  skus: [
    { skuId: "1010020028", skuName: "Google Workspace Business Standard", seatCount: 31, listPrice: eur(1360), declaredPrice: null, committedSeats: null },
    { skuId: "1010020025", skuName: "Google Workspace Business Plus", seatCount: 7, listPrice: eur(2110), declaredPrice: eur(1990), committedSeats: 9 },
    { skuId: "1010470001", skuName: "Gemini Business", seatCount: 5, listPrice: null, declaredPrice: null, committedSeats: null },
  ],
};

function mockPrices(status: number, body?: unknown) {
  vi.mocked(fetch).mockImplementation(
    async () => new Response(body === undefined ? null : JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } }),
  );
}

describe("SkuPriceList", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));
  afterEach(() => vi.unstubAllGlobals());

  it("lists each licence by name with its seats and the price it is costed at", async () => {
    mockPrices(200, prices);
    render(<SkuPriceList onPick={vi.fn()} />);

    const row = (id: string) => within(document.querySelector(`[data-sku-id="${id}"]`) as HTMLElement);
    expect(await screen.findByText("Business Standard")).toBeVisible();
    expect(row("1010020028").getByText("31")).toBeVisible();
    expect(row("1010020028").getByText("(list)")).toBeVisible();
    // A declared rate wins, and says so.
    expect(row("1010020025").getByText("19.90 EUR")).toBeVisible();
    expect(row("1010020025").getByText("your rate")).toBeVisible();
    // Neither price: "Not priced", never 0.00.
    expect(row("1010470001").getByText("Not priced")).toBeVisible();
    expect(row("1010470001").queryByText(/0\.00/)).toBeNull();
  });

  it("shows a licence the latest scan did not see with a dash for its seats and why (ruling 274)", async () => {
    mockPrices(200, {
      currency: "EUR",
      skus: [
        ...prices.skus,
        {
          skuId: "1010380002", skuName: "AppSheet Enterprise Standard", seatCount: 0, listPrice: null, declaredPrice: eur(900),
          committedSeats: null, seatsDeclarable: false, seenOnLatestScan: false, notSeen: "PRODUCT_UNREAD", productName: "AppSheet",
        },
        {
          skuId: "1010380003", skuName: "AppSheet Enterprise Plus", seatCount: 0, listPrice: null, declaredPrice: null,
          committedSeats: null, seatsDeclarable: false, seenOnLatestScan: false, notSeen: "PRODUCT_UNREAD", productName: "AppSheet",
        },
        {
          skuId: "1010020025x", skuName: "Old licence", seatCount: 0, listPrice: null, declaredPrice: eur(500),
          committedSeats: null, seatsDeclarable: false, seenOnLatestScan: false, notSeen: "NOT_HELD", productName: null,
        },
        {
          skuId: "1010020026x", skuName: "Old unpriced licence", seatCount: 0, listPrice: null, declaredPrice: null,
          committedSeats: null, seatsDeclarable: false, seenOnLatestScan: false, notSeen: "NOT_HELD", productName: null,
        },
      ],
    });
    render(<SkuPriceList onPick={vi.fn()} planType="ANNUAL_COMMITMENT" />);
    const row = (id: string) => within(document.querySelector(`[data-sku-id="${id}"]`) as HTMLElement);
    await screen.findByText("Business Standard");

    expect(row("1010380002").getByText("Not seen on the latest scan: Google's list of AppSheet licences could not be read. Your rate is kept.")).toBeVisible();
    const seats = within(document.querySelector(`[data-sku-id="1010380002"] [data-cell="seats"]`) as HTMLElement);
    expect(seats.getByText("—")).toBeVisible();
    expect(seats.queryByText("0")).toBeNull();
    expect(row("1010380002").queryByText("0")).toBeNull();
    expect(row("1010380003").getByText("Not seen on the latest scan: Google's list of AppSheet licences could not be read.")).toBeVisible();
    expect(row("1010020025x").getByText("Not seen on the latest scan. Your rate is kept.")).toBeVisible();
    // No rate was entered, so none is said to be kept.
    expect(row("1010020026x").getByText("Not seen on the latest scan.")).toBeVisible();
    expect(row("1010020026x").queryByText(/Your rate is kept/)).toBeNull();
    // Seen rows are unchanged.
    expect(row("1010020028").getByText("31")).toBeVisible();
    expect(row("1010020028").queryByText(/Not seen/)).toBeNull();
  });

  it("shows the seats you pay for, flags unassigned ones, and offers to add a missing count", async () => {
    mockPrices(200, prices);
    render(<SkuPriceList onPick={vi.fn()} planType="ANNUAL_COMMITMENT" />);

    const row = (id: string) => within(document.querySelector(`[data-sku-id="${id}"]`) as HTMLElement);
    await screen.findByText("Business Standard");
    // 9 paid for, 7 assigned.
    expect(row("1010020025").getByText("9")).toBeVisible();
    expect(row("1010020025").getByText("2 unassigned")).toBeVisible();
    expect(row("1010020028").getByRole("button", { name: /enter the seats you pay for: business standard/i })).toBeVisible();
  });

  it("offers no seat count for an add-on, whose seats the server will not take (ruling 184, amended)", async () => {
    mockPrices(200, {
      ...prices,
      skus: [
        ...prices.skus,
        { skuId: "1010380002", skuName: "AppSheet Enterprise Standard", seatCount: 2, listPrice: null, declaredPrice: null, committedSeats: null, seatsDeclarable: false },
      ],
    });
    render(<SkuPriceList onPick={vi.fn()} planType="ANNUAL_COMMITMENT" />);

    const row = (id: string) => within(document.querySelector(`[data-sku-id="${id}"]`) as HTMLElement);
    await screen.findByText("Business Standard");
    const cell = within(document.querySelector(`[data-sku-id="1010380002"] [data-cell="committed"]`) as HTMLElement);
    expect(cell.queryByRole("button")).toBeNull();
    expect(cell.getByText("—")).toBeVisible();
    // It can still be priced.
    expect(row("1010380002").getByRole("button", { name: /set your rate/i })).toBeVisible();
  });

  it("on the Flexible plan drops the column and says why", async () => {
    mockPrices(200, prices);
    render(<SkuPriceList onPick={vi.fn()} planType="FLEXIBLE" />);

    await screen.findByText("Business Standard");
    expect(screen.queryByRole("columnheader", { name: "Seats you pay for" })).toBeNull();
    expect(screen.getByText(/Google bills per user account/)).toBeVisible();
  });

  it("saves a seat count from the dialog and reads the list again", async () => {
    mockPrices(200, prices);
    render(<SkuPriceList onPick={vi.fn()} planType="ANNUAL_COMMITMENT" />);
    const user = userEvent.setup();

    await user.click(await screen.findByRole("button", { name: /enter the seats you pay for: business standard/i }));
    const field = screen.getByLabelText("Seats on your invoice");
    await user.type(field, "30");
    await user.click(screen.getByRole("button", { name: "Save seats" }));

    const put = vi.mocked(fetch).mock.calls.find((c) => (c[1] as RequestInit | undefined)?.method === "PUT");
    expect(put).toBeDefined();
    expect(put![0]).toBe("/api/v1/tenant/commitments/1010020028");
    expect(JSON.parse(String((put![1] as RequestInit).body))).toEqual({ seats: 30 });
    await vi.waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    // Initial read, then the refresh after saving.
    expect(vi.mocked(fetch).mock.calls.filter((c) => c[0] === "/api/v1/tenant/prices")).toHaveLength(2);
  });

  it("refuses a seat count that isn't a whole number, without sending anything", async () => {
    mockPrices(200, prices);
    render(<SkuPriceList onPick={vi.fn()} planType="ANNUAL_COMMITMENT" />);
    const user = userEvent.setup();

    await user.click(await screen.findByRole("button", { name: /enter the seats you pay for: business standard/i }));
    await user.type(screen.getByLabelText("Seats on your invoice"), "3.5");
    await user.click(screen.getByRole("button", { name: "Save seats" }));

    expect(screen.getByRole("alert")).toHaveTextContent(/whole number/);
    expect(vi.mocked(fetch).mock.calls.some((c) => (c[1] as RequestInit | undefined)?.method === "PUT")).toBe(false);
  });

  it("forgets a declared count, and words nothing as a removal (Rule 8)", async () => {
    mockPrices(200, prices);
    render(<SkuPriceList onPick={vi.fn()} planType="ANNUAL_COMMITMENT" />);
    const user = userEvent.setup();

    await user.click(await screen.findByRole("button", { name: /change the seats you pay for: business plus/i }));
    expect(screen.queryAllByRole("button", { name: /remove|delete|release|revoke|cancel/i })).toEqual([]);
    await user.click(screen.getByRole("button", { name: "Forget this number" }));

    const del = vi.mocked(fetch).mock.calls.find((c) => (c[1] as RequestInit | undefined)?.method === "DELETE");
    expect(del?.[0]).toBe("/api/v1/tenant/commitments/1010020025");
  });

  it("hands the picked licence to the form", async () => {
    mockPrices(200, prices);
    const onPick = vi.fn();
    render(<SkuPriceList onPick={onPick} />);

    await userEvent.click(await screen.findByRole("button", { name: "Set your rate for Business Plus" }));
    expect(onPick).toHaveBeenCalledWith(prices.skus[1]);
  });

  it("says the list fills after the first scan when the domain has none yet", async () => {
    mockPrices(200, { currency: "EUR", skus: [] });
    render(<SkuPriceList onPick={vi.fn()} />);

    expect(await screen.findByText(/appear here after your first scan/)).toBeVisible();
  });

  it("steps aside when the list can't be read, leaving the form to work alone", async () => {
    mockPrices(500);
    const { container } = render(<SkuPriceList onPick={vi.fn()} />);

    await vi.waitFor(() => expect(container).toBeEmptyDOMElement());
  });

  it("steps aside on a response that isn't a price list", async () => {
    mockPrices(200, { revokedAtGoogle: true });
    const { container } = render(<SkuPriceList onPick={vi.fn()} />);

    await vi.waitFor(() => expect(container).toBeEmptyDOMElement());
  });

  it("reads the list again when the caller says a price changed", async () => {
    mockPrices(200, prices);
    const { rerender } = render(<SkuPriceList onPick={vi.fn()} refreshKey={0} />);
    await screen.findByText("Business Standard");

    rerender(<SkuPriceList onPick={vi.fn()} refreshKey={1} />);
    await vi.waitFor(() => expect(vi.mocked(fetch)).toHaveBeenCalledTimes(2));
  });

  it("lists the Archived User prices apart, under their own heading, with no seat count", async () => {
    mockPrices(200, {
      ...prices,
      skus: [
        ...prices.skus,
        { skuId: "1010340006", skuName: "Google Workspace Business Standard - Archived User", seatCount: 0, listPrice: null, declaredPrice: null, committedSeats: null, seatsDeclarable: false, archivedUserOption: true },
      ],
    });
    render(<SkuPriceList onPick={() => {}} />);
    const optional = await screen.findByRole("table", { name: "Optional: what an Archived User licence costs you" });
    expect(within(optional).getByText("1010340006")).toBeVisible();
    expect(within(screen.getByRole("table", { name: "Your licences" })).queryByText("1010340006")).not.toBeInTheDocument();
    expect(within(optional).getByRole("button", { name: /Set your rate for/ })).toBeVisible();
    expect(within(optional).queryByText(/Not seen/)).toBeNull();
  });

  it("says a kept Archived User rate whose edition is no longer held is not seen, in its own table (ruling 367)", async () => {
    mockPrices(200, {
      ...prices,
      skus: [
        ...prices.skus,
        {
          skuId: "1010340004", skuName: "Google Workspace Business Plus - Archived User", seatCount: 0, listPrice: null, declaredPrice: eur(400),
          committedSeats: null, seatsDeclarable: false, archivedUserOption: true, seenOnLatestScan: false, notSeen: "NOT_HELD", productName: null,
        },
      ],
    });
    render(<SkuPriceList onPick={() => {}} />);
    const optional = await screen.findByRole("table", { name: "Optional: what an Archived User licence costs you" });
    const row = within(optional.querySelector('[data-sku-id="1010340004"]') as HTMLElement);
    expect(row.getByText("Not seen on the latest scan. Your rate is kept.")).toBeVisible();
    expect(row.getByText("4.00 EUR")).toBeVisible();
  });
});
