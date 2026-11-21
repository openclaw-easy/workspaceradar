/**
 * ActionsTab: every change the agent made, with Google's own words one click away.
 */
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { ActionDto } from "../api/types";
import { actionDto, proposalDto } from "../test/agent";
import { jsonResponse } from "../test/billing";
import { renderAt } from "../test/router";
import { screen, waitFor, within } from "../test/render";
import ActionsTab from "./ActionsTab";

const LIST = "/api/v1/agent/actions?page=0&size=50";

function renderTab() {
  return renderAt("/activity?tab=actions", <ActionsTab pollMs={1} />);
}

const failed = actionDto({ id: "a2", outcome: "FAILED", reason: "HTTP_403", undoable: false, primaryEmail: "sam@example.com", approvedBy: "boss@example.com" });
const undo = actionDto({ id: "a3", kind: "REASSIGN_LICENCE", monthlyMinor: null, currency: null, undoable: false, undoOfActionId: "a1" });

type Routes = Record<string, () => Response>;
function serve(routes: Routes) {
  vi.mocked(fetch).mockImplementation(async (input) => {
    const hit = routes[String(input)];
    return hit ? hit() : new Response(null, { status: 404 });
  });
}

describe("ActionsTab", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));
  afterEach(() => vi.unstubAllGlobals());

  it("lists what was done, to whom, how it ended, who approved it and when", async () => {
    serve({ [LIST]: () => jsonResponse(200, [actionDto(), failed, undo]) });
    renderTab();
    const rows = (await screen.findAllByRole("row")).slice(1);
    expect(rows).toHaveLength(3);
    expect(within(rows[0]).getByText("Released the Business Standard licence")).toBeVisible();
    // Twice in the DOM: its own column, and the What cell for a phone; the width decides which shows.
    expect(within(rows[0]).getAllByText("alex@example.com")).toHaveLength(2);
    expect(within(rows[0]).getByText("Done")).toBeVisible();
    expect(within(rows[0]).getByText("admin@example.com")).toBeVisible();
    expect(within(rows[0]).getByText("30 Oct, 09:00 UTC")).toBeVisible();
    // A failed release is named, never told as "Released" (Rule 8), in the row and in its Details label.
    expect(within(rows[1]).getByText("Release of the Business Standard licence")).toBeVisible();
    expect(within(rows[1]).getByRole("button", { name: "Details: Release of the Business Standard licence, sam@example.com" })).toBeVisible();
    expect(within(rows[1]).getByText("Failed")).toBeVisible();
    expect(within(rows[1]).getByText("Google refused: permission denied. Nothing changed.")).toBeVisible();
    expect(within(rows[1]).getByText("boss@example.com")).toBeVisible();
    // An undo carries no figure and offers no undo of its own.
    expect(within(rows[2]).getByText("Re-assigned the Business Standard licence (undo)")).toBeVisible();
    expect(rows[2]).not.toHaveTextContent("0.00");
    expect(within(rows[2]).queryByRole("button", { name: /^Undo/ })).toBeNull();
  });

  it("on a phone the row still says whose account it is, and its buttons stack rather than run off the edge", async () => {
    serve({ [LIST]: () => jsonResponse(200, [actionDto()]) });
    renderTab();
    const row = (await screen.findAllByRole("row"))[1];
    const cells = within(row).getAllByRole("cell");
    // The Account column goes below md, so the What cell carries the address there, and only there.
    expect(within(cells[0]).getByText("alex@example.com")).toBeInTheDocument();
    const buttons = within(row).getByRole("button", { name: /^Details/ }).parentElement as HTMLElement;
    expect(getComputedStyle(buttons).display).toBe("flex");
    // The hidden "Open" header is absolutely positioned: it must be placed inside the table's own scroll box, not the page's.
    expect(getComputedStyle(row.closest(".MuiTableContainer-root") as HTMLElement).position).toBe("relative");
  });

  it("says what shows up here when nothing has been done, with no CSV to download", async () => {
    serve({ [LIST]: () => jsonResponse(200, []) });
    renderTab();
    expect(await screen.findByText("Nothing done yet. When you approve a proposal, what I did and what Google answered show up here.")).toBeVisible();
    expect(screen.queryByRole("link", { name: /CSV/ })).toBeNull();
  });

  it("offers the whole log as a CSV file: a plain download link, shown with the rows (spec 2026-11-20 §5)", async () => {
    serve({ [LIST]: () => jsonResponse(200, [actionDto()]) });
    renderTab();
    const link = await screen.findByRole("link", { name: "Download CSV of the whole action log" });
    expect(link).toHaveTextContent("Download CSV");
    expect(link).toHaveAttribute("href", "/api/v1/agent/actions.csv");
    expect(link).toHaveAttribute("download");
    // A link, not a fetch: nothing was asked of the CSV endpoint by drawing the tab.
    expect(vi.mocked(fetch).mock.calls.map((c) => String(c[0]))).not.toContain("/api/v1/agent/actions.csv");
  });

  it("offers a retry when the actions did not load", async () => {
    serve({ [LIST]: () => new Response(null, { status: 500 }) });
    renderTab();
    expect(await screen.findByText("Actions didn't load.")).toBeVisible();
    serve({ [LIST]: () => jsonResponse(200, [actionDto()]) });
    await userEvent.click(screen.getByRole("button", { name: "Retry" }));
    expect(await screen.findByText("Released the Business Standard licence")).toBeVisible();
  });

  it("loads older actions when there are more than one page", async () => {
    const page = Array.from({ length: 50 }, (_, i) => actionDto({ id: `n${i}`, proposalId: `p${i}`, undoable: false }));
    serve({
      [LIST]: () => jsonResponse(200, page),
      "/api/v1/agent/actions?page=1&size=50": () => jsonResponse(200, [actionDto({ id: "old", skuName: "Business Plus", undoable: false })]),
    });
    renderTab();
    await userEvent.click(await screen.findByRole("button", { name: "Show older actions" }));
    expect(await screen.findByText("Released the Business Plus licence")).toBeVisible();
    expect(screen.getAllByRole("row")).toHaveLength(52);
    expect(screen.queryByRole("button", { name: "Show older actions" })).toBeNull();
  });

  it("says when older actions did not load, and asks for the same page again rather than skipping it", async () => {
    const page = Array.from({ length: 50 }, (_, i) => actionDto({ id: `n${i}`, proposalId: `p${i}`, undoable: false }));
    let older = () => new Response(null, { status: 500 });
    serve({
      [LIST]: () => jsonResponse(200, page),
      "/api/v1/agent/actions?page=1&size=50": () => older(),
      "/api/v1/agent/actions?page=2&size=50": () => jsonResponse(200, [actionDto({ id: "skipped", skuName: "Enterprise", undoable: false })]),
    });
    renderTab();
    await userEvent.click(await screen.findByRole("button", { name: "Show older actions" }));
    expect(await screen.findByText("Older actions didn't load. Try again.")).toBeVisible();
    expect(screen.getAllByRole("row")).toHaveLength(51);
    const more = screen.getByRole("button", { name: "Show older actions" });
    await waitFor(() => expect(more).toBeEnabled());

    older = () => jsonResponse(200, [actionDto({ id: "old", skuName: "Business Plus", undoable: false })]);
    await userEvent.click(more);
    expect(await screen.findByText("Released the Business Plus licence")).toBeVisible();
    expect(screen.queryByText("Older actions didn't load. Try again.")).toBeNull();
    expect(screen.getAllByRole("row")).toHaveLength(52);
    const asked = vi.mocked(fetch).mock.calls.map(([u]) => String(u));
    expect(asked.filter((u) => u.includes("page=1&"))).toHaveLength(2);
    expect(asked.some((u) => u.includes("page=2&"))).toBe(false);
  });

  describe("Details", () => {
    const detailed = actionDto({
      precheck: { endpoint: "https://licensing.googleapis.com/apps/licensing/v1/product/Google-Apps/sku/1010020027/user/alex@example.com", verb: "GET", request: null, status: 200, response: { userId: "alex@example.com", skuId: "1010020027" } },
      write: { endpoint: "https://licensing.googleapis.com/apps/licensing/v1/product/Google-Apps/sku/1010020027/user/alex@example.com", verb: "DELETE", request: { reason: "idle" }, status: 204, response: null },
    });

    it("shows the two calls as recorded, the approval and a way to the proposal", async () => {
      serve({ [LIST]: () => jsonResponse(200, [actionDto()]), "/api/v1/agent/actions/a1": () => jsonResponse(200, detailed) });
      renderTab();
      await userEvent.click(await screen.findByRole("button", { name: "Details: Released the Business Standard licence, alex@example.com" }));
      const dialog = await screen.findByRole("dialog", { name: "Released the Business Standard licence: alex@example.com" });
      expect(await within(dialog).findByText(/^DELETE https:\/\/licensing\.googleapis\.com/)).toBeVisible();
      expect(within(dialog).getByText("Google answered 204.")).toBeVisible();
      expect(within(dialog).getByText("Google answered 200.")).toBeVisible();
      const sent = within(dialog).getByLabelText("The change: what was sent");
      expect(sent.textContent).toBe(JSON.stringify({ reason: "idle" }, null, 2));
      expect(within(dialog).getByLabelText("The change: what Google answered")).toHaveTextContent("None recorded");
      expect(within(dialog).getByLabelText("Check before changing: what Google answered").textContent).toBe(
        JSON.stringify({ userId: "alex@example.com", skuId: "1010020027" }, null, 2),
      );
      expect(within(dialog).getByText("Approved by admin@example.com on 30 Oct, 09:00 UTC.")).toBeVisible();
      expect(within(dialog).getByRole("link", { name: "See the proposal and why it was made" })).toHaveAttribute("href", "/activity?tab=proposals");
      await userEvent.click(within(dialog).getByRole("button", { name: "Close" }));
      await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    });

    it("says when a call was never made or got no answer", async () => {
      const partial = actionDto({ outcome: "FAILED", reason: "UNREACHABLE", precheck: null, write: { endpoint: "e", verb: "DELETE", request: null, status: null, response: null } });
      serve({ [LIST]: () => jsonResponse(200, [partial]), "/api/v1/agent/actions/a1": () => jsonResponse(200, partial) });
      renderTab();
      await userEvent.click(await screen.findByRole("button", { name: /^Details/ }));
      const dialog = await screen.findByRole("dialog");
      expect(await within(dialog).findByText("Not made.")).toBeVisible();
      expect(within(dialog).getByText("Google did not answer.")).toBeVisible();
    });

    it("says when the details could not be loaded", async () => {
      serve({ [LIST]: () => jsonResponse(200, [actionDto()]), "/api/v1/agent/actions/a1": () => new Response(null, { status: 500 }) });
      renderTab();
      await userEvent.click(await screen.findByRole("button", { name: /^Details/ }));
      expect(await screen.findByText("The details didn't load. Close and try again.")).toBeVisible();
    });

    it("does not know who approved it when the row does not say", async () => {
      const unknown = actionDto({ approvedBy: null, approvedAt: null });
      serve({ [LIST]: () => jsonResponse(200, [unknown]), "/api/v1/agent/actions/a1": () => jsonResponse(200, unknown) });
      renderTab();
      expect(await screen.findAllByText("Not recorded")).not.toHaveLength(0);
      await userEvent.click(screen.getByRole("button", { name: /^Details/ }));
      expect(await screen.findByText("Approved by an admin (not recorded).")).toBeVisible();
    });
  });

  describe("Undo", () => {
    it("undoes an action, reports how it ended and reads the list again", async () => {
      let undone = false;
      const row = (): ActionDto => actionDto({ undoable: !undone, undoneByActionId: undone ? "a9" : null });
      serve({
        [LIST]: () => jsonResponse(200, [row()]),
        "/api/v1/agent/actions/a1/undo": () => {
          undone = true;
          return jsonResponse(200, {
            proposal: proposalDto({ id: "u1", kind: "REASSIGN_LICENCE", state: "EXECUTED", latestAction: { id: "a9", outcome: "DONE", reason: null, startedAt: "x", finishedAt: "y" } }),
            grantUrl: null,
          });
        },
      });
      renderTab();
      await userEvent.click(await screen.findByRole("button", { name: /^Undo: Released/ }));
      const dialog = await screen.findByRole("dialog", { name: "Re-assign the Business Standard licence to alex@example.com?" });
      await userEvent.click(within(dialog).getByRole("button", { name: "Re-assign licence" }));
      expect(await screen.findByText("Done. The licence is assigned again; Google confirmed it.")).toBeVisible();
      await waitFor(() => expect(screen.queryByRole("button", { name: /^Undo: Released/ })).toBeNull());
      expect(vi.mocked(fetch).mock.calls.filter(([u]) => String(u) === LIST)).toHaveLength(2);
    });

    it("offers Google's permission screen when an unsuspend waits for it", async () => {
      const suspended = actionDto({ kind: "SUSPEND_USER", skuId: null, skuName: null, monthlyMinor: null, currency: null, primaryEmail: "sam@example.com" });
      serve({
        [LIST]: () => jsonResponse(200, [suspended]),
        "/api/v1/agent/actions/a1/undo": () =>
          jsonResponse(200, {
            proposal: proposalDto({ id: "u3", kind: "UNSUSPEND_USER", state: "APPROVED", holdReason: "SCOPE_REQUIRED" }),
            grantUrl: "/oauth2/grant?return=%2Factivity",
          }),
      });
      renderTab();
      await userEvent.click(await screen.findByRole("button", { name: /^Undo: Suspended/ }));
      await userEvent.click(await screen.findByRole("button", { name: "Unsuspend account" }));
      expect(await screen.findByText("Waiting for Google's permission to suspend users.")).toBeVisible();
      expect(screen.getByRole("link", { name: "Allow in Google" })).toHaveAttribute("href", "/oauth2/grant?return=%2Factivity");
    });

    it("a second undo goes on when the first one's reading of the list says it can't be undone any more", async () => {
      let answerSecond: (r: Response) => void = () => {};
      const second = new Promise<Response>((resolve) => (answerSecond = resolve));
      const first = actionDto({ id: "a1", proposalId: "p1", primaryEmail: "one@example.com" });
      const other = actionDto({ id: "a2", proposalId: "p2", primaryEmail: "two@example.com" });
      let list = [first, other];
      const running = (id: string) => proposalDto({ id, kind: "REASSIGN_LICENCE", state: "APPROVED" });
      const ran = (id: string) => proposalDto({ id, kind: "REASSIGN_LICENCE", state: "EXECUTED", latestAction: { id: "z", outcome: "DONE", reason: null, startedAt: "x", finishedAt: "y" } });
      serve({
        [LIST]: () => jsonResponse(200, list),
        "/api/v1/agent/actions/a1/undo": () => jsonResponse(200, { proposal: ran("u1"), grantUrl: null }),
        "/api/v1/agent/actions/a2/undo": () => {
          list = [{ ...first }, { ...other, undoable: false }];
          return jsonResponse(200, { proposal: running("u2"), grantUrl: null });
        },
        "/api/v1/agent/proposals/u2": () => second as unknown as Response,
      });
      renderTab();
      await userEvent.click(await screen.findByRole("button", { name: /^Undo: .*two@example.com/ }));
      await userEvent.click(await screen.findByRole("button", { name: "Re-assign licence" }));
      await screen.findByText("Undoing…");

      await userEvent.click(screen.getByRole("button", { name: /^Undo: .*one@example.com/ }));
      await userEvent.click(await screen.findByRole("button", { name: "Re-assign licence" }));
      await screen.findByText("Done. The licence is assigned again; Google confirmed it.");
      await waitFor(() => expect(vi.mocked(fetch).mock.calls.filter(([u]) => String(u) === LIST)).toHaveLength(2));

      expect(screen.getByRole("button", { name: /^Undo: .*two@example.com/ })).toHaveTextContent("Undoing…");
      answerSecond(jsonResponse(200, ran("u2")));
      await waitFor(() => expect(screen.queryByText("Undoing…")).toBeNull());
    });

    it("says why an undo was refused and leaves the row as it was", async () => {
      serve({ [LIST]: () => jsonResponse(200, [actionDto()]), "/api/v1/agent/actions/a1/undo": () => jsonResponse(409, { reason: "NOT_UNDOABLE" }) });
      renderTab();
      await userEvent.click(await screen.findByRole("button", { name: /^Undo: Released/ }));
      await userEvent.click(await screen.findByRole("button", { name: "Re-assign licence" }));
      expect(await screen.findByText("This can't be undone any more: the window has passed or the seat changed since.")).toBeVisible();
    });
  });

  // Scheduled actions spec §5.4: the schedule beside "Approved by", in the list and in an action's detail.
  it("shows the date an action was scheduled for, in its zone, and when the date was set", async () => {
    const scheduled = actionDto({ scheduledFor: "2026-12-15", scheduledZone: "Europe/Berlin", dueAt: "2026-12-15T05:00:00Z", scheduledAt: "2026-11-21T10:00:00Z" });
    serve({ [LIST]: () => jsonResponse(200, [scheduled, failed]), "/api/v1/agent/actions/a1": () => jsonResponse(200, scheduled) });
    renderTab();
    const rows = (await screen.findAllByRole("row")).slice(1);
    const line = "Scheduled for 15 Dec 2026, 06:00 (Europe/Berlin); date set 21 Nov 2026";
    // Twice in the DOM, as the account is: beside "Approved by", and in the What cell for a phone.
    expect(within(rows[0]).getAllByText(line)).toHaveLength(2);
    expect(within(rows[1]).queryByText(/Scheduled for/)).toBeNull();
    await userEvent.click(within(rows[0]).getByRole("button", { name: /^Details/ }));
    expect(await within(await screen.findByRole("dialog")).findByText(`${line}.`)).toBeVisible();
  });

  // Ruling 657: an approval whose date the admin overrode keeps the Run now moment in its evidence.
  it("shows when the admin ran a scheduled action now", async () => {
    const ranNow = actionDto({ runNowAt: "2026-11-21T10:00:00Z" });
    serve({ [LIST]: () => jsonResponse(200, [ranNow, failed]), "/api/v1/agent/actions/a1": () => jsonResponse(200, ranNow) });
    renderTab();
    const rows = (await screen.findAllByRole("row")).slice(1);
    expect(within(rows[0]).getAllByText("Run now on 21 Nov 2026")).toHaveLength(2);
    expect(within(rows[1]).queryByText(/Run now/)).toBeNull();
    await userEvent.click(within(rows[0]).getByRole("button", { name: /^Details/ }));
    expect(await within(await screen.findByRole("dialog")).findByText("Run now on 21 Nov 2026.")).toBeVisible();
  });
});
