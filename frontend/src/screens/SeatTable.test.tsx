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
import { render, screen, waitFor, within } from "../test/render";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { jsonResponse } from "../test/billing";
import { proposalDto } from "../test/agent";
import { renderAt } from "../test/router";
import SeatTable from "./SeatTable";
import { atRenewalQualifier, degradedEvidenceNote } from "../lib/copy";
import { ESTIMATE_SOURCE } from "../lib/copy";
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
    lastLoginMisleading: false,
    why: "Dormant: no activity signal in the last 120 days.",
    atRisk: null,
    neverUsed: false,
    neverSignedIn: false,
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
    archivedSkippedCount: 0,
    skuNames: {},
    seats: [seat({})],
    ...overrides,
  };
}

describe("SeatTable", () => {
  it("shows a seat's phones and tablets only from a read that was made and found some, never 0 (mobile devices ruling 1018)", () => {
    const seats = [seat({ seatId: "a", primaryEmail: "a@example.com" }), seat({ seatId: "b", primaryEmail: "b@example.com" })];
    const { unmount } = render(<SeatTable page={seatPage({ seats, totalCount: 2, devices: { a: 2 }, devicesRead: "READ" })} currency="EUR" />);
    expect(screen.getByRole("rowheader", { name: /a@example\.com/ })).toHaveTextContent("2 phones or tablets");
    expect(screen.getByRole("rowheader", { name: /b@example\.com/ })).not.toHaveTextContent(/phone/);
    unmount();
    const partial = render(<SeatTable page={seatPage({ seats, totalCount: 2, devices: { a: 1 }, devicesRead: "PARTIAL" })} currency="EUR" />);
    expect(screen.getByText("At least 1 phone or tablet")).toBeVisible();
    partial.unmount();
    render(<SeatTable page={seatPage({ seats, totalCount: 2, devices: { a: 1 }, devicesRead: "FAILED" })} currency="EUR" />);
    expect(screen.queryByText(/phone or tablet/)).toBeNull();
  });

  it("shows a seat's add-ons as chips, and says how to price an unpriced one", () => {
    const page = seatPage({
      addOns: { "seat-1": [{ productId: "101038", skuId: "1010380002", skuName: "AppSheet Enterprise Standard", monthlyCost: null, provenance: "UNPRICED", treatment: "RELEASABLE" }] },
    });
    render(<SeatTable page={page} currency="EUR" />);
    expect(screen.getByText("AppSheet Enterprise Standard")).toBeVisible();
    expect(screen.getByText("Set a price in Settings to see what it costs.")).toBeVisible();
  });

  it("never asks for a price for an inventory licence (final review I4)", () => {
    const page = seatPage({
      addOns: {
        "seat-1": [
          { productId: "101038", skuId: "1010380001", skuName: "AppSheet Core", monthlyCost: null, provenance: "UNPRICED", treatment: "INVENTORY" },
          { productId: "101043", skuId: "1010430001", skuName: "Additional Storage", monthlyCost: null, provenance: "UNPRICED", treatment: "INVENTORY" },
        ],
      },
    });
    render(<SeatTable page={page} currency="EUR" />);
    expect(screen.getByText("AppSheet Core")).toBeVisible();
    expect(screen.queryByText("Set a price in Settings to see what it costs.")).toBeNull();
  });

  it("shows a priced add-on's monthly cost on its chip, and asks only about the unpriced one", () => {
    const page = seatPage({
      addOns: {
        "seat-1": [
          { productId: "101038", skuId: "1010380002", skuName: "AppSheet Enterprise Standard", monthlyCost: { minorUnits: 900, currency: "EUR" }, provenance: "ADMIN_DECLARED", treatment: "RELEASABLE" },
          { productId: "101038", skuId: "1010380001", skuName: "AppSheet Core", monthlyCost: null, provenance: "UNPRICED", treatment: "INVENTORY" },
        ],
      },
    });
    render(<SeatTable page={page} currency="EUR" />);
    const chip = screen.getByText("AppSheet Enterprise Standard · 9.00 EUR a month");
    expect(chip).toBeVisible();
    expect(chip.closest("[title]")).toHaveAttribute("title", "Your rate, from Settings");
    expect(screen.queryByText("Set a price in Settings to see what it costs.")).toBeNull();
  });

  it("says how many archived users were left out, and why", () => {
    // B6: archived users get no verdict; the table must not leave them silently missing.
    render(<SeatTable page={seatPage({ archivedSkippedCount: 2 })} currency="EUR" />);
    expect(screen.getByText(/2 archived users are not judged/i)).toBeVisible();
  });

  it("says nothing about archived users when there are none", () => {
    render(<SeatTable page={seatPage({})} currency="EUR" />);
    expect(screen.queryByText(/archived user/i)).toBeNull();
  });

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

    expect(screen.getByText(/Partial scan/)).toBeVisible();
    expect(screen.getByText(/16 Sept/)).toBeVisible();
  });

  it("renders a message rather than an empty table shell when the page has no seats", () => {
    const page = seatPage({ totalCount: 0, seats: [] });

    render(<SeatTable page={page} currency="EUR" />);

    expect(screen.queryByRole("table")).toBeNull();
    expect(screen.getByText(/no seats/i)).toBeVisible();
  });

  it("never marks an UNKNOWN row with the alert token, only muted styling and an em dash", () => {
    // Final whole-branch review, critical 2. This test used to assert only that the state
    // cell's class did NOT match /alert/i and that SOME em dash was on screen -- deleting the
    // `state === "UNKNOWN"` branch in `stateCellClassName` left both assertions passing, because
    // the remaining class string contains no "alert" either and the em dash it found came from
    // the COST column (`monthlyLicenceCost === null`), a different column entirely. Both halves
    // are now positive and aimed at the cell they belong to.
    const page = seatPage({
      seats: [seat({ state: "UNKNOWN", monthlyLicenceCost: null, provenance: null })],
    });

    render(<SeatTable page={page} currency="EUR" />);

    // Since the MUI migration the state is a chip, and the decision this test guards is its
    // COLOUR: an unknown seat is muted (MUI's default colour), never a warning or error colour.
    // Asserting a `data-state` attribute instead would be true by construction -- it equals the
    // state whatever styling branch ran -- which is exactly the vacuous shape this test was
    // rewritten once already to escape.
    const chip = screen.getByText("Unknown").closest(".MuiChip-root") as HTMLElement;
    expect(chip).not.toBeNull();
    expect(chip).toHaveClass("MuiChip-colorDefault");
    expect(chip.className).not.toMatch(/colorError|colorWarning/);

    // The em dash belongs to the money column on this row, not to the state column -- assert it
    // where it actually lives.
    const row = chip.closest("tr") as HTMLElement;
    const costFigure = row.querySelector('[data-cell="cost"]') as HTMLElement;
    expect(costFigure).not.toBeNull();
    expect(costFigure.textContent).toBe("—");
    expect(costFigure).toHaveAttribute("data-incomplete", "true");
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
      "Licence",
      "Licence cost (EUR)",
    ]);

    const row = screen.getByRole("rowheader", { name: "a.person@example.com" }).closest("tr");
    expect(row).not.toBeNull();
    expect(row).toHaveAttribute("tabindex", "0");
    expect(row).toHaveAttribute("data-seat-id", "seat-1");
  });

  it("carries the at-renewal qualifier on the money column under an ANNUAL_COMMITMENT plan", () => {
    // Final whole-branch review, important 1. `SeatPageDto`'s own KDoc: "an ANNUAL_COMMITMENT
    // tenant's seat list must not be rendered as a table of money the admin can release this
    // month." `planType`/`renewalDate` were consumed by nothing here until this fix.
    const page = seatPage({ planType: "ANNUAL_COMMITMENT", renewalDate: "2027-06-30" });

    render(<SeatTable page={page} currency="EUR" />);

    const header = screen.getByRole("columnheader", { name: /licence cost/i });
    expect(header).toHaveTextContent(/releasable at renewal/i);
    expect(header).toHaveTextContent(/30 June 2027/);
    // Reconciliation's own vocabulary, not a second one invented here.
    expect(header.textContent).toContain(atRenewalQualifier("2027-06-30"));
  });

  it("says the renewal date is unknown rather than omitting the qualifier when it has none", () => {
    const page = seatPage({ planType: "ANNUAL_COMMITMENT", renewalDate: null });

    render(<SeatTable page={page} currency="EUR" />);

    const header = screen.getByRole("columnheader", { name: /licence cost/i });
    expect(header).toHaveTextContent(/releasable at renewal \(renewal date unknown\)/i);
  });

  it("leaves the money column unqualified on a FLEXIBLE plan -- there is nothing to defer", () => {
    const page = seatPage({ planType: "FLEXIBLE", renewalDate: null });

    render(<SeatTable page={page} currency="EUR" />);

    const header = screen.getByRole("columnheader", { name: /licence cost/i });
    expect(header).toHaveTextContent("Licence cost (EUR)");
    expect(header).not.toHaveTextContent(/at renewal/i);
  });

  it("says how many verdicts rest on incomplete evidence on a PARTIAL page", () => {
    const page = seatPage({ status: "PARTIAL", degradedVerdictCount: 12 });

    render(<SeatTable page={page} currency="EUR" />);

    expect(screen.getByText(degradedEvidenceNote(12))).toBeVisible();
    expect(screen.getByText(/12 seats are judged on incomplete evidence/i)).toBeVisible();
  });

  it("says it in the singular when exactly one verdict rests on incomplete evidence", () => {
    const page = seatPage({ status: "PARTIAL", degradedVerdictCount: 1 });

    render(<SeatTable page={page} currency="EUR" />);

    expect(screen.getByText(/1 seat is judged on incomplete evidence/i)).toBeVisible();
    expect(screen.queryByText(/seats are judged/i)).toBeNull();
  });

  it("says nothing about incomplete evidence on a COMPLETE page", () => {
    const page = seatPage({ status: "COMPLETE", degradedVerdictCount: 0 });

    render(<SeatTable page={page} currency="EUR" />);

    expect(screen.queryByText(/incomplete evidence/i)).toBeNull();
    expect(screen.getByText(/Complete scan/)).toBeVisible();
  });

  it("renders the scan status as copy, never as the raw wire enum", () => {
    const page = seatPage({ status: "PARTIAL", degradedVerdictCount: 3 });

    render(<SeatTable page={page} currency="EUR" />);

    const caption = document.querySelector('[data-testid="seat-table-caption"]') as HTMLElement;
    expect(caption).not.toBeNull();
    expect(caption.textContent).toContain("Partial scan");
    expect(caption.textContent).not.toMatch(/\bPARTIAL\b/);
    // The wire value is still carried as data, for anything that needs the enum itself.
    expect(caption).toHaveAttribute("data-scan-status", "PARTIAL");
  });

  it("names each seat's licences, with the SKU ids on hover rather than in the cell", () => {
    // The ids used to sit under each name because Settings sent the admin here for them; Settings now
    // lists every licence with its id and fills the price form itself (2026-11-11).
    const page = seatPage({
      totalCount: 2,
      seats: [
        seat({ seatId: "seat-a", primaryEmail: "a@example.com", skuIds: ["1010020020", "1010060001"] }),
        seat({ seatId: "seat-b", primaryEmail: "b@example.com", skuIds: [] }),
      ],
    });

    render(<SeatTable page={{ ...page, skuNames: { "1010020020": "Google Workspace Enterprise Plus" } }} currency="EUR" />);

    expect(screen.getByRole("columnheader", { name: "Licence" })).toBeVisible();
    // Google's name, without the prefix; an unnamed SKU falls back to its id...
    expect(screen.getByText("Enterprise Plus, 1010060001")).toBeVisible();
    // ...and the ids are on hover, not set out as a second line of code under every name.
    expect(screen.getByText("Enterprise Plus, 1010060001")).toHaveAttribute("title", "SKU 1010020020, 1010060001");
    expect(screen.queryByText("1010020020, 1010060001")).toBeNull();

    // A seat holding no licence at all gets an em dash, never an empty cell that reads as a
    // rendering failure.
    const emptyRow = screen.getByRole("rowheader", { name: "b@example.com" }).closest("tr") as HTMLElement;
    const skuCell = emptyRow.querySelector('[data-cell="skus"]') as HTMLElement;
    expect(skuCell.textContent).toBe("—");
  });

  it("says an active seat's cost is not counted because it is in use, not a bare dash", () => {
    const page = seatPage({ totalCount: 1, seats: [seat({ seatId: "seat-a", primaryEmail: "a@example.com", state: "ACTIVE", monthlyLicenceCost: null, provenance: null })] });
    render(<SeatTable page={page} currency="EUR" />);
    const cost = screen.getByRole("rowheader", { name: "a@example.com" }).closest("tr")!.querySelector('[data-cell="cost"]') as HTMLElement;
    expect(cost.textContent).toBe("in use");
    expect(cost).toHaveAttribute("title", "Only idle seats are priced. This one is in use.");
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

  it("does nothing at all when a row is activated without onSelectSeat wired up", async () => {
    // Final whole-branch review, critical 3. This assertion used to be
    // `await expect(user.click(row)).resolves.not.toThrow()`, which under `.resolves` receives
    // `undefined` and is therefore satisfied by construction -- it asserted nothing whatsoever.
    // The real intent is that the table itself never acts on a row: a row is focusable so the
    // drawer's OWNER (`Seats`) can open from it, but `SeatTable` with no `onSelectSeat` must
    // neither navigate nor change a single thing it renders.
    const page = seatPage({});
    const user = userEvent.setup();

    const { container } = render(<SeatTable page={page} currency="EUR" />);

    const row = screen.getByRole("rowheader", { name: "a.person@example.com" }).closest("tr") as HTMLElement;
    const before = container.innerHTML;
    const hrefBefore = window.location.href;

    await user.click(row);
    row.focus();
    await user.keyboard("{Enter}");

    expect(container.innerHTML).toBe(before);
    expect(window.location.href).toBe(hrefBefore);
    expect(screen.queryByRole("dialog")).toBeNull();
    // And the row is still a plain table row -- it never advertises itself as a control.
    expect(row.getAttribute("role")).toBeNull();
  });
});

describe("SeatTable -- the last-login qualifier", () => {
  it("marks an active seat that last sign-in alone would have called dormant", () => {
    const page = seatPage({
      seats: [seat({ seatId: "s-missed", primaryEmail: "missed@example.com", state: "ACTIVE", lastLoginMisleading: true })],
    });
    render(<SeatTable page={page} currency="EUR" />);

    const row = screen.getByRole("rowheader", { name: "missed@example.com" }).closest("tr")!;
    // The state stays ACTIVE -- the qualifier adds the reason to care, it does not replace
    // the verdict with a second one.
    expect(row).toHaveTextContent(/Active/);
    expect(row).toHaveTextContent(/not signed in recently/i);
  });

  it("leaves every other seat unqualified", () => {
    const page = seatPage({
      seats: [
        seat({ seatId: "s-plain", primaryEmail: "plain@example.com", state: "ACTIVE", lastLoginMisleading: false }),
        seat({ seatId: "s-dormant", primaryEmail: "idle@example.com", state: "DORMANT", lastLoginMisleading: false }),
      ],
    });
    render(<SeatTable page={page} currency="EUR" />);

    expect(document.body.textContent).not.toMatch(/not signed in recently/i);
  });
});

describe("SeatTable -- why, at-risk and never-used (Task 11)", () => {
  it("carries the seat's why text as the status cell's title", () => {
    const theSeat = seat({ why: "Dormant: no activity signal in the last 120 days." });
    const page = seatPage({ seats: [theSeat] });
    render(<SeatTable page={page} currency="EUR" />);

    expect(screen.getByTitle(theSeat.why)).toBeInTheDocument();
  });

  it("shows an at-risk seat's projected date as a qualifier", () => {
    const page = seatPage({
      seats: [seat({ atRisk: { projectedDormantOn: "2026-12-01", beforeRenewal: true } })],
    });
    render(<SeatTable page={page} currency="EUR" />);

    expect(screen.getByText("at risk by 1 Dec")).toBeVisible();
  });

  it("shows a never-used seat's qualifier", () => {
    const page = seatPage({ seats: [seat({ neverUsed: true })] });
    render(<SeatTable page={page} currency="EUR" />);

    expect(screen.getByText("never used")).toBeVisible();
  });

  it("shows a never-signed-in seat's qualifier", () => {
    const page = seatPage({ seats: [seat({ neverSignedIn: true })] });
    render(<SeatTable page={page} currency="EUR" />);

    expect(screen.getByText("never signed in")).toBeVisible();
  });

  it("shows neither qualifier for a plain seat", () => {
    const page = seatPage({ seats: [seat({ atRisk: null, neverUsed: false })] });
    render(<SeatTable page={page} currency="EUR" />);

    expect(screen.queryByText(/at risk by/)).toBeNull();
    expect(screen.queryByText(/never used/)).toBeNull();
  });
});

describe("SeatTable's Propose menu", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));
  afterEach(() => vi.unstubAllGlobals());

  const twoSkus = () =>
    seatPage({
      skuNames: { "1010020020": "Business Standard", "1010470001": "Gemini Business" },
      seats: [seat({ skuIds: ["1010020020", "1010470001"] })],
    });

  async function openMenu() {
    const user = userEvent.setup();
    await user.click(screen.getByRole("button", { name: "Propose for a.person@example.com" }));
    return { user, menu: await screen.findByRole("menu") };
  }

  it("is not there when the agent is off", () => {
    render(<SeatTable page={twoSkus()} currency="EUR" />);
    expect(screen.queryByRole("button", { name: /^Propose/ })).toBeNull();
    expect(screen.queryByRole("columnheader", { name: "Propose" })).toBeNull();
  });

  it("offers no suspension while suspensions are off, and releases still", async () => {
    const user = userEvent.setup();
    renderAt("/people", <SeatTable page={twoSkus()} currency="EUR" agentEnabled />);
    await user.click(screen.getAllByRole("button", { name: /^Propose for / })[0]);
    const menu = await screen.findByRole("menu");
    expect(within(menu).getAllByRole("menuitem").map((item) => item.textContent).join(" ")).toContain("Release");
    expect(within(menu).queryByRole("menuitem", { name: "Suspend account" })).toBeNull();
  });

  it("offers a release per licence the seat holds, and a suspension", async () => {
    renderAt("/people", <SeatTable page={twoSkus()} currency="EUR" agentEnabled suspensionsEnabled />);
    expect(screen.getByRole("columnheader", { name: "Propose" })).toBeInTheDocument();
    const { menu } = await openMenu();
    expect(within(menu).getAllByRole("menuitem").map((i) => i.textContent)).toEqual([
      "Release Business Standard",
      "Release Gemini Business",
      "Suspend account",
    ]);
  });

  it("says so and links to signing in when another admin has connected the domain", async () => {
    vi.mocked(fetch).mockResolvedValue(jsonResponse(409, { reason: "SIGN_IN_AGAIN" }));
    renderAt("/people", <SeatTable page={twoSkus()} currency="EUR" agentEnabled suspensionsEnabled />);
    const { user, menu } = await openMenu();
    await user.click(within(menu).getByRole("menuitem", { name: "Suspend account" }));
    expect(await screen.findByText(/another admin has connected this domain/i)).toBeVisible();
    expect(screen.getByRole("link", { name: "Sign in again" })).toHaveAttribute("href", "/oauth2/authorize");
  });

  it("posts the release it was asked for, and says where the proposal is", async () => {
    vi.mocked(fetch).mockResolvedValue(jsonResponse(201, proposalDto({ id: "p9" })));
    renderAt("/people", <SeatTable page={twoSkus()} currency="EUR" agentEnabled suspensionsEnabled />);
    const { user, menu } = await openMenu();
    await user.click(within(menu).getByRole("menuitem", { name: "Release Gemini Business" }));
    expect(await screen.findByText("Proposed. It's on Home.")).toBeVisible();
    expect(screen.getByRole("link", { name: "Open Home" })).toHaveAttribute("href", "/home?proposal=p9");
    const [url, init] = vi.mocked(fetch).mock.calls[0];
    expect(url).toBe("/api/v1/agent/proposals");
    expect(init?.method).toBe("POST");
    expect(JSON.parse(String(init?.body))).toEqual({ seatId: "seat-1", kind: "RELEASE_LICENCE", skuId: "1010470001" });
  });

  it("posts a suspension without a licence", async () => {
    vi.mocked(fetch).mockResolvedValue(jsonResponse(201, proposalDto({ id: "p9", kind: "SUSPEND_USER" })));
    renderAt("/people", <SeatTable page={twoSkus()} currency="EUR" agentEnabled suspensionsEnabled />);
    const { user, menu } = await openMenu();
    await user.click(within(menu).getByRole("menuitem", { name: "Suspend account" }));
    await screen.findByText("Proposed. It's on Home.");
    expect(JSON.parse(String(vi.mocked(fetch).mock.calls[0][1]?.body))).toEqual({ seatId: "seat-1", kind: "SUSPEND_USER" });
  });

  it.each([
    ["NOT_ELIGIBLE", "Nothing proposed: this seat was active in the last scan, holds an admin role, or isn't idle."],
    ["ALREADY_PROPOSED", "Already proposed. It's on Home."],
    ["NO_SCAN", "Run a scan first."],
  ])("says a %s refusal in plain words", async (reason, text) => {
    vi.mocked(fetch).mockResolvedValue(jsonResponse(409, { reason }));
    renderAt("/people", <SeatTable page={twoSkus()} currency="EUR" agentEnabled suspensionsEnabled />);
    const { user, menu } = await openMenu();
    await user.click(within(menu).getByRole("menuitem", { name: "Suspend account" }));
    expect(await screen.findByText(text)).toBeVisible();
  });

  it("opening the menu does not open the seat's evidence", async () => {
    const onSelectSeat = vi.fn();
    vi.mocked(fetch).mockResolvedValue(jsonResponse(409, { reason: "NOT_ELIGIBLE" }));
    renderAt("/people", <SeatTable page={twoSkus()} currency="EUR" agentEnabled suspensionsEnabled onSelectSeat={onSelectSeat} />);
    const { user, menu } = await openMenu();
    await user.keyboard("{Escape}");
    await waitFor(() => expect(menu).not.toBeInTheDocument());
    screen.getByRole("button", { name: "Propose for a.person@example.com" }).focus();
    await user.keyboard("{Enter}");
    await user.click(within(await screen.findByRole("menu")).getByRole("menuitem", { name: "Suspend account" }));
    await screen.findByText(/Nothing proposed/);
    expect(onSelectSeat).not.toHaveBeenCalled();
  });

  it("offers only a suspension for a seat with no licence", async () => {
    renderAt("/people", <SeatTable page={seatPage({ seats: [seat({ skuIds: [] })] })} currency="EUR" agentEnabled suspensionsEnabled />);
    const { menu } = await openMenu();
    expect(within(menu).getAllByRole("menuitem").map((i) => i.textContent)).toEqual(["Suspend account"]);
  });

  it("offers no empty menu for a seat with no licence while suspensions are off", () => {
    renderAt("/people", <SeatTable page={seatPage({ seats: [seat({ skuIds: [] })] })} currency="EUR" agentEnabled />);
    expect(screen.queryByRole("button", { name: /^Propose for / })).toBeNull();
  });
});
