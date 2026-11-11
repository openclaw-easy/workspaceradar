/**
 * Settings -- plan declaration, per-SKU price overrides, and the CSV export (Task 25 brief).
 * The three tests the brief writes out verbatim are the point:
 *
 *  1. The currency test. It used to be a mismatch test: the override form had its own currency
 *     control, and a mismatch with the tenant's was caught before sending. Since 2026-09-30 the
 *     admin declares the billing currency itself, and an override is always sent in it, so the
 *     test now pins that there is no second currency control to get wrong.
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
import { fireEvent, render, screen, waitFor } from "../test/render";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import Settings from "./Settings";
import { DELETE_CONTROL_LABEL } from "./DisconnectSection";
import type { SessionDto } from "../api/types";
import { billingDto, WithBilling } from "../test/billing";
import { renderAt } from "../test/router";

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
    agentEnabled: false,
    suspensionsEnabled: false,
    agentName: null,
    ...overrides,
  };
}

/** Every interactive role a removal control could plausibly wear. Rule 8 is about MEANING: it
 *  does not care whether the thing that offers to remove a licence is a button, a link, a menu
 *  item or a checkbox. */
const INTERACTIVE_ROLES = [
  "button",
  "link",
  "menuitem",
  "menuitemcheckbox",
  "checkbox",
  "radio",
  "switch",
  "tab",
  "option",
] as const;

/** The vocabulary a real UI reaches for long before "reclaim". */
const REMOVAL_WORDS =
  /remove|delete|reclaim|release|revoke|suspend|unassign|free up|deprovision|offboard|cancel|archive|purge|terminate/i;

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

  it("declares the invoice currency and hands the new currency up to the app", async () => {
    const onSessionChange = vi.fn();
    render(<Settings session={session({ currency: "EUR" })} jobId="job-1" onSessionChange={onSessionChange} />);
    const user = userEvent.setup();

    // Nothing to save until the admin picks a different currency.
    expect(screen.getByRole("button", { name: /save currency/i })).toBeDisabled();
    await user.selectOptions(screen.getByLabelText(/invoice currency/i), "USD");
    await user.click(screen.getByRole("button", { name: /save currency/i }));

    expect(await screen.findByText("Saved.")).toBeVisible();
    const [url, init] = putCalls()[0];
    expect(url).toBe("/api/v1/tenant/currency");
    expect(JSON.parse(init!.body as string)).toEqual({ currency: "USD" });
    expect(onSessionChange).toHaveBeenCalledWith(expect.objectContaining({ currency: "USD" }));
  });

  it("says a running scan blocks the currency change, rather than 'try again'", async () => {
    // A fresh Response per call: a body can only be read once, and the licence list reads one too.
    vi.mocked(fetch).mockImplementation(async () =>
      new Response(JSON.stringify({ jobId: "job-1", status: "ROSTER_READY", errorCode: "SCAN_IN_PROGRESS" }), {
        status: 409,
        headers: { "Content-Type": "application/json" },
      }),
    );
    render(<Settings session={session({ currency: "EUR" })} jobId="job-1" />);
    const user = userEvent.setup();

    await user.selectOptions(screen.getByLabelText(/invoice currency/i), "GBP");
    await user.click(screen.getByRole("button", { name: /save currency/i }));

    expect(await screen.findByText(/a scan is running/i)).toBeVisible();
  });

  /** Audit: an expired session read as "try again", which never works. */
  it("tells the admin to sign in again when their session has ended, on any save", async () => {
    vi.mocked(fetch).mockResolvedValue(emptyResponse(401));
    render(<Settings session={session()} jobId="job-1" />);
    const user = userEvent.setup();

    await user.click(screen.getByRole("button", { name: /save plan/i }));

    expect(await screen.findByText(/your session has ended/i)).toBeVisible();
    expect(screen.queryByText(/try again/i)).toBeNull();
  });

  it("prices an override in the declared currency, with no currency control of its own to get wrong", async () => {
    render(<Settings session={session({ currency: "GBP" })} jobId="job-1" />);
    const user = userEvent.setup();

    expect(screen.getByLabelText(/monthly price you actually pay, in gbp/i)).toBeVisible();
    expect(screen.queryByLabelText(/^currency$/i)).toBeNull();
    await user.type(screen.getByLabelText(/sku id/i), "1010020020");
    await user.type(screen.getByLabelText(/monthly price/i), "9.50");
    await user.click(screen.getByRole("button", { name: /save price/i }));

    await screen.findByText("Saved.");
    expect(JSON.parse(putCalls()[0][1]!.body as string)).toEqual({ monthlyPriceMinor: 950, currency: "GBP" });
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

  it("withdraws a declared price for the SKU entered, returning it to the list price", async () => {
    // B20: a declared rate could be changed but never taken back.
    render(<Settings session={session({ currency: "EUR" })} jobId="job-1" />);
    const user = userEvent.setup();

    await user.type(screen.getByLabelText(/sku id/i), "1010020020");
    await user.click(screen.getByRole("button", { name: "Use the list price" }));

    expect(await screen.findByText("Saved.")).toBeVisible();
    const deletes = vi.mocked(fetch).mock.calls.filter((call) => call[1]?.method === "DELETE");
    expect(deletes.map((call) => call[0])).toEqual(["/api/v1/tenant/prices/1010020020"]);
  });

  it("tells its caller about every save that reprices the scan, and only those", async () => {
    // A currency change and a price override (declared or withdrawn) reprice the kept scans
    // server-side; App re-reads the scan on this signal. A plan save changes no stored figure.
    const onRepriced = vi.fn();
    render(<Settings session={session({ currency: "EUR" })} jobId="job-1" onRepriced={onRepriced} />);
    const user = userEvent.setup();

    await user.click(screen.getByRole("button", { name: /save plan/i }));
    await screen.findByText("Saved.");
    expect(onRepriced).not.toHaveBeenCalled();

    await user.selectOptions(screen.getByLabelText(/invoice currency/i), "USD");
    await user.click(screen.getByRole("button", { name: /save currency/i }));
    await waitFor(() => expect(onRepriced).toHaveBeenCalledTimes(1));

    await user.type(screen.getByLabelText(/sku id/i), "1010020020");
    await user.type(screen.getByLabelText(/monthly price/i), "9.50");
    await user.click(screen.getByRole("button", { name: /save price/i }));
    await waitFor(() => expect(onRepriced).toHaveBeenCalledTimes(2));

    await user.click(screen.getByRole("button", { name: "Use the list price" }));
    await waitFor(() => expect(onRepriced).toHaveBeenCalledTimes(3));
  });

  it("does not report a repricing for a save the server refused", async () => {
    vi.mocked(fetch).mockResolvedValue(emptyResponse(500));
    const onRepriced = vi.fn();
    render(<Settings session={session({ currency: "EUR" })} jobId="job-1" onRepriced={onRepriced} />);
    const user = userEvent.setup();

    await user.selectOptions(screen.getByLabelText(/invoice currency/i), "USD");
    await user.click(screen.getByRole("button", { name: /save currency/i }));

    expect(await screen.findByText(/couldn't save that/i)).toBeVisible();
    expect(onRepriced).not.toHaveBeenCalled();
  });

  it("says an unknown SKU id is not one of the domain's licences, rather than 'try again'", async () => {
    // TenantSettingsController answers an SKU it has no price for and no seat holds with a 400.
    // Retrying the same id can never work, so "Try again" was the wrong advice.
    // A fresh Response per call: a body can only be read once, and the licence list reads one too.
    vi.mocked(fetch).mockImplementation(async () =>
      new Response(JSON.stringify({ error: "SKU 999 is not on the price list and no seat in this domain holds it" }), {
        status: 400,
        headers: { "Content-Type": "application/json" },
      }),
    );
    render(<Settings session={session({ currency: "EUR" })} jobId="job-1" />);
    const user = userEvent.setup();

    await user.type(screen.getByLabelText(/sku id/i), "999");
    await user.type(screen.getByLabelText(/monthly price/i), "9.50");
    await user.click(screen.getByRole("button", { name: /save price/i }));

    expect(await screen.findByRole("alert")).toHaveTextContent(
      "That SKU id isn't one of your domain's licences. Copy it from the licence list above or your CSV export.",
    );
    expect(screen.queryByText(/try again/i)).toBeNull();
  });

  it("'Set rate' on a listed licence fills the form with its SKU and current rate, ready to type", async () => {
    vi.mocked(fetch).mockImplementation(async (input) => {
      const url = typeof input === "string" ? input : input.toString();
      if (url === "/api/v1/tenant/prices") {
        return new Response(
          JSON.stringify({
            currency: "EUR",
            skus: [
              { skuId: "1010020025", skuName: "Google Workspace Business Plus", seatCount: 7, listPrice: { minorUnits: 2110, currency: "EUR" }, declaredPrice: { minorUnits: 123456, currency: "EUR" } },
            ],
          }),
          { status: 200, headers: { "Content-Type": "application/json" } },
        );
      }
      return new Response(null, { status: 204 });
    });
    render(<Settings session={session({ currency: "EUR" })} jobId="job-1" />);
    const user = userEvent.setup();

    await user.click(await screen.findByRole("button", { name: "Set your rate for Business Plus" }));

    expect(screen.getByLabelText(/sku id/i)).toHaveValue("1010020025");
    // Grouping commas dropped, so the value parses back exactly.
    expect(screen.getByLabelText(/monthly price/i)).toHaveValue("1234.56");
    expect(screen.getByLabelText(/monthly price/i)).toHaveFocus();
    // Still nothing removal-worded among the new controls (Rule 8).
    expect(screen.queryAllByRole("button", { name: REMOVAL_WORDS })).toEqual([]);
  });

  it("rejects a price above the server's per-seat maximum before sending, so a 400 can only mean the SKU", async () => {
    render(<Settings session={session({ currency: "EUR" })} jobId="job-1" />);
    const user = userEvent.setup();

    await user.type(screen.getByLabelText(/sku id/i), "1010020020");
    await user.type(screen.getByLabelText(/monthly price/i), "10000.01");
    await user.click(screen.getByRole("button", { name: /save price/i }));

    expect(await screen.findByRole("alert")).toHaveTextContent(/10,000\.00 or less/);
    expect(putCalls()).toHaveLength(0);
  });

  it("asks for the SKU before withdrawing a price, rather than calling an empty-id URL", async () => {
    render(<Settings session={session()} jobId="job-1" />);
    const user = userEvent.setup();
    await user.click(screen.getByRole("button", { name: "Use the list price" }));
    expect(screen.getByText(/enter the sku id/i)).toBeVisible();
    expect(vi.mocked(fetch).mock.calls.filter((call) => call[1]?.method === "DELETE")).toHaveLength(0);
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

    // Final whole-branch review, important 5: this guard used to watch `role="button"` ONLY,
    // while the one export-shaped control on this very screen is a LINK -- a
    // "Release these seats" anchor here would have sailed straight through it. That is the
    // same shape as this project's log-leak guard, which watched INFO while the leak happened
    // at DEBUG. Every interactive role is now checked, not just one.
    for (const role of INTERACTIVE_ROLES) {
      expect(screen.queryAllByRole(role, { name: REMOVAL_WORDS })).toEqual([]);
    }

    // The positive half, which is what makes the absence above mean something: this is the
    // EXACT set of named controls this screen is allowed to have. A new control of any kind --
    // including one whose name uses a word the regex above has never heard of -- fails here.
    const named = [...screen.queryAllByRole("button"), ...screen.queryAllByRole("link")]
      .map((element) => element.textContent?.trim())
      .sort();
    // 2026-09-24: "Disconnect this domain…" joined this set deliberately. It opens an
    // explanation and deletes nothing, and it carries none of REMOVAL_WORDS. The one control
    // that does delete (our copy of the data, never anything in Workspace) appears only inside
    // that explanation and is pinned separately below as the single exception.
    // 2026-09-27 (audit B20): "Use the list price" withdraws a rate the admin declared to us.
    // 2026-09-30: "Save currency" declares the invoice currency, a fact about the admin's own bill.
    expect(named).toEqual([
      "Disconnect this domain…",
      "Download seats as CSV",
      "Save currency",
      "Save plan",
      "Save price",
      "Use the list price",
    ]);
  });

  it("the only removal-worded control anywhere on the screen is the exact data-deletion button", async () => {
    // Rule 8 is about the customer's Workspace. Deleting OUR copy of their data is a different
    // act -- and one a customer is entitled to ask for -- but in a licence tool an unexplained
    // "delete" is the ambiguity Rule 8 exists to prevent. So the exception is as narrow as it can
    // be: one exact label, reachable only after the explanation, which must say nothing in
    // Workspace changes. Any OTHER removal-worded control, or a second one, still fails here.
    const user = userEvent.setup();
    render(<Settings session={session()} jobId="job-1" />);
    await user.click(screen.getByRole("button", { name: /disconnect this domain/i }));

    const removalWorded = INTERACTIVE_ROLES.flatMap((role) => screen.queryAllByRole(role, { name: REMOVAL_WORDS }));
    expect(removalWorded.map((el) => el.textContent?.trim())).toEqual([DELETE_CONTROL_LABEL]);
    expect(screen.getByText(/no user, licence or file is removed or altered/i)).toBeVisible();
  });

  it("withholds the export, with a reason, when the scan it belongs to failed", () => {
    // Final whole-branch review, important 6. `ExportController.seatsCsv` throws
    // `ScanFailedException` (409) on a FAILED job, so the always-live link navigated the
    // browser straight to a raw JSON error body.
    render(<Settings session={session()} jobId="job-1" scanStatus="FAILED" />);

    expect(screen.queryByRole("link", { name: /download.*csv/i })).toBeNull();
    expect(screen.getByText(/didn't finish/i)).toBeVisible();
    expect(screen.getByText(/no seat list to export/i)).toBeVisible();
    // And no removal-shaped control crept into the replacement copy either.
    for (const role of INTERACTIVE_ROLES) {
      expect(screen.queryAllByRole(role, { name: REMOVAL_WORDS })).toEqual([]);
    }
  });

  it("still offers the export on a PARTIAL scan, which exports fine", () => {
    // A PARTIAL job is not a failed one: the CSV's own `# status=...` comment line carries the
    // qualifier out of the app with it, so withholding the export here would be withholding
    // real evidence.
    render(<Settings session={session()} jobId="job-1" scanStatus="PARTIAL" />);

    expect(screen.getByRole("link", { name: /download.*csv/i })).toHaveAttribute(
      "href",
      "/api/v1/scans/job-1/seats.csv",
    );
  });

  it("shows an alert when a plan save fails, and does not claim success", async () => {
    vi.mocked(fetch).mockResolvedValue(emptyResponse(500));
    render(<Settings session={session({ planType: "FLEXIBLE" })} jobId="job-1" />);
    const user = userEvent.setup();

    await user.click(screen.getByRole("button", { name: /save plan/i }));

    expect(await screen.findByRole("alert")).toHaveTextContent(/couldn't save/i);
    expect(screen.queryByText(/^saved\.?$/i)).toBeNull();
  });

  it("recovers from a network failure on save: an alert, and the Save buttons usable again", async () => {
    // A rejected `fetch` (offline, DNS, CORS) used to escape `fetchJson` and leave both forms
    // stuck on "saving", with their Save buttons disabled until a reload.
    vi.mocked(fetch).mockRejectedValue(new TypeError("Failed to fetch"));
    render(<Settings session={session({ planType: "FLEXIBLE" })} jobId="job-1" />);
    const user = userEvent.setup();

    await user.click(screen.getByRole("button", { name: /save plan/i }));
    expect(await screen.findByRole("alert")).toHaveTextContent(/couldn't save/i);
    expect(screen.getByRole("button", { name: /save plan/i })).toBeEnabled();

    await user.type(screen.getByLabelText(/sku id/i), "1010020020");
    await user.type(screen.getByLabelText(/monthly price/i), "12.34");
    await user.click(screen.getByRole("button", { name: /save price/i }));
    await waitFor(() => expect(screen.getAllByRole("alert")).toHaveLength(2));
    expect(screen.getByRole("button", { name: /save price/i })).toBeEnabled();
  });

  it("hands the saved plan up to its caller, and only once the server accepted it", async () => {
    const onSessionChange = vi.fn();
    render(
      <Settings session={session({ planType: "FLEXIBLE" })} jobId="job-1" onSessionChange={onSessionChange} />,
    );
    const user = userEvent.setup();

    vi.mocked(fetch).mockResolvedValueOnce(emptyResponse(500));
    await user.click(screen.getByRole("button", { name: /save plan/i }));
    await screen.findByRole("alert");
    expect(onSessionChange).not.toHaveBeenCalled();

    await user.click(screen.getByRole("radio", { name: /annual or multi-year commitment/i }));
    fireEvent.change(screen.getByLabelText(/renewal date/i), { target: { value: "2027-03-01" } });
    await user.click(screen.getByRole("button", { name: /save plan/i }));

    await waitFor(() => expect(onSessionChange).toHaveBeenCalledTimes(1));
    expect(onSessionChange).toHaveBeenCalledWith(
      session({ planType: "ANNUAL_COMMITMENT", renewalDate: "2027-03-01" }),
    );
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

    // The load-bearing assertion: the form's date input -- now the single source of truth for
    // "what is currently declared" -- holds the new date, not the replaced one. The companion
    // absence assertion (`queryByText(/1 january 2026/i)`) was dropped in the final
    // whole-branch review: `Settings.tsx` no longer imports `formatLongDate` at all, so no code
    // path could produce that string and the assertion could not fail.
    expect(dateInput.value).toBe("2027-06-30");
    expect(dateInput.value).not.toBe("2026-01-01");
  });

  it("shows current provenance and what a price override becomes", () => {
    render(<Settings session={session()} jobId="job-1" />);

    const current = screen.getByText(/we estimate a sku's price from google's published list price/i);
    expect(current).toHaveAttribute("title", expect.stringMatching(/list price/i));
    expect(current).toHaveAttribute("aria-description", expect.stringMatching(/list price/i));
    expect(screen.getByText(/admin-declared/i)).toBeVisible();
  });
  it("shows the WorkspaceRadar plan first when billing is on", () => {
    render(
      <WithBilling billing={billingDto()}>
        <Settings session={session()} jobId="job-1" />
      </WithBilling>,
    );
    const headings = screen.getAllByRole("heading", { level: 2 }).map((h) => h.textContent);
    expect(headings[0]).toBe("Your WorkspaceRadar plan");
    expect(screen.getByRole("button", { name: "Upgrade" })).toBeVisible();
  });

  it("shows the agent's settings when the agent is on, and asks nothing of it when it is off", async () => {
    vi.mocked(fetch).mockImplementation(async (input) => {
      const url = String(input);
      if (url === "/api/v1/agent/settings") {
        return new Response(JSON.stringify({ timeZone: "Europe/Berlin", namesInEmail: false, agentName: "Radar", actionsEnabled: false, canSuspend: false }), { status: 200 });
      }
      if (url === "/api/v1/agent/routines" || url === "/api/v1/agent/preferences") return new Response("[]", { status: 200 });
      return emptyResponse(204);
    });
    const { unmount } = render(<Settings session={session({ agentEnabled: false })} jobId="job-1" />);
    expect(screen.queryByRole("heading", { name: "What your agent emails you" })).toBeNull();
    expect(vi.mocked(fetch).mock.calls.some(([u]) => String(u).startsWith("/api/v1/agent"))).toBe(false);
    unmount();

    // The agent's settings read the address (the permission screen's return trip), so they need a router.
    renderAt("/settings", <Settings session={session({ agentEnabled: true, agentName: "Radar" })} jobId="job-1" />);
    expect(await screen.findByRole("heading", { name: "What your agent emails you" })).toBeVisible();
    expect(screen.getByRole("heading", { name: "Names in emails" })).toBeVisible();
    expect(screen.getByRole("heading", { name: "Time zone" })).toBeVisible();
    expect(screen.getByRole("heading", { name: "What I've been told" })).toBeVisible();
  });

  it("locks the seat CSV for a free domain", () => {
    render(
      <WithBilling billing={billingDto()}>
        <Settings session={session()} jobId="job-1" scanStatus="COMPLETE" />
      </WithBilling>,
    );
    expect(screen.queryByRole("link", { name: /download seats as csv/i })).toBeNull();
    expect(screen.getByRole("button", { name: "Download seats as CSV, part of WorkspaceRadar Paid" })).toBeVisible();
  });

  it.each([
    ["no billing state", null],
    ["billing switched off", billingDto({ enabled: false })],
  ])("keeps the seat CSV a plain download with %s", (_name, billing) => {
    render(
      <WithBilling billing={billing}>
        <Settings session={session()} jobId="job-1" scanStatus="COMPLETE" />
      </WithBilling>,
    );
    expect(screen.getByRole("link", { name: /download seats as csv/i })).toBeVisible();
  });
});
