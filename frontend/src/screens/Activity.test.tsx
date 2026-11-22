/**
 * Activity: what the agent did. Its emails, each readable as it was sent; every proposal, open
 * ones first; and the scan history. With the agent off it is the History page it always was.
 */
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { MessageDto, ProposalDto, ProposalState, SessionDto } from "../api/types";
import { actionDto, proposalDto } from "../test/agent";
import { jsonResponse, WithBilling } from "../test/billing";
import { renderAt } from "../test/router";
import { screen, waitFor, within } from "../test/render";
import Activity from "./Activity";

function session(over: Partial<SessionDto> = {}): SessionDto {
  return {
    tenantId: "t1",
    adminEmail: "admin@example.com",
    primaryDomain: "example.com",
    currency: "EUR",
    planType: "FLEXIBLE",
    renewalDate: null,
    agentEnabled: true,
    suspensionsEnabled: false,
    agentName: "Radar",
    ...over,
  };
}

function message(over: Partial<MessageDto> = {}): MessageDto {
  return {
    id: "m1",
    routineKind: "WEEKLY_BRIEFING",
    recipient: "admin@example.com",
    subject: "Four seats are idle on example.com",
    scanJobId: "job-1",
    createdAt: "2026-10-26T06:00:00Z",
    sentAt: "2026-10-26T06:05:00Z",
    lastError: null,
    sample: false,
    writtenBy: "TEMPLATE",
    proposalIds: [],
    renderedText: null,
    ...over,
  };
}

type Routes = Record<string, () => Response>;

function serve(routes: Routes) {
  vi.mocked(fetch).mockImplementation(async (input) => {
    const url = String(input);
    const hit = routes[url];
    if (hit) return hit();
    if (url.startsWith("/api/v1/agent/proposals?state=")) return jsonResponse(200, []);
    if (url === "/api/v1/agent/settings") return jsonResponse(200, { timeZone: "Europe/Berlin", namesInEmail: false, agentName: "Radar", actionsEnabled: false, canSuspend: false });
    if (url === "/api/v1/history") return new Response(null, { status: 500 });
    return new Response(null, { status: 404 });
  });
}

const proposalsFor = (state: ProposalState) => `/api/v1/agent/proposals?state=${state}&page=0&size=${state === "PROPOSED" || state === "APPROVED" ? 200 : 50}`;

function renderActivity(path = "/activity", over: Partial<SessionDto> = {}) {
  return renderAt(
    path,
    <WithBilling billing={null}>
      <Activity session={session(over)} scanStatus="COMPLETE" pollMs={1} />
    </WithBilling>,
  );
}

describe("Activity", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));
  afterEach(() => vi.unstubAllGlobals());

  it("with the agent off is the History page, with no tabs", async () => {
    serve({});
    renderActivity("/activity", { agentEnabled: false });
    expect(await screen.findByRole("heading", { level: 1, name: "What changed" })).toBeVisible();
    expect(screen.queryByRole("tablist")).toBeNull();
    expect(await screen.findByText("We couldn't load your scan history. Reload to try again.")).toBeVisible();
    expect(vi.mocked(fetch).mock.calls.some(([u]) => String(u).startsWith("/api/v1/agent"))).toBe(false);
  });

  it("opens on the emails tab, and lists each email in plain words", async () => {
    serve({
      "/api/v1/agent/activity?page=0&size=50": () =>
        jsonResponse(200, [
          message(),
          message({ id: "m2", routineKind: "CHANGES", subject: "What changed on example.com", sentAt: null, lastError: "RECIPIENT_CHANGED" }),
          message({ id: "m3", subject: "Your first briefing", sentAt: null, sample: true }),
        ]),
    });
    renderActivity();
    expect(screen.getByRole("heading", { level: 1, name: "What your agent did" })).toBeVisible();
    expect(screen.getByRole("tab", { name: "Emails" })).toHaveAttribute("aria-selected", "true");
    const table = await screen.findByRole("table", { name: "Emails your agent sent" });
    const rows = within(table).getAllByRole("row").slice(1);
    expect(within(rows[0]).getByText("Weekly briefing")).toBeVisible();
    expect(within(rows[0]).getByText("Four seats are idle on example.com")).toBeVisible();
    expect(within(rows[0]).getByText("Sent")).toBeVisible();
    expect(within(rows[1]).getByText("Change emails")).toBeVisible();
    expect(within(rows[1]).getByText("Not sent")).toBeVisible();
    expect(within(rows[1]).getByText("The routine was switched off, or its recipient changed, before it went out.")).toBeVisible();
    expect(within(rows[2]).getByText("Queued")).toBeVisible();
    expect(within(rows[2]).getByText("Sample")).toBeVisible();
  });

  it("Read opens the email as it was sent", async () => {
    const text = "Four seats are idle.\n\nYou're paying 54.00 EUR a month for 4 seats with no activity in 90 days.";
    serve({
      "/api/v1/agent/activity?page=0&size=50": () => jsonResponse(200, [message()]),
      "/api/v1/agent/activity/m1": () => jsonResponse(200, message({ renderedText: text, writtenBy: "AI" })),
    });
    renderActivity("/activity?tab=messages");
    const user = userEvent.setup();
    await user.click(await screen.findByRole("button", { name: "Read: Four seats are idle on example.com" }));
    const dialog = await screen.findByRole("dialog", { name: "Four seats are idle on example.com" });
    const body = await within(dialog).findByTestId("message-text");
    expect(body.textContent).toBe(text);
    expect(body.tagName).toBe("PRE");
    expect(within(dialog).getByText("The words are AI's; every figure is counted from your scan.")).toBeVisible();
    await user.click(within(dialog).getByRole("button", { name: "Close" }));
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
  });

  it("says when an email could not be opened", async () => {
    serve({
      "/api/v1/agent/activity?page=0&size=50": () => jsonResponse(200, [message()]),
      "/api/v1/agent/activity/m1": () => new Response(null, { status: 500 }),
    });
    renderActivity();
    await userEvent.click(await screen.findByRole("button", { name: /^Read/ }));
    expect(await screen.findByText("This email didn't load. Close and try again.")).toBeVisible();
  });

  it("offers a retry when the emails did not load", async () => {
    serve({ "/api/v1/agent/activity?page=0&size=50": () => new Response(null, { status: 500 }) });
    renderActivity();
    expect(await screen.findByText("Emails didn't load.")).toBeVisible();
    serve({ "/api/v1/agent/activity?page=0&size=50": () => jsonResponse(200, [message()]) });
    await userEvent.click(screen.getByRole("button", { name: "Retry" }));
    expect(await screen.findByRole("table", { name: "Emails your agent sent" })).toBeVisible();
  });

  it("says there are no emails yet, and where routines are switched on", async () => {
    serve({ "/api/v1/agent/activity?page=0&size=50": () => jsonResponse(200, []) });
    renderActivity();
    expect(await screen.findByText(/No emails yet\./)).toBeVisible();
    expect(screen.getByRole("link", { name: "Settings" })).toHaveAttribute("href", "/settings");
  });

  it("loads more emails when there are more than one page", async () => {
    const page0 = Array.from({ length: 50 }, (_, i) => message({ id: `m${i}`, subject: `Email ${i}` }));
    serve({
      "/api/v1/agent/activity?page=0&size=50": () => jsonResponse(200, page0),
      "/api/v1/agent/activity?page=1&size=50": () => jsonResponse(200, [message({ id: "m50", subject: "Email 50" })]),
    });
    renderActivity();
    await userEvent.click(await screen.findByRole("button", { name: "Show older emails" }));
    expect(await screen.findByText("Email 50")).toBeVisible();
    expect(screen.queryByRole("button", { name: "Show older emails" })).toBeNull();
  });

  it("the proposals tab shows open proposals first, then decided ones with who, when and why", async () => {
    const declined = proposalDto({
      id: "p2",
      state: "DECLINED",
      primaryEmail: "kept@example.com",
      decidedAt: "2026-10-20T09:00:00Z",
      decidedBy: "admin@example.com",
      declineReason: "on parental leave",
    });
    const expired = proposalDto({ id: "p3", kind: "SUSPEND_USER", skuName: null, state: "EXPIRED", primaryEmail: "old@example.com", expiresAt: "2026-10-22T07:00:00Z" });
    serve({
      [proposalsFor("PROPOSED")]: () => jsonResponse(200, [proposalDto()]),
      [proposalsFor("DECLINED")]: () => jsonResponse(200, [declined]),
      [proposalsFor("EXPIRED")]: () => jsonResponse(200, [expired]),
    });
    renderActivity("/activity?tab=proposals");
    expect(screen.getByRole("tab", { name: "Proposals" })).toHaveAttribute("aria-selected", "true");
    const open = await screen.findByRole("heading", { name: "Release the Business Standard licence" });
    const decided = await screen.findByRole("table", { name: "Decided proposals" });
    expect(open.compareDocumentPosition(decided) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    const rows = within(decided).getAllByRole("row").slice(1);
    // Most recent first: expired on the 22nd, declined on the 20th.
    expect(within(rows[0]).getByText("Expired without an answer")).toBeVisible();
    expect(within(rows[0]).getByText("No one answered")).toBeVisible();
    expect(within(rows[1]).getByText("Declined")).toBeVisible();
    expect(within(rows[1]).getByText("admin@example.com")).toBeVisible();
    expect(within(rows[1]).getByText("on parental leave")).toBeVisible();
    expect(within(rows[1]).getByText("kept@example.com")).toBeVisible();
  });

  it("titles a decided review by what it was about", async () => {
    const done = proposalDto({
      id: "p4", kind: "REVIEW", skuName: null, state: "DECLINED", reviewOf: "SOLE_SUPER_ADMIN", primaryEmail: null,
      decidedAt: "2026-10-21T09:00:00Z", decidedBy: "admin@example.com",
    });
    serve({ [proposalsFor("DECLINED")]: () => jsonResponse(200, [done]) });
    renderActivity("/activity?tab=proposals");
    const decided = await screen.findByRole("table", { name: "Decided proposals" });
    expect(within(decided).getByText("Review who can administer the domain")).toBeVisible();
  });

  it("an answer on the proposals tab is confirmed and the list asked for again", async () => {
    serve({
      [proposalsFor("PROPOSED")]: () => jsonResponse(200, [proposalDto()]),
      "/api/v1/agent/proposals/p1/decision": () => new Response(null, { status: 204 }),
    });
    renderActivity("/activity?tab=proposals");
    const user = userEvent.setup();
    await user.click(await screen.findByRole("button", { name: "Snooze 7 days" }));
    expect(await screen.findByText("Snoozed for 7 days.")).toBeVisible();
    await waitFor(() => expect(vi.mocked(fetch).mock.calls.filter(([u]) => String(u) === proposalsFor("PROPOSED"))).toHaveLength(2));
  });

  it("says when there is nothing proposed yet", async () => {
    serve({});
    renderActivity("/activity?tab=proposals");
    expect(await screen.findByText(/Nothing proposed yet\./)).toBeVisible();
  });

  it("offers a retry when proposals did not load", async () => {
    serve({ [proposalsFor("PROPOSED")]: () => new Response(null, { status: 500 }) });
    renderActivity("/activity?tab=proposals");
    expect(await screen.findByText("Proposals didn't load.")).toBeVisible();
    serve({});
    await userEvent.click(screen.getByRole("button", { name: "Retry" }));
    expect(await screen.findByText(/Nothing proposed yet\./)).toBeVisible();
  });

  it("the history tab is the History screen", async () => {
    serve({});
    renderActivity("/activity?tab=history");
    expect(screen.getByRole("tab", { name: "History" })).toHaveAttribute("aria-selected", "true");
    expect(await screen.findByText("We couldn't load your scan history. Reload to try again.")).toBeVisible();
    // One page heading: History draws only its content inside the tab.
    expect(screen.getAllByRole("heading", { level: 1 })).toHaveLength(1);
  });

  it("switching tabs shows that tab's content", async () => {
    serve({
      "/api/v1/agent/activity?page=0&size=50": () => jsonResponse(200, []),
      [proposalsFor("PROPOSED")]: () => jsonResponse(200, [proposalDto()]),
    });
    renderActivity();
    const user = userEvent.setup();
    await screen.findByText(/No emails yet\./);
    await user.click(screen.getByRole("tab", { name: "Proposals" }));
    expect(await screen.findByRole("heading", { name: "Release the Business Standard licence" })).toBeVisible();
    expect(screen.getByRole("tab", { name: "Proposals" })).toHaveAttribute("aria-selected", "true");
  });

  describe("the Actions tab", () => {
    const SETTINGS = "/api/v1/agent/settings";
    const settingsWith = (actionsEnabled: boolean) => () =>
      jsonResponse(200, { timeZone: "Europe/Berlin", namesInEmail: false, agentName: "Radar", actionsEnabled, canSuspend: false });
    const ACTIONS = "/api/v1/agent/actions?page=0&size=50";

    it("is there while the deployment can make changes, and lists them", async () => {
      serve({ [SETTINGS]: settingsWith(true), [ACTIONS]: () => jsonResponse(200, [actionDto()]) });
      renderActivity("/activity?tab=actions");
      expect(await screen.findByRole("tab", { name: "Actions" })).toHaveAttribute("aria-selected", "true");
      expect(await screen.findByText("Released the Business Standard licence")).toBeVisible();
    });

    it("can be switched to from the tabs", async () => {
      serve({
        [SETTINGS]: settingsWith(true),
        "/api/v1/agent/activity?page=0&size=50": () => jsonResponse(200, []),
        [ACTIONS]: () => jsonResponse(200, []),
      });
      renderActivity();
      await userEvent.click(await screen.findByRole("tab", { name: "Actions" }));
      expect(await screen.findByText(/Nothing done yet\./)).toBeVisible();
    });

    it("is hidden when actions are off, and its address reads as the emails tab", async () => {
      serve({ "/api/v1/agent/activity?page=0&size=50": () => jsonResponse(200, []) });
      renderActivity("/activity?tab=actions");
      expect(await screen.findByText(/No emails yet\./)).toBeVisible();
      expect(screen.queryByRole("tab", { name: "Actions" })).toBeNull();
      expect(screen.getByRole("tab", { name: "Emails" })).toHaveAttribute("aria-selected", "true");
      expect(vi.mocked(fetch).mock.calls.some(([u]) => String(u).startsWith("/api/v1/agent/actions"))).toBe(false);
    });

    it("is hidden when the settings cannot be read", async () => {
      serve({ [SETTINGS]: () => new Response(null, { status: 500 }), "/api/v1/agent/activity?page=0&size=50": () => jsonResponse(200, []) });
      renderActivity("/activity?tab=actions");
      expect(await screen.findByText(/No emails yet\./)).toBeVisible();
      expect(screen.queryByRole("tab", { name: "Actions" })).toBeNull();
    });
  });

  describe("approving on the proposals tab", () => {
    const withActions = (extra: Routes): Routes => ({
      "/api/v1/agent/settings": () => jsonResponse(200, { timeZone: "Europe/Berlin", namesInEmail: false, agentName: "Radar", actionsEnabled: true, canSuspend: false }),
      ...extra,
    });

    it("says what came of the approval in the card's words, flagged by how it ended", async () => {
      serve(
        withActions({
          [proposalsFor("PROPOSED")]: () => jsonResponse(200, [proposalDto()]),
          "/api/v1/agent/proposals/p1/decision": () =>
            jsonResponse(200, {
              proposal: proposalDto({ state: "FAILED", latestAction: { id: "a1", outcome: "FAILED", reason: "HTTP_404", startedAt: "x", finishedAt: "y" } }),
              grantUrl: null,
            }),
        }),
      );
      renderActivity("/activity?tab=proposals");
      await userEvent.click(await screen.findByRole("button", { name: "Approve" }));
      await userEvent.click(await screen.findByRole("button", { name: "Release licence" }));
      const text = await screen.findByText("Failed. Google answered not found. Nothing changed.");
      expect(text.closest('[role="status"]')).toHaveClass("MuiAlert-colorError");
      expect(screen.queryByText("Approved.")).toBeNull();
    });

    it("carries the way to reconnect into what the tab says, since the card itself is gone", async () => {
      serve(
        withActions({
          [proposalsFor("PROPOSED")]: () => jsonResponse(200, [proposalDto()]),
          "/api/v1/agent/proposals/p1/decision": () =>
            jsonResponse(200, {
              proposal: proposalDto({ state: "FAILED", latestAction: { id: "a1", outcome: "FAILED", reason: "PRECHECK_CREDENTIAL_REJECTED", startedAt: "x", finishedAt: "y" } }),
              grantUrl: null,
            }),
        }),
      );
      renderActivity("/activity?tab=proposals");
      await userEvent.click(await screen.findByRole("button", { name: "Approve" }));
      await userEvent.click(await screen.findByRole("button", { name: "Release licence" }));
      const status = (await screen.findByText(/^Failed\. Google no longer accepts the app's connection\./)).closest('[role="status"]') as HTMLElement;
      expect(within(status).getByRole("link", { name: "Reconnect Google Workspace" })).toHaveAttribute("href", "/oauth2/authorize");
    });

    it("keeps a card that is waiting for Google when the list is read again without it, and says how it ended", async () => {
      let answerPoll: (r: Response) => void = () => {};
      const poll = new Promise<Response>((resolve) => (answerPoll = resolve));
      let list: unknown[] = [proposalDto({ id: "p1", primaryEmail: "a@example.com" }), proposalDto({ id: "p2", primaryEmail: "b@example.com" })];
      serve(
        withActions({
          [proposalsFor("PROPOSED")]: () => jsonResponse(200, list),
          "/api/v1/agent/proposals/p1/decision": () => jsonResponse(200, { proposal: proposalDto({ id: "p1", state: "APPROVED" }), grantUrl: null }),
          "/api/v1/agent/proposals/p2/decision": () => {
            list = [];
            return new Response(null, { status: 204 });
          },
          "/api/v1/agent/proposals/p1": () => poll as unknown as Response,
        }),
      );
      renderActivity("/activity?tab=proposals");
      const [cardA, cardB] = await screen.findAllByRole("article");
      await userEvent.click(within(cardA).getByRole("button", { name: "Approve" }));
      await userEvent.click(await screen.findByRole("button", { name: "Release licence" }));
      expect(await within(cardA).findByRole("progressbar", { name: "Asking Google" })).toBeVisible();

      await userEvent.click(within(cardB).getByRole("button", { name: "Snooze 7 days" }));
      expect(await screen.findByText("Snoozed for 7 days.")).toBeVisible();
      await waitFor(() => expect(vi.mocked(fetch).mock.calls.filter(([u]) => String(u) === proposalsFor("PROPOSED"))).toHaveLength(2));
      const left = screen.getAllByRole("article");
      expect(left).toHaveLength(1);
      expect(within(left[0]).getByText("a@example.com")).toBeVisible();

      answerPoll(jsonResponse(200, proposalDto({ id: "p1", state: "EXECUTED", latestAction: { id: "a1", outcome: "DONE", reason: null, startedAt: "x", finishedAt: "y" } })));
      const text = await screen.findByText("Done. The licence is released; Google confirmed it.");
      expect(text.closest('[role="status"]')).toHaveClass("MuiAlert-colorSuccess");
      await waitFor(() => expect(screen.queryAllByRole("article")).toHaveLength(0));
    });

    it("keeps a held proposal's card, with the reason and the button that fixes it", async () => {
      const grantUrl = "/oauth2/grant?return=%2Fhome";
      let list: unknown[] = [proposalDto({ kind: "SUSPEND_USER", skuId: null, skuName: null, monthlyMinor: null, currency: null, realisable: "NONE" })];
      serve(
        withActions({
          [proposalsFor("PROPOSED")]: () => jsonResponse(200, list),
          "/api/v1/agent/proposals/p1/decision": () => {
            list = [];
            return jsonResponse(200, { proposal: proposalDto({ kind: "SUSPEND_USER", state: "APPROVED", holdReason: "SCOPE_REQUIRED" }), grantUrl });
          },
        }),
      );
      renderActivity("/activity?tab=proposals");
      await userEvent.click(await screen.findByRole("button", { name: "Approve" }));
      await userEvent.click(await screen.findByRole("button", { name: "Suspend account" }));
      expect(await screen.findByText("Waiting for Google's permission to suspend users.")).toBeVisible();
      // The list is read again and no longer has it; the card and its button stay.
      await waitFor(() => expect(vi.mocked(fetch).mock.calls.filter(([u]) => String(u) === proposalsFor("PROPOSED"))).toHaveLength(2));
      expect(screen.getByRole("link", { name: "Allow in Google" })).toHaveAttribute("href", grantUrl);
      expect(screen.getByRole("heading", { name: "Waiting for you (1)" })).toBeVisible();
      expect(screen.queryByText("Approved.")).toBeNull();
    });
  });

  describe("an approval still pending, in the decided table", () => {
    const withActions = (routes: Routes): Routes => ({
      "/api/v1/agent/settings": () => jsonResponse(200, { timeZone: "Europe/Berlin", namesInEmail: false, agentName: "Radar", actionsEnabled: true, canSuspend: false }),
      ...routes,
    });
    const approved = (over: Partial<ProposalDto> = {}) =>
      proposalDto({ id: "h", kind: "SUSPEND_USER", skuId: null, skuName: null, monthlyMinor: null, currency: null, realisable: "NONE", primaryEmail: "h@example.com", state: "APPROVED", holdReason: "SCOPE_REQUIRED", decidedBy: "admin@example.com", decidedAt: "2026-10-30T09:00:00Z", ...over });

    // Scheduled actions spec §5.4: an approval with a date carries its chip; the date is changed on its card on Home.
    it("carries a scheduled approval's chip, says when it runs, and links to where the date is changed", async () => {
      const schedule = { scheduledFor: "2026-12-15", zone: "Europe/Berlin", dueAt: "2026-12-15T05:00:00Z", runBy: "2026-12-18T05:00:00Z", scheduledAt: "2026-11-21T10:00:00Z" };
      serve(
        withActions({
          [proposalsFor("APPROVED")]: () =>
            jsonResponse(200, [approved({ kind: "RELEASE_LICENCE", skuName: "Business Standard", holdReason: null, schedule }), approved({ id: "m", primaryEmail: "m@example.com", holdReason: "SCHEDULE_MISSED", schedule, kind: "RELEASE_LICENCE" })]),
        }),
      );
      renderActivity("/activity?tab=proposals");
      const row = (await screen.findByText("h@example.com")).closest("tr") as HTMLElement;
      expect(within(row).getByText("Scheduled · 15 Dec 2026")).toBeVisible();
      expect(within(row).getByText("Scheduled. I'll release this on Tuesday 15 December 2026 at 06:00 (Europe/Berlin). Nothing changes until then.")).toBeVisible();
      expect(within(row).getByRole("link", { name: "Change the date or run it now" })).toHaveAttribute("href", "/home?proposal=h");
      expect(within(row).getByRole("button", { name: "Withdraw approval, h@example.com" })).toBeVisible();
      const missed = screen.getByText("m@example.com").closest("tr") as HTMLElement;
      expect(within(missed).getByText(/^This was due on 15 December 2026 and could not run by 18 December 2026, 06:00 \(Europe\/Berlin\)\./)).toBeVisible();
    });

    it("offers no link to change the date while actions are off", async () => {
      const schedule = { scheduledFor: "2026-12-15", zone: "Europe/Berlin", dueAt: "2026-12-15T05:00:00Z", runBy: "2026-12-18T05:00:00Z", scheduledAt: "2026-11-21T10:00:00Z" };
      serve({ [proposalsFor("APPROVED")]: () => jsonResponse(200, [approved({ kind: "RELEASE_LICENCE", holdReason: null, schedule })]) });
      renderActivity("/activity?tab=proposals");
      const row = (await screen.findByText("h@example.com")).closest("tr") as HTMLElement;
      expect(within(row).getByText("Scheduled · 15 Dec 2026")).toBeVisible();
      expect(within(row).queryByRole("link", { name: "Change the date or run it now" })).toBeNull();
    });

    it("drops the chip and the link once the scheduled call has started", async () => {
      const schedule = { scheduledFor: "2026-12-15", zone: "Europe/Berlin", dueAt: "2026-12-15T05:00:00Z", runBy: "2026-12-18T05:00:00Z", scheduledAt: "2026-11-21T10:00:00Z" };
      serve(
        withActions({
          [proposalsFor("APPROVED")]: () =>
            jsonResponse(200, [approved({ kind: "RELEASE_LICENCE", holdReason: "UNKNOWN_OUTCOME", withdrawable: false, schedule })]),
        }),
      );
      renderActivity("/activity?tab=proposals");
      const row = (await screen.findByText("h@example.com")).closest("tr") as HTMLElement;
      expect(within(row).queryByText("Scheduled · 15 Dec 2026")).toBeNull();
      expect(within(row).queryByRole("link", { name: "Change the date or run it now" })).toBeNull();
    });

    it("says why it waits, links to the permission and can be withdrawn", async () => {
      let list = [approved()];
      serve(
        withActions({
          [proposalsFor("APPROVED")]: () => jsonResponse(200, list),
          "/api/v1/agent/proposals/h/decision": () => {
            list = [];
            return new Response(null, { status: 204 });
          },
        }),
      );
      renderActivity("/activity?tab=proposals");
      const row = (await screen.findByText("h@example.com")).closest("tr") as HTMLElement;
      expect(within(row).getByText("Waiting for Google's permission to suspend users.")).toBeVisible();
      expect(within(row).getByRole("link", { name: "Allow in Google" })).toHaveAttribute("href", "/oauth2/grant?return=%2Fhome%3Fproposal%3Dh");
      await userEvent.click(within(row).getByRole("button", { name: "Withdraw approval, h@example.com" }));
      expect(await screen.findByText("Approval withdrawn. That change won't run.")).toBeVisible();
      await waitFor(() => expect(screen.queryByRole("button", { name: /Withdraw approval/ })).toBeNull());
    });

    it("too late to withdraw says so plainly", async () => {
      serve(
        withActions({
          [proposalsFor("APPROVED")]: () => jsonResponse(200, [approved({ holdReason: "RATE_LIMITED" })]),
          "/api/v1/agent/proposals/h/decision": () => jsonResponse(409, { reason: "ALREADY_DECIDED" }),
          "/api/v1/agent/proposals/h": () => jsonResponse(200, approved({ holdReason: null, withdrawable: false })),
        }),
      );
      renderActivity("/activity?tab=proposals");
      await userEvent.click(await screen.findByRole("button", { name: "Withdraw approval, h@example.com" }));
      expect(await screen.findByText("It's too late to withdraw this: the change has already started.")).toBeVisible();
      expect(screen.queryByText(/Approval withdrawn/)).toBeNull();
    });

    it("a withdrawal refused for another admin links to signing in", async () => {
      serve(
        withActions({
          [proposalsFor("APPROVED")]: () => jsonResponse(200, [approved({ holdReason: "RATE_LIMITED" })]),
          "/api/v1/agent/proposals/h/decision": () => jsonResponse(409, { reason: "SIGN_IN_AGAIN" }),
        }),
      );
      renderActivity("/activity?tab=proposals");
      await userEvent.click(await screen.findByRole("button", { name: "Withdraw approval, h@example.com" }));
      expect(await screen.findByRole("link", { name: "Sign in again" })).toHaveAttribute("href", "/oauth2/authorize");
    });

    it("an unknown outcome says so, with nothing to press", async () => {
      serve(withActions({ [proposalsFor("APPROVED")]: () => jsonResponse(200, [approved({ holdReason: "UNKNOWN_OUTCOME", withdrawable: false })]) }));
      renderActivity("/activity?tab=proposals");
      expect(await screen.findByText("Google didn't confirm. I'm not retrying; the next scan will tell whether it happened.")).toBeVisible();
      expect(screen.queryByRole("button", { name: /Withdraw approval/ })).toBeNull();
    });

    it("an approval that expired while waiting doesn't read as unanswered", async () => {
      serve(withActions({ [proposalsFor("EXPIRED")]: () => jsonResponse(200, [approved({ state: "EXPIRED", holdReason: null, withdrawable: false })]) }));
      renderActivity("/activity?tab=proposals");
      expect(await screen.findByText("Approved, but it expired before it could run")).toBeVisible();
      expect(screen.queryByText("Expired without an answer")).toBeNull();
    });

    it("settings that can't be read don't read as actions switched off", async () => {
      serve({
        "/api/v1/agent/settings": () => new Response(null, { status: 500 }),
        [proposalsFor("PROPOSED")]: () => jsonResponse(200, [proposalDto()]),
      });
      renderActivity("/activity?tab=proposals");
      expect(await screen.findByText("Proposals didn't load.")).toBeVisible();
      expect(screen.queryByRole("button", { name: "Approve" })).toBeNull();
    });
  });

  it("an unknown tab reads as the emails tab", async () => {
    serve({ "/api/v1/agent/activity?page=0&size=50": () => jsonResponse(200, []) });
    renderActivity("/activity?tab=nonsense");
    expect(screen.getByRole("tab", { name: "Emails" })).toHaveAttribute("aria-selected", "true");
    expect(await screen.findByText(/No emails yet\./)).toBeVisible();
  });
});

