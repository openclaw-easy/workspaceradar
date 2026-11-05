/**
 * EditionFitCard -- the whole domain may fit a cheaper edition. Shows only a recommendation,
 * words it by plan, lists what can't be measured as a checklist, and offers no button that would
 * change anything (Rule 8).
 */
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { EditionFitDto } from "../api/types";
import { editionCopy, formatStorage } from "../lib/edition";
import { render, screen, within } from "../test/render";
import EditionFitCard from "./EditionFitCard";

const eur = (minorUnits: number) => ({ minorUnits, currency: "EUR" as const });

function dto(over: Partial<EditionFitDto> = {}): EditionFitDto {
  return {
    jobId: "job-1", state: "RECOMMENDED", reason: null, current: "STANDARD", target: "STARTER", seats: 40, keptSeats: 40,
    usedMb: 160 * 1024, targetPoolMb: 40 * 30 * 1024, storageReportDate: "2026-10-02", vaultUsed: false,
    monthlySaving: eur(27200), provenance: "LIST_PRICE_ESTIMATE", realisation: "NOW", renewalDate: null,
    caveats: ["NO_MEET_RECORDING", "MEETINGS_OVER_100"],
    ...over,
  };
}

function mock(body: unknown, status = 200) {
  vi.mocked(fetch).mockImplementation(async () => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } }));
}

describe("edition copy", () => {
  it("formats storage in binary units, as Google states its pools", () => {
    expect(formatStorage(160 * 1024)).toBe("160 GB");
    expect(formatStorage(2.5 * 1024 * 1024)).toBe("2.5 TB");
    expect(formatStorage(512)).toBe("512 MB");
  });

  it("states seats, storage against the cheaper pool, and when it saves, by plan", () => {
    const c = editionCopy(dto());
    expect(c.headline).toBe("272.00 EUR a month");
    expect(c.detail).toBe("All 40 seats are on Business Standard. Your domain uses 160 GB of storage; Business Starter includes 1.2 TB for 40 users.");
    expect(c.when).toContain("from your next bill");
    expect(editionCopy(dto({ realisation: "AT_RENEWAL", renewalDate: "2027-03-31" })).when).toContain("at renewal on 31 March 2027, if you choose it when you renew.");
    expect(editionCopy(dto({ realisation: "DEPENDS_ON_PLAN" })).when).toContain("on an annual plan, at renewal, if you choose it when you renew.");
  });

  it("says the saving covers only the seats not already counted as idle or shared mailboxes", () => {
    const c = editionCopy(dto({ keptSeats: 34 }));
    expect(c.detail).toContain(
      "The saving counts the 34 seats left once the 6 already counted as idle or as shared mailboxes are removed, so it adds to those figures.",
    );
    expect(editionCopy(dto()).detail).not.toContain("already counted");
    expect(editionCopy(dto({ keptSeats: 34, monthlySaving: null })).detail).not.toContain("already counted");
  });

  it("says Vault went unused when leaving Plus, and names the target without a price", () => {
    const c = editionCopy(dto({ current: "PLUS", target: "STANDARD", monthlySaving: null }));
    expect(c.headline).toBe("Business Standard may be enough");
    expect(c.detail).toContain("Nobody used Vault in the last six months.");
  });
});

describe("EditionFitCard", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));
  afterEach(() => vi.unstubAllGlobals());

  it("shows the saving, marked as an estimate, and the checklist, with no button", async () => {
    mock(dto());
    render(<EditionFitCard jobId="job-1" />);

    expect(await screen.findByRole("heading", { name: "Your plan may be bigger than you need" })).toBeVisible();
    expect(screen.getByText("272.00 EUR a month").closest("[data-provenance]")).toHaveAttribute("data-provenance", "estimated");
    const list = within(screen.getByRole("list", { name: "Check before you switch" }));
    expect(list.getByText(/Nobody needs to record Meet calls/)).toBeVisible();
    expect(screen.queryAllByRole("button")).toEqual([]);
    expect(vi.mocked(fetch).mock.calls[0][0]).toBe("/api/v1/scans/job-1/edition-fit");
  });

  it.each(["FITS_CURRENT", "NOT_JUDGED", "NOT_APPLICABLE", "PENDING", "NOT_RECORDED"] as const)("shows nothing when the state is %s", async (state) => {
    mock(dto({ state, target: null, monthlySaving: null }));
    const { container } = render(<EditionFitCard jobId="job-1" />);
    await vi.waitFor(() => expect(vi.mocked(fetch)).toHaveBeenCalled());
    await new Promise((r) => setTimeout(r, 0));
    expect(container).toBeEmptyDOMElement();
  });

  it("shows nothing when the check can't be read", async () => {
    mock({}, 500);
    const { container } = render(<EditionFitCard jobId="job-1" />);
    await vi.waitFor(() => expect(vi.mocked(fetch)).toHaveBeenCalled());
    expect(container).toBeEmptyDOMElement();
  });
});
