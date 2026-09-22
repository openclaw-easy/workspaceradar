/**
 * SeatTable -- the seat-by-seat ledger behind the Dashboard's reconciliation (Task 23 brief).
 * The four tests below are the brief's exact names; the values inside them are this task's own,
 * built to exercise the guards the brief calls out: an `UNKNOWN`/unpriced seat is a first-class
 * row (never hidden), the money column is a "licence cost" (never a "saving" -- CLAUDE.md rule
 * 2, Batch 2's `monthlyLicenceCost` rename), a partly-priced seat's `unpricedSkuCount` is
 * visible on its own row, and the envelope's `status`/`snapshotDate` sit above the table even
 * when the scan is `PARTIAL`.
 *
 * The last two tests are Task 24's: `onSelectSeat` is the activation hook `Seats` wires to
 * `EvidenceDrawer`, and both click and keyboard (Enter/Space) activation are covered, since a
 * row is reachable but not a native `<button>`.
 */
import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import SeatTable from "./SeatTable";
import { ESTIMATE_SOURCE } from "./Reconciliation";
import type { SeatDto, SeatPageDto } from "../api/types";

function seat(overrides: Partial<SeatDto>): SeatDto {
  return {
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
    ...overrides,
  };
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
    seats: [seat({})],
    ...overrides,
  };
}

describe("SeatTable", () => {
  it("shows unknown and unpriced seats as first-class rows, not hidden", () => {
    const page = seatPage({
      totalCount: 2,
      seats: [
        seat({ seatId: "seat-unknown", primaryEmail: "unknown@example.com", state: "UNKNOWN", monthlyLicenceCost: null, provenance: null }),
        seat({ seatId: "seat-unpriced", primaryEmail: "unpriced@example.com", state: "DORMANT", unpricedSkuCount: 2 }),
      ],
    });

    render(<SeatTable page={page} currency="EUR" />);

    expect(screen.getByRole("rowheader", { name: "unknown@example.com" })).toBeVisible();
    expect(screen.getByRole("rowheader", { name: "unpriced@example.com" })).toBeVisible();
  });

  it("labels the money column as a licence cost, never as a saving", () => {
    const page = seatPage({});

    render(<SeatTable page={page} currency="EUR" />);

    expect(screen.getByRole("columnheader", { name: /licence cost/i })).toBeVisible();
    expect(screen.queryByRole("columnheader", { name: /saving/i })).toBeNull();
  });

  it("flags a seat whose licences are only partly priced", () => {
    const page = seatPage({
      seats: [seat({ unpricedSkuCount: 3 })],
    });

    render(<SeatTable page={page} currency="EUR" />);

    expect(screen.getByText(/3 skus unpriced/i)).toBeVisible();
  });

  it("carries the scan's status and snapshot date above the table", () => {
    const page = seatPage({ status: "PARTIAL", snapshotDate: "2026-09-16" });

    render(<SeatTable page={page} currency="EUR" />);

    expect(screen.getByText(/PARTIAL/)).toBeVisible();
    expect(screen.getByText(/16 Sept/)).toBeVisible();
  });

  it("renders a message rather than an empty table shell when the page has no seats", () => {
    const page = seatPage({ totalCount: 0, seats: [] });

    render(<SeatTable page={page} currency="EUR" />);

    expect(screen.queryByRole("table")).toBeNull();
    expect(screen.getByText(/no seats/i)).toBeVisible();
  });

  it("never marks an UNKNOWN row with the alert token, only muted styling and an em dash", () => {
    const page = seatPage({
      seats: [seat({ state: "UNKNOWN", monthlyLicenceCost: null, provenance: null })],
    });

    render(<SeatTable page={page} currency="EUR" />);

    const stateCell = screen.getByText("Unknown");
    expect(stateCell.className).not.toMatch(/alert/i);
    expect(screen.getByText("—")).toBeVisible();
  });

  it("carries an accessible description on a LIST_PRICE_ESTIMATE figure -- title and aria-description, not colour or underline alone", () => {
    // Task 23 fix round, Important 1: `Reconciliation.tsx` establishes this convention (its own
    // doc comment explains why both attributes are needed -- `aria-description` is ARIA 1.3 and
    // not reliably announced by every screen reader, so `title` is the fallback, not decoration).
    // The first pass of this table applied only the visual dotted-underline class and dropped
    // both attributes.
    const page = seatPage({
      seats: [seat({ provenance: "LIST_PRICE_ESTIMATE", monthlyLicenceCost: { minorUnits: 1200, currency: "EUR" } })],
    });

    render(<SeatTable page={page} currency="EUR" />);

    const figure = screen.getByText("12.00");
    expect(figure).toHaveAttribute("aria-description", ESTIMATE_SOURCE);
    expect(figure).toHaveAttribute("title", ESTIMATE_SOURCE);
  });

  it("does not carry the estimate description on an ADMIN_DECLARED (measured) figure", () => {
    const page = seatPage({
      seats: [
        seat({
          provenance: "ADMIN_DECLARED",
          monthlyLicenceCost: { minorUnits: 1200, currency: "EUR" },
        }),
      ],
    });

    render(<SeatTable page={page} currency="EUR" />);

    const figure = screen.getByText("12.00");
    expect(figure).not.toHaveAttribute("aria-description");
    expect(figure).not.toHaveAttribute("title");
  });

  it("gives every body row correct table semantics and keyboard reachability", () => {
    const page = seatPage({});

    render(<SeatTable page={page} currency="EUR" />);

    const columnHeaders = screen.getAllByRole("columnheader").map((header) => header.textContent);
    expect(columnHeaders).toEqual([
      "Seat",
      "Org unit",
      "State",
      "Days inactive",
      "Last activity",
      "Licence cost (EUR)",
    ]);

    const row = screen.getByRole("rowheader", { name: "a.person@example.com" }).closest("tr");
    expect(row).not.toBeNull();
    expect(row).toHaveAttribute("tabindex", "0");
    expect(row).toHaveAttribute("data-seat-id", "seat-1");
  });

  it("calls onSelectSeat with the seat's id when its row is clicked", async () => {
    const page = seatPage({});
    const onSelectSeat = vi.fn();
    const user = userEvent.setup();

    render(<SeatTable page={page} currency="EUR" onSelectSeat={onSelectSeat} />);

    const row = screen.getByRole("rowheader", { name: "a.person@example.com" }).closest("tr");
    expect(row).not.toBeNull();
    await user.click(row as HTMLElement);

    expect(onSelectSeat).toHaveBeenCalledWith("seat-1");
  });

  it("calls onSelectSeat when Enter or Space is pressed on a focused row", async () => {
    const page = seatPage({});
    const onSelectSeat = vi.fn();
    const user = userEvent.setup();

    render(<SeatTable page={page} currency="EUR" onSelectSeat={onSelectSeat} />);

    const row = screen.getByRole("rowheader", { name: "a.person@example.com" }).closest("tr") as HTMLElement;
    row.focus();
    await user.keyboard("{Enter}");
    expect(onSelectSeat).toHaveBeenCalledWith("seat-1");

    onSelectSeat.mockClear();
    await user.keyboard(" ");
    expect(onSelectSeat).toHaveBeenCalledWith("seat-1");
  });

  it("never throws when a row is clicked without onSelectSeat wired up", async () => {
    const page = seatPage({});
    const user = userEvent.setup();

    render(<SeatTable page={page} currency="EUR" />);

    const row = screen.getByRole("rowheader", { name: "a.person@example.com" }).closest("tr");
    await expect(user.click(row as HTMLElement)).resolves.not.toThrow();
  });
});
