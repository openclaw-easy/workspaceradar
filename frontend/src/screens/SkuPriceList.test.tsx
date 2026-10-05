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
    { skuId: "1010020028", skuName: "Google Workspace Business Standard", seatCount: 31, listPrice: eur(1360), declaredPrice: null },
    { skuId: "1010020025", skuName: "Google Workspace Business Plus", seatCount: 7, listPrice: eur(2110), declaredPrice: eur(1990) },
    { skuId: "1010470001", skuName: "Gemini Business", seatCount: 5, listPrice: null, declaredPrice: null },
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
});
