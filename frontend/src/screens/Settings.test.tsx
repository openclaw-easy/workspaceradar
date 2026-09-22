/**
 * Settings -- plan declaration, per-SKU price overrides, and the CSV export (Task 25 brief).
 * The three tests the brief writes out verbatim are the point:
 *
 *  1. The currency-mismatch test: Batch 2's `TenantSettingsController.updatePrice` returns a
 *     plain 400 when a price override's currency does not match the tenant's own. The UI must
 *     catch that BEFORE sending, not let the admin discover it from a failed request -- so the
 *     assertion is that `fetch` is never called for a mismatched submission, not just that an
 *     error appears afterwards.
 *  2. The plan-consequence test: the annual-plan sentence must be visible as soon as that
 *     option is selected, before the admin has committed anything by clicking Save -- so the
 *     assertion runs before any submit.
 *  3. The no-removal-control test (Rule 8, CLAUDE.md "we read; we do not delete"): paired with
 *     a POSITIVE assertion first (the heading, the CSV link) so the absence assertion means
 *     something -- an absence assertion alone would pass on a screen that rendered nothing at
 *     all (see the Task 25 dispatch note on six previously-shipped tests structurally unable to
 *     fail). Review-round fix: Rule 8 is about MEANING, not the three literal words
 *     `remove|delete|reclaim` -- a real UI reaches for "release", "revoke", "suspend",
 *     "unassign" or "free up" long before "reclaim", so the guard's regex covers all of them,
 *     the same lesson as this project's own log-leak guard that watched INFO while the leak
 *     happened at DEBUG.
 *
 * The remaining tests cover the edge cases the brief calls out by name: a failing PUT, an
 * unchanged plan re-submitted, the renewal-date requirement flipping between
 * `ANNUAL_COMMITMENT` and `FLEXIBLE`, and (review-round fix) that a saved renewal date is never
 * shadowed by a stale echo of the value the admin just replaced.
 */
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import Settings from "./Settings";
import type { SessionDto } from "../api/types";

function emptyResponse(status: number): Response {
  return new Response(null, { status });
}

function session(overrides: Partial<SessionDto> = {}): SessionDto {
  return {
    tenantId: "tenant-1",
    adminEmail: "admin@example.com",
    primaryDomain: "example.com",
    currency: "EUR",
    planType: "FLEXIBLE",
    renewalDate: null,
    ...overrides,
  };
}

function putCalls() {
  return vi.mocked(fetch).mock.calls.filter((call) => call[1]?.method === "PUT");
}

describe("Settings", () => {
  beforeEach(() => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(emptyResponse(204)));
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("shows the currency it expects and rejects a mismatch before sending", async () => {
    render(<Settings session={session({ currency: "EUR" })} jobId="job-1" />);
    const user = userEvent.setup();

    // The tenant bills in EUR; the admin picks USD for the override.
    await user.type(screen.getByLabelText(/sku id/i), "1010020020");
    await user.type(screen.getByLabelText(/monthly price/i), "12.34");
    await user.selectOptions(screen.getByLabelText(/^currency$/i), "USD");
    await user.click(screen.getByRole("button", { name: /save price/i }));

    expect(await screen.findByRole("alert")).toHaveTextContent(/eur/i);
    expect(putCalls()).toHaveLength(0);
  });

  it("rejects an empty SKU id before sending, rather than PUTting to an empty-id URL", async () => {
    render(<Settings session={session({ currency: "EUR" })} jobId="job-1" />);
    const user = userEvent.setup();

    await user.type(screen.getByLabelText(/monthly price/i), "12.34");
    await user.click(screen.getByRole("button", { name: /save price/i }));

    expect(await screen.findByRole("alert")).toHaveTextContent(/enter the sku id/i);
    expect(putCalls()).toHaveLength(0);
  });

  it("rejects a price that doesn't parse as money, before sending", async () => {
    render(<Settings session={session({ currency: "EUR" })} jobId="job-1" />);
    const user = userEvent.setup();

    await user.type(screen.getByLabelText(/sku id/i), "1010020020");
    await user.type(screen.getByLabelText(/monthly price/i), "twelve euros");
    await user.click(screen.getByRole("button", { name: /save price/i }));

    expect(await screen.findByRole("alert")).toHaveTextContent(/enter a monthly price/i);
    expect(putCalls()).toHaveLength(0);
  });

  /**
   * The happy path `handleSavePrice` itself: a real SKU id, a price that parses cleanly, and a
   * currency that matches the tenant's own. Asserts the exact PUT this screen's whole reason
   * for existing depends on -- integer minor units, never a float, at the URL
   * `TenantSettingsController.updatePrice` actually serves (`ExportController`'s sibling
   * endpoint), plus the "Saved." confirmation this screen owes the admin afterwards.
   */
  it("saves a valid price override as integer minor units to the real endpoint", async () => {
    render(<Settings session={session({ currency: "EUR" })} jobId="job-1" />);
    const user = userEvent.setup();

    await user.type(screen.getByLabelText(/sku id/i), "1010020020");
    await user.type(screen.getByLabelText(/monthly price/i), "12.34");
    await user.click(screen.getByRole("button", { name: /save price/i }));

    expect(await screen.findByText("Saved.")).toBeVisible();
    expect(putCalls()).toHaveLength(1);
    const [url, init] = putCalls()[0];
    expect(url).toBe("/api/v1/tenant/prices/1010020020");
    const body = JSON.parse(init!.body as string);
    expect(body).toEqual({ monthlyPriceMinor: 1234, currency: "EUR" });
  });

  it("explains what declaring a plan changes, before they declare it", async () => {
    render(<Settings session={session({ planType: "FLEXIBLE" })} jobId="job-1" />);
    const user = userEvent.setup();

    expect(
      screen.queryByText(/we'll show what you can release at renewal instead of this month/i),
    ).toBeNull();

    await user.click(screen.getByRole("radio", { name: /annual or multi-year commitment/i }));

    expect(
      screen.getByText(/we'll show what you can release at renewal instead of this month/i),
    ).toBeVisible();
    // Nothing has been committed yet -- the sentence appears before Save is ever clicked.
    expect(putCalls()).toHaveLength(0);
  });

  it("offers the export without implying anything is removed", () => {
    render(<Settings session={session()} jobId="job-1" />);

    // Positive assertion first, pinning that the screen actually rendered its structure --
    // an absence assertion alone would also pass on a blank screen.
    expect(screen.getByRole("heading", { name: /settings/i })).toBeVisible();
    const link = screen.getByRole("link", { name: /download.*csv/i });
    expect(link).toBeVisible();
    expect(link).toHaveAttribute("href", "/api/v1/scans/job-1/seats.csv");

    // Widened past the three literal words the brief's own snippet used -- Rule 8 is about
    // meaning, and a real UI reaches for "release", "revoke", "suspend", "unassign" or "free
    // up" long before "reclaim". None of these appear as a button's accessible name anywhere
    // on this screen: the plan-consequence copy uses "release" in a sentence, but never as a
    // control's name.
    expect(
      screen.queryByRole("button", {
        name: /remove|delete|reclaim|release|revoke|suspend|unassign|free up/i,
      }),
    ).toBeNull();
  });

  it("shows an alert when a plan save fails, and does not claim success", async () => {
    vi.mocked(fetch).mockResolvedValue(emptyResponse(500));
    render(<Settings session={session({ planType: "FLEXIBLE" })} jobId="job-1" />);
    const user = userEvent.setup();

    await user.click(screen.getByRole("button", { name: /save plan/i }));

    expect(await screen.findByRole("alert")).toHaveTextContent(/couldn't save/i);
    expect(screen.queryByText(/^saved\.?$/i)).toBeNull();
  });

  it("re-submits an unchanged plan without treating it as an error", async () => {
    render(<Settings session={session({ planType: "FLEXIBLE", renewalDate: null })} jobId="job-1" />);
    const user = userEvent.setup();

    await user.click(screen.getByRole("button", { name: /save plan/i }));

    await waitFor(() => expect(putCalls()).toHaveLength(1));
    expect(putCalls()[0]?.[0]).toBe("/api/v1/tenant/plan");
    expect(screen.getByText(/^saved\.?$/i)).toBeVisible();
  });

  it("requires a renewal date under an annual commitment plan, but not under a flexible one", async () => {
    render(<Settings session={session({ planType: "FLEXIBLE" })} jobId="job-1" />);
    const user = userEvent.setup();

    // Flexible: no renewal date needed, the save goes through.
    await user.click(screen.getByRole("button", { name: /save plan/i }));
    await waitFor(() => expect(putCalls()).toHaveLength(1));

    // Switch to annual with no renewal date entered -- must be blocked client-side.
    await user.click(screen.getByRole("radio", { name: /annual or multi-year commitment/i }));
    await user.click(screen.getByRole("button", { name: /save plan/i }));

    expect(await screen.findByRole("alert")).toHaveTextContent(/renewal date/i);
    expect(putCalls()).toHaveLength(1); // unchanged -- the second click never reached fetch
  });

  it("never shows the old renewal date once a new one has been saved", async () => {
    // Review-round regression test. Reproduces the bug in the shape it actually takes: the
    // initial session must already carry a DECLARED renewal date (every other test in this
    // file starts from `renewalDate: null`, which never exercises this at all -- the bug lived
    // in a paragraph that only rendered when a date was already declared).
    render(
      <Settings
        session={session({ planType: "ANNUAL_COMMITMENT", renewalDate: "2026-01-01" })}
        jobId="job-1"
      />,
    );
    const user = userEvent.setup();

    const dateInput = screen.getByLabelText(/renewal date/i) as HTMLInputElement;
    expect(dateInput.value).toBe("2026-01-01");

    // `userEvent.type` does not reliably drive a native <input type="date">; fireEvent.change
    // is the standard Testing Library way to set one.
    fireEvent.change(dateInput, { target: { value: "2027-06-30" } });
    await user.click(screen.getByRole("button", { name: /save plan/i }));

    await waitFor(() => expect(putCalls()).toHaveLength(1));
    expect(screen.getByText(/^saved\.?$/i)).toBeVisible();

    // The old date -- "1 January 2026" is what `formatLongDate("2026-01-01")` renders -- must
    // not appear anywhere once the new one has been saved. The buggy version read straight off
    // the initial `session` prop, so "Saved." rendered in the very same paint as a sentence
    // still naming the date the admin had just replaced.
    expect(screen.queryByText(/1 january 2026/i)).toBeNull();
    expect(dateInput.value).toBe("2027-06-30");
  });

  it("shows current provenance and what a price override becomes", () => {
    render(<Settings session={session()} jobId="job-1" />);

    const current = screen.getByText(/we estimate a sku's price from google's published list price/i);
    expect(current).toHaveAttribute("title", expect.stringMatching(/list price/i));
    expect(current).toHaveAttribute("aria-description", expect.stringMatching(/list price/i));
    expect(screen.getByText(/admin-declared/i)).toBeVisible();
  });
});
