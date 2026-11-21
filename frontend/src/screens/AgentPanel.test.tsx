/**
 * AgentPanel: the agent's front page. Every count and figure on it comes from a DTO field; the
 * lead's text may have been written by the model, so the tests give it a wrong number and check
 * the chips do not repeat it (Rule 9).
 */
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { HoldReason, HomeDto, PlanType, ProposalDto, ScanStatus } from "../api/types";
import { actionDto, homeDto, proposalDto, routineDto } from "../test/agent";
import { billingDto, jsonResponse, WithBilling } from "../test/billing";
import { renderAt } from "../test/router";
import { fireEvent, screen, waitFor, within } from "../test/render";
import AgentPanel from "./AgentPanel";

type Handler = (url: string, init?: RequestInit) => Response | Promise<Response>;

function serve(home: HomeDto | Response, extra: Handler = () => new Response(null, { status: 404 })) {
  vi.mocked(fetch).mockImplementation(async (input, init) => {
    const url = String(input);
    if (url.startsWith("/api/v1/agent/home")) return home instanceof Response ? home.clone() : jsonResponse(200, home);
    return extra(url, init);
  });
}

/** Answers Home's read of what is approved and pending; anything else is a 404. */
const approvedRead = (rows: ProposalDto[]) => (url: string) =>
  url === "/api/v1/agent/proposals?state=APPROVED&page=0&size=200" ? jsonResponse(200, rows) : new Response(null, { status: 404 });

function renderPanel(
  props: Partial<{ jobId: string | null; status: ScanStatus | null; openProposalId: string | null; locked: boolean; path: string }> = {},
) {
  return renderAt(
    props.path ?? "/home",
    <WithBilling billing={props.locked ? billingDto() : null}>
      <AgentPanel
        jobId={props.jobId === undefined ? "job-1" : props.jobId}
        status={props.status === undefined ? "COMPLETE" : props.status}
        openProposalId={props.openProposalId ?? null}
        planType="FLEXIBLE"
        renewalDate={null}
        pollMs={1}
      />
    </WithBilling>,
  );
}

const calls = (prefix: string) => vi.mocked(fetch).mock.calls.filter(([u]) => String(u).startsWith(prefix));
/** Reads other than the one Home makes every time for what is approved and pending. */
const HOME_APPROVED_READ = "/api/v1/agent/proposals?state=APPROVED&page=0&size=200";
const proposalCalls = () => calls("/api/v1/agent/proposals").filter(([u]) => String(u) !== HOME_APPROVED_READ);

describe("AgentPanel", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));
  afterEach(() => vi.unstubAllGlobals());

  it("puts Ask Radar between the lead and the proposals when Home carries questions", async () => {
    serve(
      homeDto({
        ask: [{ id: "SAVINGS_WHEN", group: "LICENCES", groupHeading: "Licences and money", text: "What can I save, and when?", starred: true, locked: false }],
      }),
      approvedRead([]),
    );
    renderPanel();
    const lead = await screen.findByRole("heading", { level: 2, name: "Four seats are idle" });
    const ask = screen.getByRole("heading", { level: 2, name: "Ask Radar" });
    const proposals = screen.getByRole("heading", { level: 2, name: "What I propose" });
    expect(lead.compareDocumentPosition(ask) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(ask.compareDocumentPosition(proposals) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(calls("/api/v1/agent/ask/")).toHaveLength(0);
  });

  it("shows no Ask section when Home carries no questions", async () => {
    serve(homeDto(), approvedRead([]));
    renderPanel();
    await screen.findByRole("heading", { level: 2, name: "Four seats are idle" });
    expect(screen.queryByRole("heading", { level: 2, name: "Ask Radar" })).toBeNull();
  });

  it("waits for the scan to finish before asking for Home", () => {
    serve(homeDto());
    renderPanel({ status: "ROSTER_READY" });
    expect(calls("/api/v1/agent/home")).toHaveLength(0);
  });

  it("asks for Home for the scan the dashboard shows, and shows a skeleton meanwhile", async () => {
    serve(homeDto());
    renderPanel();
    expect(screen.getByLabelText("Loading what your agent found")).toBeInTheDocument();
    expect(await screen.findByRole("heading", { level: 2, name: "Four seats are idle" })).toBeVisible();
    expect(calls("/api/v1/agent/home")[0][0]).toBe("/api/v1/agent/home?jobId=job-1");
  });

  // A partial scan judged fewer seats, and a briefing with parts leads with something else: Home must say so too.
  const NOTE = "I could not judge 3 seats on this scan, so what I say here may change after the next one.";

  it("says what a partial scan could not judge, under a lead that does not", async () => {
    serve(homeDto({ coverageNote: NOTE }));
    renderPanel();
    expect(await screen.findByText(NOTE)).toBeVisible();
    expect(screen.getByRole("heading", { level: 2, name: "Four seats are idle" })).toBeVisible();
  });

  it("says it once when the lead is already that sentence", async () => {
    const lead = { headline: "I could not judge 3 seats on this scan", text: NOTE, writtenBy: "TEMPLATE" as const };
    serve(homeDto({ coverageNote: NOTE, lead }));
    renderPanel();
    expect(await screen.findAllByText(NOTE)).toHaveLength(1);
  });

  it("says it once when the lead contains that sentence among others", async () => {
    const text = `Four seats are idle. ${NOTE}`;
    serve(homeDto({ coverageNote: NOTE, lead: { headline: "Idle seats", text, writtenBy: "AI" } }));
    renderPanel();
    expect(await screen.findByText(text)).toBeVisible();
    expect(screen.queryByText(NOTE)).toBeNull();
  });

  it("adds nothing when the scan judged every seat", async () => {
    serve(homeDto({ coverageNote: null }));
    renderPanel();
    await screen.findByRole("heading", { level: 2, name: "Four seats are idle" });
    expect(screen.queryByText(/could not judge|incomplete evidence/)).toBeNull();
  });

  it("shows the lead from the DTO, and figures from DTO fields, never from the text", async () => {
    serve(
      homeDto({
        lead: { headline: "Idle seats", text: "You're paying 999.00 EUR a month for 77 seats.", writtenBy: "AI" },
        proposals: [proposalDto({ monthlyMinor: 1440 })],
        releaseCount: 1,
        releaseMonthlyMinor: 1440,
      }),
    );
    renderPanel();
    expect(await screen.findByText("You're paying 999.00 EUR a month for 77 seats.")).toBeVisible();
    expect(screen.getByText("Written by AI")).toBeVisible();
    // The lead's chip is the NumberDto's figure, the cards' and the total the proposals'.
    expect(screen.getByText("4 idle seats · 54.00 EUR a month")).toBeVisible();
    expect(screen.getAllByText(/14\.40 EUR a month/).length).toBeGreaterThan(0);
    expect(screen.queryByText(/999/, { selector: ".MuiChip-label" })).toBeNull();
    expect(screen.queryByText(/77 seats/, { selector: ".MuiChip-label" })).toBeNull();
  });

  it("says Summary when the template wrote the lead, and which scan it speaks from", async () => {
    serve(homeDto());
    renderPanel();
    expect(await screen.findByText("Summary")).toBeVisible();
    expect(screen.queryByText("Written by AI")).toBeNull();
    expect(screen.getByText("From the scan of 26 October 2026")).toBeVisible();
    expect(screen.queryByText(/Weekly rescans are paused/)).toBeNull();
  });

  it("says when the scan is too old for the weekly rescans", async () => {
    serve(homeDto({ stale: true }));
    renderPanel();
    expect(await screen.findByText("Weekly rescans are paused; run a scan to refresh.")).toBeVisible();
  });

  it("tells a free domain only how old its scan is: it has no weekly rescans to pause", async () => {
    serve(homeDto({ stale: true }));
    renderPanel({ locked: true });
    expect(await screen.findByText("The latest scan is from 26 October 2026. Run a scan to refresh.")).toBeVisible();
    expect(screen.queryByText(/paused/)).toBeNull();
  });

  it("without a scan date, a free domain's stale line still names no pause", async () => {
    serve(homeDto({ stale: true, scanOn: null }));
    renderPanel({ locked: true });
    expect(await screen.findByText("The latest scan is old. Run a scan to refresh.")).toBeVisible();
  });

  it("qualifies the lead's figure by the plan", async () => {
    const number = homeDto().number!;
    serve(homeDto({ number: { ...number, planType: "ANNUAL_COMMITMENT", realisableNowMinor: null, realisableAtRenewalMinor: 5400, estimated: true } }));
    renderPanel();
    expect(await screen.findByText("4 idle seats · 54.00 EUR a month at renewal if you renew for fewer licences (estimate)")).toBeVisible();
  });

  it("lists the proposals in the order the server sends them, with the release total", async () => {
    serve(
      homeDto({
        proposals: [
          proposalDto({ id: "a", primaryEmail: "first@example.com", monthlyMinor: 2000 }),
          proposalDto({ id: "b", primaryEmail: "second@example.com", monthlyMinor: 1000 }),
        ],
        proposalCount: 2,
        releaseCount: 2,
        releaseMonthlyMinor: 3000,
        releaseEstimated: true,
      }),
    );
    renderPanel();
    expect(await screen.findByRole("heading", { name: "What I propose" })).toBeVisible();
    const cards = screen.getAllByRole("article");
    expect(within(cards[0]).getByText("first@example.com")).toBeVisible();
    expect(within(cards[1]).getByText("second@example.com")).toBeVisible();
    expect(screen.getByText("2 releases, worth 30.00 EUR a month (estimate)")).toBeVisible();
    expect(screen.getByText("Nothing changes in your domain until you approve it.")).toBeVisible();
    expect(screen.queryByRole("link", { name: /see all/i })).toBeNull();
  });

  // Ruling 197: the plan's total covers Workspace releases; add-on releases are counted and summed apart, conditionally.
  describe("the release total with add-on releases", () => {
    const withPlan = (planType: PlanType) => ({ ...homeDto().number!, planType });
    const totals = { releaseCount: 2, releaseMonthlyMinor: 3000, releaseEstimated: false };

    it.each<[PlanType, string]>([
      ["FLEXIBLE", "2 releases, worth 30.00 EUR a month"],
      ["ANNUAL_COMMITMENT", "2 releases, worth 30.00 EUR a month at renewal if you renew for fewer licences"],
    ])("on %s, Workspace releases alone read as they always have", async (planType, text) => {
      serve(homeDto({ ...totals, number: withPlan(planType) }));
      renderPanel();
      expect(await screen.findByText(text)).toBeVisible();
    });

    it.each<[PlanType, string]>([
      ["FLEXIBLE", "2 releases, worth 30.00 EUR a month; 1 add-on release, worth 10.00 EUR a month, if the add-on is billed flexibly"],
      [
        "ANNUAL_COMMITMENT",
        "2 releases, worth 30.00 EUR a month at renewal if you renew for fewer licences; 1 add-on release, worth 10.00 EUR a month, if the add-on is billed flexibly",
      ],
    ])("on %s, an add-on release is stated apart", async (planType, text) => {
      serve(homeDto({ ...totals, addOnReleaseCount: 1, addOnReleaseMonthlyMinor: 1000, addOnReleaseEstimated: false, number: withPlan(planType) }));
      renderPanel();
      expect(await screen.findByText(text)).toBeVisible();
    });

    it("add-on releases alone get their own line", async () => {
      serve(
        homeDto({
          proposals: [], releaseCount: 0, releaseMonthlyMinor: null, addOnReleaseCount: 2, addOnReleaseMonthlyMinor: 2000, addOnReleaseEstimated: false,
          number: withPlan("ANNUAL_COMMITMENT"),
        }),
      );
      renderPanel();
      // The whole line: no Workspace release count, and no renewal timing beside the add-ons.
      expect(await screen.findByText("2 add-on releases, worth 20.00 EUR a month, if the add-ons are billed flexibly")).toBeVisible();
    });
  });

  it("links to the rest when there are more proposals than Home shows", async () => {
    serve(homeDto({ proposalCount: 9 }));
    renderPanel();
    expect(await screen.findByRole("link", { name: "See all 9" })).toHaveAttribute("href", "/activity?tab=proposals");
  });

  it("says so when there is nothing to propose", async () => {
    serve(homeDto({ proposals: [], proposalCount: 0, releaseCount: 0, releaseMonthlyMinor: null }));
    renderPanel();
    expect(await screen.findByText("Nothing to propose right now.")).toBeVisible();
    expect(screen.queryByRole("article")).toBeNull();
  });

  it("links each change to the list it is about, with its figure", async () => {
    serve(
      homeDto({
        changes: [
          { kind: "BECAME_DORMANT", count: 3, monthlyMinor: 4320, currency: "EUR", estimated: true },
          { kind: "NEW_USERS", count: 1, monthlyMinor: null, currency: null, estimated: false },
        ],
      }),
    );
    renderPanel();
    const link = await screen.findByRole("link", { name: /3 seats became inactive/ });
    expect(link).toHaveAttribute("href", "/people?filter=DORMANT");
    expect(link).toHaveTextContent("3 seats became inactive, costing 43.20 EUR a month (estimate)");
    expect(screen.getByText("1 new user")).toBeVisible();
    expect(screen.queryByRole("link", { name: "1 new user" })).toBeNull();
  });

  it.each([
    ["FLEXIBLE", "2 licences released, saving 28.80 EUR a month"],
    ["ANNUAL_COMMITMENT", "2 licences released, worth 28.80 EUR a month, saved at renewal if you renew for fewer licences"],
    ["UNKNOWN", "2 licences released, worth 28.80 EUR a month, saved next cycle if you're on the Flexible plan"],
  ] as const)("says when a released licence's saving lands on a %s plan", async (planType, text) => {
    const number = { ...homeDto().number!, planType };
    serve(homeDto({ number, changes: [{ kind: "RELEASED", count: 2, monthlyMinor: 2880, currency: "EUR", estimated: false }] }));
    renderPanel();
    expect(await screen.findByText(text)).toBeVisible();
  });

  it("reads a released saving conditionally when there is no plan to qualify it by", async () => {
    serve(homeDto({ number: null, changes: [{ kind: "RELEASED", count: 1, monthlyMinor: 1440, currency: "EUR", estimated: true }] }));
    renderPanel();
    expect(
      await screen.findByText("1 licence released, worth 14.40 EUR a month (estimate), saved next cycle if you're on the Flexible plan"),
    ).toBeVisible();
  });

  it("notes the idle seats the figure could not price", async () => {
    const number = homeDto().number!;
    serve(homeDto({ number: { ...number, unpricedCount: 1 } }));
    renderPanel();
    expect(await screen.findByText("4 idle seats · 54.00 EUR a month (1 unpriced)")).toBeVisible();
  });

  it("shows the watch list with its countdown", async () => {
    serve(
      homeDto({
        watch: [
          { kind: "AT_RISK_BEFORE_RENEWAL", count: 2, monthlyMinor: 2880, currency: "EUR", estimated: false, daysToRenewal: 30 },
          { kind: "NO_2SV", count: 1, monthlyMinor: null, currency: null, estimated: false, daysToRenewal: null },
        ],
      }),
    );
    renderPanel();
    expect(await screen.findByRole("heading", { name: "Worth watching" })).toBeVisible();
    expect(screen.getByRole("link", { name: /2 seats likely unused by renewal/ })).toHaveTextContent(
      "2 seats likely unused by renewal, costing 28.80 EUR a month, renewal in 30 days",
    );
    expect(screen.getByRole("link", { name: "1 account without 2-step verification" })).toHaveAttribute("href", "/security");
  });

  it("shows the open findings as compact chips", async () => {
    serve(homeDto({ findingCounts: { DORMANT_SEAT: 4, NO_2SV: 2, NEW_USER: 0, USER_GONE: 1 } }));
    renderPanel();
    expect(await screen.findByRole("link", { name: "4 inactive seats" })).toHaveAttribute("href", "/people?filter=DORMANT");
    expect(screen.getByRole("link", { name: "2 without 2-step verification" })).toHaveAttribute("href", "/security");
    expect(screen.getByText("1 user gone")).toBeVisible();
    expect(screen.queryByText(/0 new users/)).toBeNull();
  });

  it("renders nothing when the agent is off on the server", async () => {
    serve(new Response(null, { status: 404 }));
    const { container } = renderPanel();
    await waitFor(() => expect(fetch).toHaveBeenCalled());
    await waitFor(() => expect(container.textContent).toBe(""));
  });

  it("offers Retry when Home can't be loaded", async () => {
    serve(new Response(null, { status: 500 }));
    renderPanel();
    expect(await screen.findByText("What your agent found didn't load.")).toBeVisible();
    serve(homeDto());
    await userEvent.click(screen.getByRole("button", { name: "Retry" }));
    expect(await screen.findByText("Four seats are idle")).toBeVisible();
  });

  it("drops a decided card, says what happened, and asks for Home again", async () => {
    serve(homeDto({ proposals: [proposalDto({ id: "a" }), proposalDto({ id: "b", primaryEmail: "b@example.com" })], proposalCount: 2 }), () => new Response(null, { status: 204 }));
    renderPanel();
    const first = (await screen.findAllByRole("article"))[0];
    await userEvent.click(within(first).getByRole("button", { name: "Snooze 7 days" }));
    expect(await screen.findByText("Snoozed for 7 days.")).toBeVisible();
    expect(screen.getAllByRole("article")).toHaveLength(1);
    // The answered card is gone; focus lands on what happened, not on the page body.
    expect(document.activeElement).toHaveTextContent("Snoozed for 7 days.");
    await waitFor(() => expect(calls("/api/v1/agent/home")).toHaveLength(2));
  });

  it("keeps what it shows when the refresh after a decision fails", async () => {
    serve(homeDto({ proposals: [proposalDto({ id: "a" }), proposalDto({ id: "b", primaryEmail: "b@example.com" })], proposalCount: 2 }), () => new Response(null, { status: 204 }));
    renderPanel();
    const first = (await screen.findAllByRole("article"))[0];
    serve(new Response(null, { status: 500 }), () => new Response(null, { status: 204 }));
    await userEvent.click(within(first).getByRole("button", { name: "Snooze 7 days" }));
    await waitFor(() => expect(calls("/api/v1/agent/home")).toHaveLength(2));
    expect(screen.getByText("b@example.com")).toBeVisible();
    expect(screen.queryByText("What your agent found didn't load.")).toBeNull();
  });

  describe("approving", () => {
    const action = { id: "a1", outcome: "DONE" as const, reason: null, startedAt: "2026-10-31T09:00:00Z", finishedAt: "2026-10-31T09:00:01Z" };
    const two = () =>
      homeDto({
        actionsEnabled: true,
        proposals: [proposalDto({ id: "a", primaryEmail: "a@example.com" }), proposalDto({ id: "b", primaryEmail: "b@example.com", monthlyMinor: 720 })],
        proposalCount: 2,
        releaseCount: 2,
        releaseMonthlyMinor: 2160,
      });
    const approve = (proposal: ProposalDto, grantUrl: string | null = null) => jsonResponse(200, { proposal, grantUrl });

    it("keeps a held card, with its explanation and the way forward, instead of dropping it", async () => {
      const held = proposalDto({ id: "a", kind: "SUSPEND_USER", state: "APPROVED", holdReason: "SCOPE_REQUIRED", primaryEmail: "a@example.com" });
      const grantUrl = "/oauth2/grant?return=%2Fhome%3Fproposal%3Da";
      serve(
        homeDto({ actionsEnabled: true, proposals: [proposalDto({ id: "a", kind: "SUSPEND_USER", primaryEmail: "a@example.com" })], proposalCount: 1, releaseCount: 0, releaseMonthlyMinor: null }),
        (url) => (url.endsWith("/decision") ? approve(held, grantUrl) : new Response(null, { status: 404 })),
      );
      renderPanel();
      const card = (await screen.findAllByRole("article"))[0];
      await userEvent.click(within(card).getByRole("button", { name: "Approve" }));
      await userEvent.click(await screen.findByRole("button", { name: "Suspend account" }));
      expect(await screen.findByText("Waiting for Google's permission to suspend users.")).toBeVisible();
      // Home is asked again, and no longer lists the approved proposal; the card is still there.
      serve(
        homeDto({ actionsEnabled: true, proposals: [], proposalCount: 0, releaseCount: 0, releaseMonthlyMinor: null }),
      );
      await waitFor(() => expect(calls("/api/v1/agent/home")).toHaveLength(2));
      await waitFor(() => expect(screen.getByRole("link", { name: "Allow in Google" })).toHaveAttribute("href", grantUrl));
      expect(screen.getAllByRole("article")).toHaveLength(1);
      expect(screen.queryByText("Nothing to propose right now.")).toBeNull();
      expect(screen.queryByText("Approved.")).toBeNull();
    });

    it("says what came of a finished approval in the card's own words, not a bare 'Approved.'", async () => {
      const done = proposalDto({ id: "a", state: "EXECUTED", latestAction: action });
      serve(two(), (url) => (url.endsWith("/decision") ? approve(done) : new Response(null, { status: 404 })));
      renderPanel();
      const card = (await screen.findAllByRole("article"))[0];
      await userEvent.click(within(card).getByRole("button", { name: "Approve" }));
      await userEvent.click(await screen.findByRole("button", { name: "Release licence" }));
      const status = await screen.findByText("Done. The licence is released; Google confirmed it.");
      expect(status.closest('[role="status"]')).toHaveClass("MuiAlert-colorSuccess");
      expect(screen.queryByText("Approved.")).toBeNull();
      expect(screen.getAllByRole("article")).toHaveLength(1);
    });

    it("flags a failed approval as an error", async () => {
      const failed = proposalDto({ id: "a", state: "FAILED", latestAction: { ...action, outcome: "FAILED", reason: "HTTP_404" } });
      serve(two(), (url) => (url.endsWith("/decision") ? approve(failed) : new Response(null, { status: 404 })));
      renderPanel();
      await userEvent.click(within((await screen.findAllByRole("article"))[0]).getByRole("button", { name: "Approve" }));
      await userEvent.click(await screen.findByRole("button", { name: "Release licence" }));
      const status = await screen.findByText("Failed. Google answered not found. Nothing changed.");
      expect(status.closest('[role="status"]')).toHaveClass("MuiAlert-colorError");
      expect(within(status.closest('[role="status"]') as HTMLElement).queryByRole("link")).toBeNull();
    });

    it("carries the way to reconnect into what Home says, since the card itself is gone", async () => {
      const rejected = proposalDto({ id: "a", state: "FAILED", latestAction: { ...action, outcome: "FAILED", reason: "CREDENTIAL_REJECTED" } });
      serve(two(), (url) => (url.endsWith("/decision") ? approve(rejected) : new Response(null, { status: 404 })));
      renderPanel();
      await userEvent.click(within((await screen.findAllByRole("article"))[0]).getByRole("button", { name: "Approve" }));
      await userEvent.click(await screen.findByRole("button", { name: "Release licence" }));
      const status = (await screen.findByText(/^Failed\. Google no longer accepts the app's connection\./)).closest('[role="status"]') as HTMLElement;
      expect(status).toHaveClass("MuiAlert-colorError");
      expect(within(status).getByRole("link", { name: "Reconnect Google Workspace" })).toHaveAttribute("href", "/oauth2/authorize");
      expect(screen.getAllByRole("article")).toHaveLength(1);
    });

    it("keeps a card that is waiting for Google when a refresh no longer lists it, and says how it ended", async () => {
      let answerPoll: (r: Response) => void = () => {};
      const poll = new Promise<Response>((resolve) => (answerPoll = resolve));
      const handler = (url: string) => {
        if (url === "/api/v1/agent/proposals/a/decision") return approve(proposalDto({ id: "a", state: "APPROVED", primaryEmail: "a@example.com" }));
        if (url === "/api/v1/agent/proposals/b/decision") return new Response(null, { status: 204 });
        if (url === "/api/v1/agent/proposals/a") return poll;
        return new Response(null, { status: 404 });
      };
      serve(two(), handler);
      renderPanel();
      const [cardA, cardB] = await screen.findAllByRole("article");
      await userEvent.click(within(cardA).getByRole("button", { name: "Approve" }));
      await userEvent.click(await screen.findByRole("button", { name: "Release licence" }));
      expect(await within(cardA).findByRole("progressbar", { name: "Asking Google" })).toBeVisible();

      // While A waits for Google, the admin snoozes B; Home is read again and lists neither.
      serve(homeDto({ actionsEnabled: true, proposals: [], proposalCount: 0, releaseCount: 0, releaseMonthlyMinor: null }), handler);
      await userEvent.click(within(cardB).getByRole("button", { name: "Snooze 7 days" }));
      await waitFor(() => expect(calls("/api/v1/agent/home")).toHaveLength(2));
      expect(await screen.findByText("Snoozed for 7 days.")).toBeVisible();
      const left = screen.getAllByRole("article");
      expect(left).toHaveLength(1);
      expect(within(left[0]).getByText("a@example.com")).toBeVisible();
      expect(within(left[0]).getByRole("progressbar", { name: "Asking Google" })).toBeVisible();

      answerPoll(jsonResponse(200, proposalDto({ id: "a", state: "EXECUTED", latestAction: action })));
      const status = await screen.findByText("Done. The licence is released; Google confirmed it.");
      expect(status.closest('[role="status"]')).toHaveClass("MuiAlert-colorSuccess");
      await waitFor(() => expect(screen.queryAllByRole("article")).toHaveLength(0));
    });

    it("tells the dialog the plan the session declared", async () => {
      serve(two());
      renderAt(
        "/home",
        <WithBilling billing={null}>
          <AgentPanel jobId="job-1" status="COMPLETE" planType="ANNUAL_COMMITMENT" renewalDate="2027-03-01" pollMs={1} />
        </WithBilling>,
      );
      await userEvent.click(within((await screen.findAllByRole("article"))[0]).getByRole("button", { name: "Approve" }));
      expect(await screen.findByText(/until renewal on 1 March 2027/)).toBeVisible();
    });
  });

  describe("approve all", () => {
    const withReleases = (over: Partial<HomeDto> = {}) =>
      homeDto({
        actionsEnabled: true,
        proposals: [proposalDto({ id: "a", primaryEmail: "a@example.com" }), proposalDto({ id: "b", primaryEmail: "b@example.com", monthlyMinor: 720 })],
        proposalCount: 3,
        releaseCount: 2,
        releaseMonthlyMinor: 2160,
        ...over,
      });
    const open = [
      proposalDto({ id: "a", primaryEmail: "a@example.com" }),
      proposalDto({ id: "b", primaryEmail: "b@example.com", monthlyMinor: 720 }),
      proposalDto({ id: "s", kind: "SUSPEND_USER", primaryEmail: "s@example.com", monthlyMinor: null, currency: null, realisable: "NONE" }),
    ];
    const running = (id: string) => proposalDto({ id, state: "APPROVED" });

    it.each([
      ["with two releases and actions on", withReleases(), true],
      ["with one release only", withReleases({ releaseCount: 1, openReleaseCount: 1 }), false],
      ["with one priced release and one unpriced", withReleases({ releaseCount: 1, openReleaseCount: 2 }), true],
      ["with actions off", withReleases({ actionsEnabled: false }), false],
    ])("the button is there only when it should be: %s", async (_name, home, shown) => {
      serve(home);
      renderPanel();
      await screen.findByRole("heading", { name: "What I propose" });
      const button = screen.queryByRole("button", { name: "Approve all releases" });
      if (shown) {
        expect(button).toBeVisible();
        // Beside "See all", not under it.
        expect(button!.parentElement).toContainElement(screen.getByRole("link", { name: "See all 3" }));
      } else expect(button).toBeNull();
    });

    it("names no count the dialog could contradict: Home counts priced releases, the dialog lists every open one", async () => {
      const unpriced = proposalDto({ id: "u", primaryEmail: "u@example.com", monthlyMinor: null, currency: null, provenance: null, realisable: "NONE" });
      serve(withReleases(), (url) =>
        url === "/api/v1/agent/proposals?state=PROPOSED&size=200" ? jsonResponse(200, [...open, unpriced]) : new Response(null, { status: 404 }),
      );
      renderPanel();
      const button = await screen.findByRole("button", { name: "Approve all releases" });
      expect(button).not.toHaveTextContent(/\d/);
      await userEvent.click(button);
      const dialog = await screen.findByRole("dialog", { name: "Approve all 3 releases?" });
      expect(within(dialog).getByText(/u@example.com/)).toBeVisible();
      expect(within(dialog).getByRole("button", { name: "Release 3 licences" })).toBeVisible();
    });

    it("is part of the paid plan on a free domain: it opens the plan and loads nothing", async () => {
      serve(withReleases());
      renderPanel({ locked: true });
      expect(await screen.findByRole("button", { name: "Approve all releases, part of WorkspaceRadar Paid" })).toBeVisible();
      expect(proposalCalls()).toHaveLength(0);
    });

    it("lists the open releases only, approves exactly those ids, waits, and counts what Google answered", async () => {
      let polls = 0;
      let approvedBody: unknown = null;
      let letRunnerFinish: () => void = () => {};
      const runnerBusy = new Promise<void>((resolve) => (letRunnerFinish = resolve));
      serve(withReleases(), async (url, init) => {
        if (url === "/api/v1/agent/proposals?state=PROPOSED&size=200") return jsonResponse(200, open);
        if (url === "/api/v1/agent/proposals/approve-all") {
          approvedBody = JSON.parse(String(init?.body));
          return jsonResponse(200, { approved: ["a", "b"], refused: [], grantUrl: null });
        }
        if (url === "/api/v1/agent/proposals?state=APPROVED&size=200") {
          polls += 1;
          if (polls === 1) await runnerBusy;
          // Still running at the first look, finished at the second.
          return jsonResponse(200, polls < 2 ? [running("a"), running("b")] : []);
        }
        if (url === "/api/v1/agent/actions?page=0&size=200") {
          return jsonResponse(200, [
            actionDto({ id: "x1", proposalId: "a", outcome: "DONE" }),
            actionDto({ id: "x2", proposalId: "b", outcome: "SKIPPED_CHANGED", reason: "LICENCE_NOT_ASSIGNED" }),
            // An older, failed attempt at the same proposal, and an action of another proposal: neither counts.
            actionDto({ id: "x0", proposalId: "a", outcome: "FAILED" }),
            actionDto({ id: "x3", proposalId: "zzz", outcome: "FAILED" }),
          ]);
        }
        return new Response(null, { status: 404 });
      });
      renderPanel();
      await userEvent.click(await screen.findByRole("button", { name: "Approve all releases" }));
      const dialog = await screen.findByRole("dialog", { name: "Approve all 2 releases?" });
      expect(within(dialog).getAllByRole("listitem")).toHaveLength(2);
      expect(within(dialog).queryByText(/s@example.com/)).toBeNull();
      expect(within(dialog).getByText("Together: 21.60 EUR a month, for the 2 releases priced in EUR.")).toBeVisible();
      await userEvent.click(within(dialog).getByRole("button", { name: "Release 2 licences" }));
      expect(await screen.findByText(/Working through 2 releases/)).toBeVisible();
      letRunnerFinish();
      expect(await screen.findByText("1 released, 1 skipped, 0 failed.")).toBeVisible();
      expect(approvedBody).toEqual({ ids: ["a", "b"] });
      expect(screen.queryByText(/Working through/)).toBeNull();
      // Home is asked for again when the approvals were taken, and once they have ended.
      await waitFor(() => expect(calls("/api/v1/agent/home")).toHaveLength(3));
      expect(polls).toBe(2);
    });

    it("counts an unconfirmed release once, as unconfirmed, never also as waiting", async () => {
      serve(withReleases(), (url) => {
        if (url === "/api/v1/agent/proposals?state=PROPOSED&size=200") return jsonResponse(200, open);
        if (url === "/api/v1/agent/proposals/approve-all") {
          return jsonResponse(200, { approved: ["a", "b"], refused: [{ id: "c", reason: "ALREADY_DECIDED" }], grantUrl: null });
        }
        // What the backend leaves behind: "a" stays APPROVED with the hold UNKNOWN_OUTCOME and an
        // UNKNOWN_OUTCOME action; "b" is held by the rate limit and has no action yet.
        if (url === "/api/v1/agent/proposals?state=APPROVED&size=200") {
          return jsonResponse(200, [
            proposalDto({ id: "a", state: "APPROVED", holdReason: "UNKNOWN_OUTCOME" }),
            proposalDto({ id: "b", state: "APPROVED", holdReason: "RATE_LIMITED" }),
          ]);
        }
        if (url === "/api/v1/agent/actions?page=0&size=200") return jsonResponse(200, [actionDto({ proposalId: "a", outcome: "UNKNOWN_OUTCOME" })]);
        return new Response(null, { status: 404 });
      });
      renderPanel();
      await userEvent.click(await screen.findByRole("button", { name: "Approve all releases" }));
      await userEvent.click(await screen.findByRole("button", { name: "Release 2 licences" }));
      const text = await screen.findByText("0 released, 0 skipped, 0 failed, 1 unconfirmed, 1 waiting. 1 not approved: already decided.");
      expect(text.closest('[role="status"]')).toHaveClass("MuiAlert-colorWarning");
    });

    it("offers no permission link: only releases are sent, and a release never needs it", async () => {
      serve(withReleases(), (url) => {
        if (url === "/api/v1/agent/proposals?state=PROPOSED&size=200") return jsonResponse(200, open);
        if (url === "/api/v1/agent/proposals/approve-all") return jsonResponse(200, { approved: ["a"], refused: [], grantUrl: "/oauth2/grant?return=%2Fhome" });
        if (url.startsWith("/api/v1/agent/proposals?state=APPROVED")) return jsonResponse(200, []);
        if (url.startsWith("/api/v1/agent/actions")) return jsonResponse(200, [actionDto({ proposalId: "a" })]);
        return new Response(null, { status: 404 });
      });
      renderPanel();
      await userEvent.click(await screen.findByRole("button", { name: "Approve all releases" }));
      await userEvent.click(await screen.findByRole("button", { name: "Release 2 licences" }));
      expect(await screen.findByText("1 released, 0 skipped, 0 failed.")).toBeVisible();
      expect(screen.queryByRole("link", { name: "Allow in Google" })).toBeNull();
    });

    it("reads a 402 as part of the paid plan, and a refusal of everything as nothing approved", async () => {
      serve(withReleases(), (url) => {
        if (url === "/api/v1/agent/proposals?state=PROPOSED&size=200") return jsonResponse(200, open);
        return jsonResponse(402, { reason: "PAID_FEATURE" });
      });
      renderPanel();
      await userEvent.click(await screen.findByRole("button", { name: "Approve all releases" }));
      await userEvent.click(await screen.findByRole("button", { name: "Release 2 licences" }));
      expect(await screen.findByText("Part of WorkspaceRadar Paid.")).toBeVisible();
      expect(screen.queryByRole("dialog")).toBeNull();
      expect(calls("/api/v1/agent/actions")).toHaveLength(0);

      serve(withReleases(), (url) => {
        if (url === "/api/v1/agent/proposals?state=PROPOSED&size=200") return jsonResponse(200, open);
        if (url !== "/api/v1/agent/proposals/approve-all") return new Response(null, { status: 404 });
        return jsonResponse(200, { approved: [], refused: [{ id: "a", reason: "ACTIONS_UNAVAILABLE" }, { id: "b", reason: "ACTIONS_UNAVAILABLE" }], grantUrl: null });
      });
      await userEvent.click(screen.getByRole("button", { name: "Approve all releases" }));
      await userEvent.click(await screen.findByRole("button", { name: "Release 2 licences" }));
      expect(await screen.findByText("Approved actions are switched off right now. Nothing was changed.")).toBeVisible();
    });

    describe("a request whose answer is unclear", () => {
      const approveFails = (status: number, afterwards: () => Response, actions: Response | null = null) =>
        serve(withReleases(), (url) => {
          if (url === "/api/v1/agent/proposals/approve-all") return status === 0 ? Promise.reject(new TypeError("offline")) : new Response(null, { status });
          if (url === "/api/v1/agent/proposals?state=PROPOSED&size=200") {
            afterApprove += 1;
            return afterApprove === 1 ? jsonResponse(200, open) : afterwards();
          }
          if (url === "/api/v1/agent/proposals?state=APPROVED&size=200") return jsonResponse(200, []);
          if (url.startsWith("/api/v1/agent/actions") && actions) return actions.clone();
          return new Response(null, { status: 404 });
        });
      let afterApprove = 0;
      beforeEach(() => (afterApprove = 0));

      async function pressApprove() {
        renderPanel();
        await userEvent.click(await screen.findByRole("button", { name: "Approve all releases" }));
        await userEvent.click(await screen.findByRole("button", { name: "Release 2 licences" }));
      }

      it.each([[502], [0]])("after %s, every id still open: nothing was approved, and Home is read again", async (status) => {
        approveFails(status, () => jsonResponse(200, open));
        await pressApprove();
        expect(await screen.findByText("That didn't go through, so nothing was approved. Try again.")).toBeVisible();
        await waitFor(() => expect(calls("/api/v1/agent/home")).toHaveLength(2));
      });

      it("the approval did land: says what came of it, never that nothing was approved", async () => {
        approveFails(502, () => jsonResponse(200, []), jsonResponse(200, [actionDto({ proposalId: "a" }), actionDto({ id: "x", proposalId: "b" })]));
        await pressApprove();
        expect(await screen.findByText("2 released, 0 skipped, 0 failed.")).toBeVisible();
        expect(screen.queryByText(/nothing was approved/i)).toBeNull();
      });

      it("part of it landed: says how many did not", async () => {
        approveFails(500, () => jsonResponse(200, [open[1]]), jsonResponse(200, [actionDto({ proposalId: "a" })]));
        await pressApprove();
        expect(await screen.findByText("1 released, 0 skipped, 0 failed. 1 not approved.")).toBeVisible();
      });

      it("the proposals can't be read either: says it doesn't know, and Home is read again", async () => {
        approveFails(502, () => new Response(null, { status: 500 }));
        await pressApprove();
        const text = await screen.findByText("I couldn't confirm whether these were approved. Check under Activity before you approve them again.");
        expect(text.closest('[role="status"]')).toHaveClass("MuiAlert-colorWarning");
        expect(screen.queryByText(/nothing was approved/i)).toBeNull();
        await waitFor(() => expect(calls("/api/v1/agent/home")).toHaveLength(2));
      });
    });

    it("drops the approved cards as soon as the server took them, then reads Home again at the end", async () => {
      let letRunnerFinish: () => void = () => {};
      const runnerBusy = new Promise<void>((resolve) => (letRunnerFinish = resolve));
      serve(withReleases(), async (url) => {
        if (url === "/api/v1/agent/proposals?state=PROPOSED&size=200") return jsonResponse(200, open);
        if (url === "/api/v1/agent/proposals/approve-all") return jsonResponse(200, { approved: ["a", "b"], refused: [], grantUrl: null });
        if (url === "/api/v1/agent/proposals?state=APPROVED&size=200") {
          await runnerBusy;
          return jsonResponse(200, []);
        }
        if (url.startsWith("/api/v1/agent/actions")) return jsonResponse(200, [actionDto({ proposalId: "a" }), actionDto({ id: "x", proposalId: "b" })]);
        return new Response(null, { status: 404 });
      });
      renderPanel();
      await userEvent.click(await screen.findByRole("button", { name: "Approve all releases" }));
      await userEvent.click(await screen.findByRole("button", { name: "Release 2 licences" }));
      expect(await screen.findByText(/Working through 2 releases/)).toBeVisible();
      await waitFor(() => expect(calls("/api/v1/agent/home")).toHaveLength(2));
      letRunnerFinish();
      expect(await screen.findByText("2 released, 0 skipped, 0 failed.")).toBeVisible();
      await waitFor(() => expect(calls("/api/v1/agent/home")).toHaveLength(3));
    });

    it("Esc on the dialog puts focus back on the button that opened it, which a browser blurred when it was disabled for the load", async () => {
      let letListLoad: () => void = () => {};
      const listLoads = new Promise<void>((resolve) => (letListLoad = resolve));
      serve(withReleases(), async (url) => {
        if (url === "/api/v1/agent/proposals?state=PROPOSED&size=200") {
          await listLoads;
          return jsonResponse(200, open);
        }
        return new Response(null, { status: 404 });
      });
      renderPanel();
      await userEvent.click(await screen.findByRole("button", { name: "Approve all releases" }));
      await waitFor(() => expect(screen.getByRole("button", { name: "Approve all releases" })).toBeDisabled());
      // jsdom keeps focus on a button that goes disabled; Chromium drops it to <body>, which is what this is about.
      const elsewhere = document.body.appendChild(document.createElement("button"));
      elsewhere.focus();
      elsewhere.remove();
      expect(document.activeElement).toBe(document.body);
      letListLoad();
      await screen.findByRole("dialog");
      await userEvent.keyboard("{Escape}");
      await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
      await waitFor(() => expect(screen.getByRole("button", { name: "Approve all releases" })).toHaveFocus());
    });

    it("focus moves to the progress, then to the result: the dialog and the disabled button had it", async () => {
      let letRunnerFinish: () => void = () => {};
      const runnerBusy = new Promise<void>((resolve) => (letRunnerFinish = resolve));
      serve(withReleases(), async (url) => {
        if (url === "/api/v1/agent/proposals?state=PROPOSED&size=200") return jsonResponse(200, open);
        if (url === "/api/v1/agent/proposals/approve-all") return jsonResponse(200, { approved: ["a"], refused: [], grantUrl: null });
        if (url === "/api/v1/agent/proposals?state=APPROVED&size=200") {
          await runnerBusy;
          return jsonResponse(200, []);
        }
        if (url.startsWith("/api/v1/agent/actions")) return jsonResponse(200, [actionDto({ proposalId: "a" })]);
        return new Response(null, { status: 404 });
      });
      renderPanel();
      await userEvent.click(await screen.findByRole("button", { name: "Approve all releases" }));
      await userEvent.click(await screen.findByRole("button", { name: "Release 2 licences" }));
      const working = (await screen.findByText(/Working through 1 release/)).closest('[role="status"]');
      await waitFor(() => expect(working).toHaveFocus());
      letRunnerFinish();
      const result = (await screen.findByText("1 released, 0 skipped, 0 failed.")).closest('[role="status"]');
      await waitFor(() => expect(result).toHaveFocus());
    });

    it("nothing released is not flagged as a success", async () => {
      serve(withReleases(), (url) => {
        if (url === "/api/v1/agent/proposals?state=PROPOSED&size=200") return jsonResponse(200, open);
        if (url === "/api/v1/agent/proposals/approve-all") return jsonResponse(200, { approved: ["a", "b"], refused: [], grantUrl: null });
        if (url === "/api/v1/agent/proposals?state=APPROVED&size=200") return jsonResponse(200, []);
        if (url.startsWith("/api/v1/agent/actions")) {
          return jsonResponse(200, [actionDto({ proposalId: "a", outcome: "SKIPPED_CHANGED" }), actionDto({ id: "x", proposalId: "b", outcome: "SKIPPED_CHANGED" })]);
        }
        return new Response(null, { status: 404 });
      });
      renderPanel();
      await userEvent.click(await screen.findByRole("button", { name: "Approve all releases" }));
      await userEvent.click(await screen.findByRole("button", { name: "Release 2 licences" }));
      const text = await screen.findByText("0 released, 2 skipped, 0 failed.");
      expect(text.closest('[role="status"]')).toHaveClass("MuiAlert-colorInfo");
    });

    it("a refusal says what to do: signing in, the session, or the upgrade", async () => {
      const refusing = (answer: () => Response) =>
        serve(withReleases(), (url) => (url === "/api/v1/agent/proposals?state=PROPOSED&size=200" ? jsonResponse(200, open) : url === "/api/v1/agent/proposals/approve-all" ? answer() : new Response(null, { status: 404 })));
      const press = async () => {
        await userEvent.click(await screen.findByRole("button", { name: "Approve all releases" }));
        await userEvent.click(await screen.findByRole("button", { name: "Release 2 licences" }));
      };
      refusing(() => jsonResponse(409, { reason: "SIGN_IN_AGAIN" }));
      const { unmount } = renderPanel();
      await press();
      expect(await screen.findByText("Another admin has connected this domain since you signed in. Signing in again makes you the connected admin in their place.")).toBeVisible();
      expect(screen.getByRole("link", { name: "Sign in again" })).toHaveAttribute("href", "/oauth2/authorize");
      unmount();

      refusing(() => jsonResponse(200, { approved: [], refused: [{ id: "a", reason: "SIGN_IN_AGAIN" }, { id: "b", reason: "SIGN_IN_AGAIN" }], grantUrl: null }));
      const insideTheLock = renderPanel();
      await press();
      expect(await screen.findByRole("link", { name: "Sign in again" })).toHaveAttribute("href", "/oauth2/authorize");
      insideTheLock.unmount();

      refusing(() => new Response(null, { status: 401 }));
      const second = renderPanel();
      await press();
      expect(await screen.findByText("Your session has ended, so nothing was approved. Reload the page to sign in again.")).toBeVisible();
      second.unmount();

      refusing(() => jsonResponse(402, { reason: "PAID_FEATURE" }));
      renderPanel();
      await press();
      expect(await screen.findByText("Part of WorkspaceRadar Paid.")).toBeVisible();
      expect(screen.getByRole("button", { name: "Upgrade" })).toBeVisible();
    });

    it("says when more are open than one approval can take, and approves exactly the ones it lists", async () => {
      const full = Array.from({ length: 200 }, (_, i) => proposalDto({ id: `r${i}`, primaryEmail: `r${i}@example.com` }));
      serve(withReleases(), (url) => (url === "/api/v1/agent/proposals?state=PROPOSED&size=200" ? jsonResponse(200, full) : new Response(null, { status: 404 })));
      renderPanel();
      await userEvent.click(await screen.findByRole("button", { name: "Approve all releases" }));
      const dialog = await screen.findByRole("dialog", { name: "Approve these 200 releases?" });
      expect(within(dialog).getByText("More are open than fit in one approval. Approve these, then come back for the rest.")).toBeVisible();
      expect(within(dialog).getByRole("button", { name: "Release 200 licences" })).toBeVisible();
    }, 30_000);

    it("says nothing was approved when the request was refused, and when every id was refused", async () => {
      serve(withReleases(), (url) => {
        if (url === "/api/v1/agent/proposals?state=PROPOSED&size=200") return jsonResponse(200, open);
        return new Response(null, { status: 429 });
      });
      renderPanel();
      await userEvent.click(await screen.findByRole("button", { name: "Approve all releases" }));
      await userEvent.click(await screen.findByRole("button", { name: "Release 2 licences" }));
      expect(await screen.findByText("Nothing was approved. Try again in a minute.")).toBeVisible();

      serve(withReleases(), (url) => {
        if (url === "/api/v1/agent/proposals?state=PROPOSED&size=200") return jsonResponse(200, open);
        if (url !== "/api/v1/agent/proposals/approve-all") return new Response(null, { status: 404 });
        return jsonResponse(200, { approved: [], refused: [{ id: "a", reason: "EXPIRED" }, { id: "b", reason: "NEW_REASON" }], grantUrl: null });
      });
      await userEvent.click(screen.getByRole("button", { name: "Approve all releases" }));
      await userEvent.click(await screen.findByRole("button", { name: "Release 2 licences" }));
      expect(await screen.findByText("Nothing was approved. 2 not approved: expired, refused.")).toBeVisible();
    });

    it("says so when the releases do not load or are already gone, and sends nothing", async () => {
      serve(withReleases(), () => new Response(null, { status: 500 }));
      renderPanel();
      await userEvent.click(await screen.findByRole("button", { name: "Approve all releases" }));
      expect(await screen.findByText("The releases didn't load. Nothing was approved. Try again in a minute.")).toBeVisible();

      serve(withReleases(), (url) => (url.startsWith("/api/v1/agent/proposals?state=PROPOSED") ? jsonResponse(200, [open[2]]) : new Response(null, { status: 500 })));
      await userEvent.click(screen.getByRole("button", { name: "Approve all releases" }));
      expect(await screen.findByText("There is nothing to release any more.")).toBeVisible();
      expect(calls("/api/v1/agent/proposals/approve-all")).toHaveLength(0);
    });

    it("cancelling the dialog sends nothing", async () => {
      serve(withReleases(), (url) => (url.startsWith("/api/v1/agent/proposals?state=PROPOSED") ? jsonResponse(200, open) : new Response(null, { status: 404 })));
      renderPanel();
      await userEvent.click(await screen.findByRole("button", { name: "Approve all releases" }));
      await userEvent.click(within(await screen.findByRole("dialog")).getByRole("button", { name: "Cancel" }));
      await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
      expect(calls("/api/v1/agent/proposals/approve-all")).toHaveLength(0);
    });

    it("falls back to Activity when the actions could not be read afterwards", async () => {
      serve(withReleases(), (url) => {
        if (url === "/api/v1/agent/proposals?state=PROPOSED&size=200") return jsonResponse(200, open);
        if (url === "/api/v1/agent/proposals/approve-all") return jsonResponse(200, { approved: ["a", "b"], refused: [], grantUrl: null });
        if (url.startsWith("/api/v1/agent/proposals?state=APPROVED")) return jsonResponse(200, []);
        return new Response(null, { status: 500 });
      });
      renderPanel();
      await userEvent.click(await screen.findByRole("button", { name: "Approve all releases" }));
      await userEvent.click(await screen.findByRole("button", { name: "Release 2 licences" }));
      expect(await screen.findByText("Approved 2 releases. What came of each will show under Activity.")).toBeVisible();
    });

    it("stops waiting when the panel goes away", async () => {
      let resolvePoll: (r: Response) => void = () => {};
      serve(withReleases(), (url) => {
        if (url === "/api/v1/agent/proposals?state=PROPOSED&size=200") return jsonResponse(200, open);
        if (url === "/api/v1/agent/proposals/approve-all") return jsonResponse(200, { approved: ["a", "b"], refused: [], grantUrl: null });
        if (url.startsWith("/api/v1/agent/proposals?state=APPROVED")) return new Promise<Response>((resolve) => (resolvePoll = resolve)) as unknown as Response;
        return new Response(null, { status: 404 });
      });
      const { unmount } = renderPanel();
      await userEvent.click(await screen.findByRole("button", { name: "Approve all releases" }));
      await userEvent.click(await screen.findByRole("button", { name: "Release 2 licences" }));
      await waitFor(() => expect(proposalCalls().filter(([u]) => String(u).includes("state=APPROVED"))).toHaveLength(1));
      unmount();
      resolvePoll(jsonResponse(200, []));
      await new Promise((r) => setTimeout(r, 20));
      expect(calls("/api/v1/agent/actions")).toHaveLength(0);
    });
  });

  describe("done recently", () => {
    it("is shown under the proposals when the agent has done something, and not otherwise", async () => {
      serve(homeDto({ recentActions: [actionDto()] }));
      renderPanel();
      expect(await screen.findByRole("heading", { name: "Done recently" })).toBeVisible();
      expect(screen.getByText("Released the Business Standard licence")).toBeVisible();
    });

    it("is absent with nothing done", async () => {
      serve(homeDto());
      renderPanel();
      await screen.findByRole("heading", { name: "What I propose" });
      expect(screen.queryByRole("heading", { name: "Done recently" })).toBeNull();
    });

    it("asks for Home again after an undo", async () => {
      serve(homeDto({ recentActions: [actionDto()] }), (url) =>
        url.endsWith("/undo")
          ? jsonResponse(200, { proposal: proposalDto({ id: "u", kind: "REASSIGN_LICENCE", state: "EXECUTED", latestAction: { id: "z", outcome: "DONE", reason: null, startedAt: "x", finishedAt: "y" } }), grantUrl: null })
          : new Response(null, { status: 404 }),
      );
      renderPanel();
      await userEvent.click(await screen.findByRole("button", { name: /^Undo: Released/ }));
      await userEvent.click(await screen.findByRole("button", { name: "Re-assign licence" }));
      expect(await screen.findByText("Done. The licence is assigned again; Google confirmed it.")).toBeVisible();
      await waitFor(() => expect(calls("/api/v1/agent/home")).toHaveLength(2));
    });
  });

  describe("coming back from Google's permission screen", () => {
    it("says the permission was granted, and nothing about approvals when none is waiting", async () => {
      serve(homeDto());
      renderPanel({ path: "/home?granted=1" });
      expect(await screen.findByText("Permission granted.")).toBeVisible();
      expect(screen.queryByText(/running now/)).toBeNull();
    });

    it("says approvals are running only when one is waiting and able to run", async () => {
      const held = (holdReason: HoldReason | null) => proposalDto({ id: "s", kind: "SUSPEND_USER", state: "APPROVED", holdReason });
      serve(homeDto({ canSuspend: true }), approvedRead([held("SCOPE_REQUIRED")]));
      const { unmount } = renderPanel({ path: "/home?granted=1" });
      expect(await screen.findByText("Permission granted. Waiting approvals are running now.")).toBeVisible();
      unmount();
      serve(homeDto({ canSuspend: true }), approvedRead([held("RATE_LIMITED")]));
      renderPanel({ path: "/home?granted=1" });
      expect(await screen.findByText(/I make at most 50 changes a day/)).toBeVisible();
      expect(screen.getByText("Permission granted.")).toBeVisible();
    });

    it("offers the permission again after it failed, back to the same proposal", async () => {
      serve(homeDto(), () => new Response(null, { status: 404 }));
      renderPanel({ path: "/home?proposal=p9&grant_error=cancelled", openProposalId: "p9" });
      expect(await screen.findByText("Google's permission screen was closed. Nothing changed.")).toBeVisible();
      expect(screen.getByRole("link", { name: "Allow in Google" })).toHaveAttribute("href", "/oauth2/grant?return=%2Fhome%3Fproposal%3Dp9");
    });

    it("offers the permission again without a proposal, back to Home", async () => {
      serve(homeDto());
      renderPanel({ path: "/home?grant_error=failed" });
      expect(await screen.findByText("The permission could not be stored. Try again in a minute.")).toBeVisible();
      expect(screen.getByRole("link", { name: "Allow in Google" })).toHaveAttribute("href", "/oauth2/grant?return=%2Fhome");
    });

    it("says why it was not granted", async () => {
      serve(homeDto());
      renderPanel({ path: "/home?grant_error=wrong_account" });
      expect(await screen.findByText("That was a different Google account. Grant the permission from the account that connected this domain.")).toBeVisible();
    });

    it("says nothing without the parameter", async () => {
      serve(homeDto());
      renderPanel();
      await screen.findByRole("heading", { name: "What I propose" });
      expect(screen.queryByText(/Permission granted/)).toBeNull();
    });
  });

  describe("a proposal opened by its link", () => {
    it("brings the card into view and focuses it", async () => {
      const scrollIntoView = vi.fn();
      Element.prototype.scrollIntoView = scrollIntoView;
      serve(homeDto({ proposals: [proposalDto({ id: "a" }), proposalDto({ id: "b", primaryEmail: "b@example.com" })], proposalCount: 2 }));
      renderPanel({ openProposalId: "b" });
      await waitFor(() => expect(document.activeElement).toHaveAttribute("id", "proposal-b"));
      expect(scrollIntoView).toHaveBeenCalled();
      expect(proposalCalls()).toHaveLength(0);
    });

    it("finds one Home doesn't list and shows it first", async () => {
      // Open means not expired by the clock, so its expiry sits far ahead: the fixture's default date
      // (2026-11-09) has passed, and the panel then rightly calls the proposal gone.
      const deep: ProposalDto = proposalDto({ id: "deep", primaryEmail: "deep@example.com", expiresAt: "2999-01-01T00:00:00Z" });
      serve(homeDto({ proposalCount: 7 }), (url) => (url === "/api/v1/agent/proposals/deep" ? jsonResponse(200, deep) : new Response(null, { status: 404 })));
      renderPanel({ openProposalId: "deep" });
      expect(await screen.findByText("The proposal you opened:")).toBeVisible();
      const cards = screen.getAllByRole("article");
      expect(within(cards[0]).getByText("deep@example.com")).toBeVisible();
      await waitFor(() => expect(document.activeElement).toHaveAttribute("id", "proposal-deep"));
    });

    it.each([
      ["it is gone", new Response(null, { status: 404 })],
      ["it was declined", proposalDto({ id: "x", state: "DECLINED" })],
      ["it expired", proposalDto({ id: "x", state: "EXPIRED" })],
      ["it is snoozed", proposalDto({ id: "x", state: "PROPOSED", snoozedUntil: "2999-01-01" })],
    ])("says it is no longer open when %s", async (_name, answer) => {
      serve(homeDto(), (url) => (url === "/api/v1/agent/proposals/x" ? (answer instanceof Response ? answer.clone() : jsonResponse(200, answer)) : new Response(null, { status: 404 })));
      renderPanel({ openProposalId: "x" });
      expect(await screen.findByText("That proposal is no longer open: it was decided, snoozed or has expired.")).toBeVisible();
    });

    it("says what came of one that has run, not that it is no longer open", async () => {
      const ran = proposalDto({ id: "x", state: "EXECUTED", latestAction: { id: "a", outcome: "DONE", reason: null, startedAt: "s", finishedAt: "f" } });
      serve(homeDto(), (url) => (url === "/api/v1/agent/proposals/x" ? jsonResponse(200, ran) : new Response(null, { status: 404 })));
      renderPanel({ openProposalId: "x" });
      expect(await screen.findByText("Done. The licence is released; Google confirmed it.")).toBeVisible();
      expect(screen.queryByText(/no longer open/)).toBeNull();
    });

    it("a lookup that failed says so: it says nothing about the proposal", async () => {
      serve(homeDto(), (url) => (url === "/api/v1/agent/proposals/x" ? new Response(null, { status: 500 }) : new Response(null, { status: 404 })));
      renderPanel({ openProposalId: "x" });
      expect(await screen.findByText("That proposal didn't load. Reload the page, or look for it under Activity.")).toBeVisible();
      expect(screen.queryByText(/no longer open/)).toBeNull();
    });

    it("back from granting: the hold left on the row is over, so it waits for the run and says how it ended", async () => {
      const held = proposalDto({ id: "s", kind: "SUSPEND_USER", primaryEmail: "s@example.com", state: "APPROVED", holdReason: "SCOPE_REQUIRED" });
      const ran = proposalDto({ ...held, state: "EXECUTED", holdReason: null, withdrawable: false, latestAction: { id: "a", outcome: "DONE", reason: null, startedAt: "s", finishedAt: "f" } });
      let reads = 0;
      serve(homeDto({ canSuspend: true }), (url) => {
        if (url === HOME_APPROVED_READ) return jsonResponse(200, [held]);
        if (url === "/api/v1/agent/proposals/s") return jsonResponse(200, ++reads <= 2 ? held : ran);
        return new Response(null, { status: 404 });
      });
      renderPanel({ path: "/home?proposal=s&granted=1", openProposalId: "s" });
      expect(await screen.findByText("The proposal you opened:")).toBeVisible();
      expect(screen.queryByText(/no longer open/)).toBeNull();
      expect(screen.queryByRole("link", { name: "Allow in Google" })).toBeNull();
      expect(await screen.findByText("Done. The account is suspended; Google confirmed it.")).toBeVisible();
    });

    it("an approval that is held for something else opens on its reason, and only once on the page", async () => {
      const held = proposalDto({ id: "s", primaryEmail: "s@example.com", state: "APPROVED", holdReason: "RATE_LIMITED" });
      serve(homeDto({ proposals: [] }), (url) => {
        if (url === HOME_APPROVED_READ) return jsonResponse(200, [held]);
        if (url === "/api/v1/agent/proposals/s") return jsonResponse(200, held);
        return new Response(null, { status: 404 });
      });
      renderPanel({ openProposalId: "s" });
      // Its two reads land in either order, and the card moves when the second does: wait for the one it ends on.
      expect(await screen.findByText("The proposal you opened:")).toBeVisible();
      expect(screen.getByText(/I make at most 50 changes a day/)).toBeVisible();
      expect(screen.getAllByRole("article")).toHaveLength(1);
    });
  });

  describe("approvals still pending", () => {
    const held = proposalDto({ id: "s", kind: "SUSPEND_USER", skuId: null, skuName: null, monthlyMinor: null, currency: null, realisable: "NONE", primaryEmail: "s@example.com", state: "APPROVED", holdReason: "SCOPE_REQUIRED" });

    it("are on Home after a reload: why each waits, the way to grant, and the way to stop it", async () => {
      serve(homeDto(), approvedRead([held]));
      renderPanel();
      expect(await screen.findByRole("heading", { name: "Approved, not finished" })).toBeVisible();
      const card = screen.getByRole("article", { name: "Suspend the account" });
      expect(within(card).getByText("Waiting for Google's permission to suspend users.")).toBeVisible();
      expect(within(card).getByRole("link", { name: "Allow in Google" })).toHaveAttribute("href", "/oauth2/grant?return=%2Fhome%3Fproposal%3Ds");
      expect(within(card).getByRole("button", { name: "Withdraw approval, s@example.com" })).toBeVisible();
      expect(within(card).queryByRole("button", { name: "Approve" })).toBeNull();
      expect(within(card).queryByRole("button", { name: "Not this one" })).toBeNull();
    });

    it("are not there when nothing is pending", async () => {
      serve(homeDto(), approvedRead([]));
      renderPanel();
      await screen.findByRole("heading", { name: "What I propose" });
      expect(screen.queryByRole("heading", { name: "Approved, not finished" })).toBeNull();
    });

    it("cannot be withdrawn once Google may have been asked: an unknown outcome says so and offers nothing", async () => {
      serve(homeDto(), approvedRead([proposalDto({ id: "u", state: "APPROVED", holdReason: "UNKNOWN_OUTCOME", withdrawable: false })]));
      renderPanel();
      expect(await screen.findByText("Google didn't confirm. I'm not retrying; the next scan will tell whether it happened.")).toBeVisible();
      expect(screen.queryByRole("button", { name: /Withdraw approval/ })).toBeNull();
    });

    it("a hold whose permission has since been granted no longer asks for it", async () => {
      serve(homeDto({ canSuspend: true }), approvedRead([held]));
      renderPanel();
      expect(await screen.findByText("Approved. Still working on it; it will show under Activity when done.")).toBeVisible();
      expect(screen.queryByRole("link", { name: "Allow in Google" })).toBeNull();
    });

    it("withdrawing declines it, says so, and asks for Home again", async () => {
      let list = [held];
      let body: unknown = null;
      serve(homeDto(), (url, init) => {
        if (url === HOME_APPROVED_READ) return jsonResponse(200, list);
        if (url === "/api/v1/agent/proposals/s/decision") {
          body = JSON.parse(String(init?.body));
          list = [];
          return new Response(null, { status: 204 });
        }
        return new Response(null, { status: 404 });
      });
      renderPanel();
      await userEvent.click(await screen.findByRole("button", { name: "Withdraw approval, s@example.com" }));
      const text = await screen.findByText("Approval withdrawn. That change won't run.");
      expect(text.closest('[role="status"]')).toHaveClass("MuiAlert-colorSuccess");
      expect(body).toEqual({ decision: "DECLINE", reason: "Approval withdrawn" });
      await waitFor(() => expect(calls("/api/v1/agent/home")).toHaveLength(2));
      expect(screen.queryByRole("article", { name: "Suspend the account" })).toBeNull();
      expect(screen.queryByRole("heading", { name: "Approved, not finished" })).toBeNull();
    });

    it("too late to withdraw: says so, and then what Google answered", async () => {
      const ran = proposalDto({ ...held, state: "EXECUTED", holdReason: null, withdrawable: false, latestAction: { id: "a", outcome: "DONE", reason: null, startedAt: "s", finishedAt: "f" } });
      serve(homeDto(), (url) => {
        if (url === HOME_APPROVED_READ) return jsonResponse(200, [held]);
        if (url === "/api/v1/agent/proposals/s/decision") return jsonResponse(409, { reason: "ALREADY_DECIDED" });
        if (url === "/api/v1/agent/proposals/s") return jsonResponse(200, ran);
        return new Response(null, { status: 404 });
      });
      renderPanel();
      await userEvent.click(await screen.findByRole("button", { name: "Withdraw approval, s@example.com" }));
      expect(await screen.findByText("Done. The account is suspended; Google confirmed it.")).toBeVisible();
      expect(screen.queryByText(/Approval withdrawn/)).toBeNull();
    });

    it("says when they could not be read, rather than looking like none", async () => {
      serve(homeDto(), (url) => (url === HOME_APPROVED_READ ? new Response(null, { status: 500 }) : new Response(null, { status: 404 })));
      renderPanel();
      expect(await screen.findByText(/Your approved changes didn't load/)).toBeVisible();
      expect(screen.getByRole("link", { name: "Activity" })).toHaveAttribute("href", "/activity?tab=proposals");
    });

    it("a long list shows the first ten and the rest on request", async () => {
      const many = Array.from({ length: 12 }, (_, i) => proposalDto({ id: `r${i}`, primaryEmail: `r${i}@example.com`, state: "APPROVED", holdReason: "RATE_LIMITED" }));
      serve(homeDto({ proposals: [] }), approvedRead(many));
      renderPanel();
      await screen.findByRole("heading", { name: "Approved, not finished" });
      expect(screen.getAllByRole("button", { name: /^Withdraw approval/ })).toHaveLength(10);
      await userEvent.click(screen.getByRole("button", { name: "Show all 12" }));
      expect(screen.getAllByRole("button", { name: /^Withdraw approval/ })).toHaveLength(12);
    });
  });

  describe("a refusal the page has stopped listing", () => {
    it("a card kept only by its approval still says the approval was refused as no longer open", async () => {
      const a = proposalDto({ id: "a", primaryEmail: "a@example.com" });
      const b = proposalDto({ id: "b", primaryEmail: "b@example.com" });
      let answerApproval: (r: Response) => void = () => {};
      let homeReads = 0;
      vi.mocked(fetch).mockImplementation(async (input) => {
        const url = String(input);
        if (url.startsWith("/api/v1/agent/home")) {
          homeReads += 1;
          return jsonResponse(200, homeDto({ actionsEnabled: true, proposals: homeReads === 1 ? [a, b] : [b], proposalCount: homeReads === 1 ? 2 : 1 }));
        }
        if (url === "/api/v1/agent/proposals/a/decision") return new Promise<Response>((resolve) => (answerApproval = resolve));
        if (url === "/api/v1/agent/proposals/b/decision") return new Response(null, { status: 204 });
        return new Response(null, { status: 404 });
      });
      renderPanel();
      const [cardA, cardB] = await screen.findAllByRole("article");
      await userEvent.click(within(cardA).getByRole("button", { name: "Approve" }));
      await userEvent.click(within(await screen.findByRole("dialog")).getByRole("button", { name: /Release|Approve/ }));
      // Home is read again while the dialog waits, as a sibling's poll ending does, and the row, expired meanwhile, is no longer listed.
      fireEvent.click(within(cardB).getByRole("button", { name: "Snooze 7 days", hidden: true }));
      await waitFor(() => expect(homeReads).toBeGreaterThanOrEqual(2));
      answerApproval(jsonResponse(409, { reason: "EXPIRED" }));
      expect(await screen.findByText("This proposal expired; it will come back if the situation persists.")).toBeVisible();
    });
  });

  describe("two answers in a row", () => {
    it("keeps both results, naming the seat of each", async () => {
      const a = proposalDto({ id: "a", primaryEmail: "a@example.com" });
      const b = proposalDto({ id: "b", primaryEmail: "b@example.com" });
      serve(homeDto({ proposals: [a, b], proposalCount: 2 }), () => new Response(null, { status: 204 }));
      renderPanel();
      const [cardA, cardB] = await screen.findAllByRole("article");
      await userEvent.click(within(cardA).getByRole("button", { name: "Snooze 7 days" }));
      await screen.findByText("Snoozed for 7 days.");
      await userEvent.click(within(cardB).getByRole("button", { name: "Not this one" }));
      await userEvent.click(within(cardB).getByRole("button", { name: "Decline" }));
      expect(await screen.findByText("Declined. I'll keep that in mind.")).toBeVisible();
      expect(screen.getByText("Snoozed for 7 days.")).toBeVisible();
      const newest = screen.getByText("Declined. I'll keep that in mind.").closest('[role="status"]');
      const older = screen.getByText("Snoozed for 7 days.").closest('[role="status"]') as HTMLElement;
      expect(newest).toHaveTextContent("b@example.com");
      expect(older).toHaveTextContent("a@example.com");
      expect(newest?.compareDocumentPosition(older)).toBe(Node.DOCUMENT_POSITION_FOLLOWING);
      expect(newest).toHaveFocus();
    });
  });

  describe("the weekly briefing switch", () => {
    it("switches on and says when the first briefing goes", async () => {
      serve(homeDto(), (url, init) =>
        url === "/api/v1/agent/routines/WEEKLY_BRIEFING" && init?.method === "PUT"
          ? jsonResponse(200, routineDto({ enabled: true, recipient: "admin@example.com", firstSendSoon: true, nextRunAt: "2026-10-28T18:15:00Z" }))
          : new Response(null, { status: 404 }),
      );
      renderPanel();
      const toggle = await screen.findByRole("switch", { name: "Weekly briefing" });
      expect(toggle).not.toBeChecked();
      await userEvent.click(toggle);
      expect(await screen.findByText("First briefing within 15 minutes, to admin@example.com")).toBeVisible();
      expect(screen.getByRole("switch", { name: "Weekly briefing" })).toBeChecked();
      const put = calls("/api/v1/agent/routines/WEEKLY_BRIEFING")[0];
      expect(JSON.parse(String(put[1]?.body))).toEqual({ enabled: true });
    });

    it("shows the next run of a briefing already on, and switches it off", async () => {
      serve(homeDto({ routines: [routineDto({ enabled: true, recipient: "admin@example.com", nextRunAt: "2026-11-02T07:00:00Z" })] }), (_url, init) =>
        init?.method ? jsonResponse(200, routineDto({ enabled: false })) : new Response(null, { status: 404 }),
      );
      renderPanel();
      // 07:00 UTC is 08:00 in Berlin, the tenant's zone, whatever zone the browser is in.
      expect(await screen.findByText("Next: Monday 2 November at 08:00 CET, to admin@example.com")).toBeVisible();
      await userEvent.click(screen.getByRole("switch", { name: "Weekly briefing" }));
      await waitFor(() => expect(screen.getByRole("switch", { name: "Weekly briefing" })).not.toBeChecked());
      expect(screen.queryByText(/^Next:/)).toBeNull();
    });

    it("states the next run in the tenant's own zone, not the browser's", async () => {
      serve(
        homeDto({
          timeZone: "America/New_York",
          routines: [routineDto({ enabled: true, recipient: "admin@example.com", nextRunAt: "2026-11-02T12:00:00Z" })],
        }),
      );
      renderPanel();
      expect(await screen.findByText(/^Next: Monday 2 November at 07:00 (EST|GMT-5), to admin@example.com$/)).toBeVisible();
    });

    it("is part of the paid plan on a free domain", async () => {
      serve(homeDto());
      renderPanel({ locked: true });
      expect(await screen.findByRole("button", { name: "Turn on, part of WorkspaceRadar Paid" })).toBeVisible();
      expect(screen.queryByRole("switch")).toBeNull();
    });

    it("lets a lapsed domain switch a briefing off", async () => {
      serve(homeDto({ routines: [routineDto({ enabled: true, recipient: "admin@example.com" })] }));
      renderPanel({ locked: true });
      expect(await screen.findByRole("switch", { name: "Weekly briefing" })).toBeChecked();
    });

    it("says why the server refused to switch it on", async () => {
      serve(homeDto(), () => jsonResponse(402, { reason: "PAID_FEATURE" }));
      renderPanel();
      await userEvent.click(await screen.findByRole("switch", { name: "Weekly briefing" }));
      expect(await screen.findByText("The weekly briefing is part of WorkspaceRadar Paid.")).toBeVisible();
      expect(screen.getByRole("switch", { name: "Weekly briefing" })).not.toBeChecked();
    });

    it("asks for a fresh sign-in when the server can't tell who to send to", async () => {
      serve(homeDto(), () => jsonResponse(409, { reason: "SIGN_IN_AGAIN" }));
      renderPanel();
      await userEvent.click(await screen.findByRole("switch", { name: "Weekly briefing" }));
      expect(await screen.findByText("Another admin has connected this domain since you signed in. Signing in again makes you the connected admin in their place.")).toBeVisible();
      expect(screen.getByRole("link", { name: "Sign in again" })).toHaveAttribute("href", "/oauth2/authorize");
    });

    it.each([
      ["NO_RENEWAL_DATE", "Add your renewal date in Settings to get the countdown.", true],
      ["RENEWAL_DATE_PASSED", "Your renewal date has passed. Update it in Settings.", true],
      ["PAID_FEATURE", "The weekly briefing is part of WorkspaceRadar Paid.", false],
    ])("says why the switch is off-limits (%s) and what to do", async (reason, text, settings) => {
      serve(homeDto({ routines: [routineDto({ available: false, unavailableReason: reason })] }));
      renderPanel();
      expect(await screen.findByRole("switch", { name: "Weekly briefing" })).toBeDisabled();
      expect(screen.getByText(text)).toBeVisible();
      if (settings) expect(screen.getByRole("link", { name: "Open Settings" })).toHaveAttribute("href", "/settings");
      else expect(screen.queryByRole("link", { name: "Open Settings" })).toBeNull();
    });

    it("says something even for a reason it doesn't know", async () => {
      serve(homeDto({ routines: [routineDto({ available: false, unavailableReason: "SOMETHING_NEW" })] }));
      renderPanel();
      expect(await screen.findByText("Not available right now.")).toBeVisible();
    });

    it("lets a briefing that is on be switched off, whatever makes it unavailable", async () => {
      serve(homeDto({ routines: [routineDto({ enabled: true, available: false, unavailableReason: "PAID_FEATURE" })] }));
      renderPanel();
      expect(await screen.findByRole("switch", { name: "Weekly briefing" })).toBeEnabled();
    });

    it.each([
      ["NO_RENEWAL_DATE", "Add your renewal date in Settings to get the countdown.", true],
      ["RENEWAL_DATE_PASSED", "Your renewal date has passed. Update it in Settings.", true],
      ["PAID_FEATURE", "The weekly briefing is part of WorkspaceRadar Paid.", false],
    ])("explains a %s refusal", async (reason, text, settings) => {
      serve(homeDto(), () => jsonResponse(409, { reason }));
      renderPanel();
      await userEvent.click(await screen.findByRole("switch", { name: "Weekly briefing" }));
      const alert = await screen.findByRole("alert");
      expect(alert).toHaveTextContent(text);
      if (settings) expect(within(alert).getByRole("link", { name: "Open Settings" })).toHaveAttribute("href", "/settings");
    });

    it("says when the switch didn't save", async () => {
      serve(homeDto(), () => new Response(null, { status: 500 }));
      renderPanel();
      await userEvent.click(await screen.findByRole("switch", { name: "Weekly briefing" }));
      expect(await screen.findByText("That didn't save. Try again in a minute.")).toBeVisible();
    });
  });

  // Scheduled actions spec §5.3, §6: Home's Scheduled section, and approve all with one date.
  describe("scheduled approvals", () => {
    const at = (date: string, dueAt: string) => ({ scheduledFor: date, zone: "Europe/Berlin", dueAt, runBy: "2027-01-01T05:00:00Z", scheduledAt: "2026-11-21T10:00:00Z" });
    const dated = (id: string, email: string, date: string, dueAt: string, over: Partial<ProposalDto> = {}) =>
      proposalDto({ id, primaryEmail: email, state: "APPROVED", decidedAt: "2026-11-21T10:00:00Z", schedule: at(date, dueAt), ...over });
    const OPTIONS = { today: "2026-11-21", earliest: "2026-11-22", latest: "2027-02-19", latestReason: "NINETY_DAYS", beforeRenewal: null, zone: "Europe/Berlin", dueTime: "06:00" };

    it("lists approvals with a date apart from those under way: held first, then the soonest", async () => {
      serve(
        homeDto({ actionsEnabled: true }),
        approvedRead([
          dated("late", "late@example.com", "2026-12-20", "2026-12-20T05:00:00Z"),
          proposalDto({ id: "now", primaryEmail: "now@example.com", state: "APPROVED", holdReason: "RATE_LIMITED" }),
          dated("soon", "soon@example.com", "2026-12-01", "2026-12-01T05:00:00Z"),
          dated("held", "held@example.com", "2026-12-25", "2026-12-25T05:00:00Z", { holdReason: "PLAN_CHANGED" }),
        ]),
      );
      renderPanel();
      const section = (await screen.findByRole("heading", { level: 2, name: "Scheduled" })).closest("section")!;
      expect(within(section).getByText("You approved these for a later date. Nothing changes until then; you can change the date, run one now, or withdraw it.")).toBeVisible();
      const emails = within(section)
        .getAllByRole("article")
        .map((a) => within(a).getByText(/@example.com/).textContent);
      expect(emails).toEqual(["held@example.com", "soon@example.com", "late@example.com"]);
      const underWay = screen.getByRole("heading", { level: 2, name: "Approved, not finished" }).closest("section")!;
      expect(within(underWay).getAllByRole("article")).toHaveLength(1);
      expect(within(underWay).getByText("now@example.com")).toBeVisible();
      // After the approvals under way, before what is proposed.
      const proposals = screen.getByRole("heading", { level: 2, name: "What I propose" });
      expect(underWay.compareDocumentPosition(section) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
      expect(section.compareDocumentPosition(proposals) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    });

    // Final review item 6 (ruling 661): more approvals than one page holds; a scheduled one past the first page is still listed.
    it("reads every page of approvals, so none past the first two hundred is dropped", async () => {
      const first = Array.from({ length: 200 }, (_, i) =>
        proposalDto({ id: `n${i}`, primaryEmail: `n${i}@example.com`, state: "APPROVED", holdReason: "RATE_LIMITED", decidedAt: "2026-11-21T10:00:00Z" }),
      );
      serve(homeDto({ actionsEnabled: true }), (url) => {
        if (url === HOME_APPROVED_READ) return jsonResponse(200, first);
        if (url === "/api/v1/agent/proposals?state=APPROVED&page=1&size=200") return jsonResponse(200, [dated("old", "old@example.com", "2026-12-01", "2026-12-01T05:00:00Z")]);
        return new Response(null, { status: 404 });
      });
      renderPanel();
      const section = (await screen.findByRole("heading", { level: 2, name: "Scheduled" })).closest("section")!;
      expect(within(section).getByText("old@example.com")).toBeVisible();
      expect(calls("/api/v1/agent/proposals?state=APPROVED&page=2")).toHaveLength(0);
    });

    it("shows ten, then the rest on Show all", async () => {
      const rows = Array.from({ length: 12 }, (_, i) => {
        const day = String(i + 1).padStart(2, "0");
        return dated(`d${i}`, `p${i}@example.com`, `2026-12-${day}`, `2026-12-${day}T05:00:00Z`);
      });
      serve(homeDto({ actionsEnabled: true }), approvedRead(rows));
      renderPanel();
      const section = (await screen.findByRole("heading", { level: 2, name: "Scheduled" })).closest("section")!;
      expect(within(section).getAllByRole("article")).toHaveLength(10);
      await userEvent.click(within(section).getByRole("button", { name: "Show all 12" }));
      expect(within(section).getAllByRole("article")).toHaveLength(12);
    });

    it("is there before Home can be read too, with no section when nothing is scheduled", async () => {
      serve(new Response(null, { status: 500 }), (url) => {
        if (url === HOME_APPROVED_READ) return jsonResponse(200, [dated("soon", "soon@example.com", "2026-12-01", "2026-12-01T05:00:00Z")]);
        if (url === "/api/v1/agent/settings") return jsonResponse(200, { timeZone: "Europe/Berlin", namesInEmail: false, agentName: "Radar", actionsEnabled: true, canSuspend: false, suspensionsEnabled: false });
        return new Response(null, { status: 404 });
      });
      renderPanel();
      expect(await screen.findByRole("heading", { level: 2, name: "Scheduled" })).toBeVisible();
      expect(screen.getByText("Scheduled · 1 Dec 2026")).toBeVisible();
      expect(screen.queryByRole("heading", { name: "Approved, not finished" })).toBeNull();
    });

    it("moves a card approved for a date from what is proposed to Scheduled, saying so", async () => {
      let approvedNow: ProposalDto[] = [];
      serve(homeDto({ actionsEnabled: true }), (url, init) => {
        if (url === HOME_APPROVED_READ) return jsonResponse(200, approvedNow);
        if (url === "/api/v1/agent/schedule-options") return jsonResponse(200, OPTIONS);
        if (url === "/api/v1/agent/proposals/p1/decision" && init?.method === "POST") {
          approvedNow = [dated("p1", "alex@example.com", "2026-12-15", "2026-12-15T05:00:00Z")];
          return jsonResponse(200, { proposal: approvedNow[0], grantUrl: null });
        }
        return new Response(null, { status: 404 });
      });
      renderPanel();
      await userEvent.click(await screen.findByRole("button", { name: "Approve" }));
      const dialog = await screen.findByRole("dialog");
      await userEvent.click(await within(dialog).findByRole("radio", { name: "On a date" }));
      fireEvent.change(within(dialog).getByLabelText("Date"), { target: { value: "2026-12-15" } });
      await userEvent.click(within(dialog).getByRole("button", { name: "Schedule release" }));
      const section = (await screen.findByRole("heading", { level: 2, name: "Scheduled" })).closest("section")!;
      expect(within(section).getByText("alex@example.com")).toBeVisible();
      expect(screen.getByText("Scheduled. I'll release this on Tuesday 15 December 2026 at 06:00 (Europe/Berlin). Nothing changes until then.")).toBeVisible();
    });

    it("approves all for one date, waits for no runner, and says how many and when", async () => {
      let body: unknown = null;
      serve(
        homeDto({
          actionsEnabled: true,
          proposals: [proposalDto({ id: "a", primaryEmail: "a@example.com" }), proposalDto({ id: "b", primaryEmail: "b@example.com" })],
          proposalCount: 2,
          releaseCount: 2,
          releaseMonthlyMinor: 2880,
        }),
        (url, init) => {
          if (url === "/api/v1/agent/proposals?state=PROPOSED&size=200") return jsonResponse(200, [proposalDto({ id: "a" }), proposalDto({ id: "b" })]);
          if (url === "/api/v1/agent/schedule-options") return jsonResponse(200, OPTIONS);
          if (url === "/api/v1/agent/proposals/approve-all") {
            body = JSON.parse(String(init?.body));
            return jsonResponse(200, { approved: ["a"], refused: [{ id: "b", reason: "SCHEDULE_FULL" }], grantUrl: null });
          }
          return url === HOME_APPROVED_READ ? jsonResponse(200, []) : new Response(null, { status: 404 });
        },
      );
      renderPanel();
      await userEvent.click(await screen.findByRole("button", { name: "Approve all releases" }));
      const dialog = await screen.findByRole("dialog", { name: "Approve all 2 releases?" });
      await userEvent.click(await within(dialog).findByRole("radio", { name: "On a date" }));
      fireEvent.change(within(dialog).getByLabelText("Date"), { target: { value: "2026-12-15" } });
      await userEvent.click(within(dialog).getByRole("button", { name: "Schedule 2 releases" }));
      expect(await screen.findByText("Scheduled 1 release for Tuesday 15 December 2026. Nothing changes until then. 1 not approved: the date is full.")).toBeVisible();
      expect(body).toEqual({ ids: ["a", "b"], scheduledFor: "2026-12-15" });
      expect(screen.queryByText(/Working through/)).toBeNull();
      expect(calls("/api/v1/agent/proposals?state=APPROVED&size=200")).toHaveLength(0);
      expect(calls("/api/v1/agent/actions")).toHaveLength(0);
    });

    it("says nothing was approved when the date is refused for the whole call", async () => {
      serve(withTwo(), (url) => {
        if (url === "/api/v1/agent/proposals?state=PROPOSED&size=200") return jsonResponse(200, [proposalDto({ id: "a" }), proposalDto({ id: "b" })]);
        if (url === "/api/v1/agent/schedule-options") return jsonResponse(200, OPTIONS);
        if (url === "/api/v1/agent/proposals/approve-all") return jsonResponse(400, { error: "DATE_OUT_OF_RANGE" });
        return url === HOME_APPROVED_READ ? jsonResponse(200, []) : new Response(null, { status: 404 });
      });
      renderPanel();
      await userEvent.click(await screen.findByRole("button", { name: "Approve all releases" }));
      const dialog = await screen.findByRole("dialog");
      await userEvent.click(await within(dialog).findByRole("radio", { name: "On a date" }));
      fireEvent.change(within(dialog).getByLabelText("Date"), { target: { value: "2026-12-15" } });
      await userEvent.click(within(dialog).getByRole("button", { name: "Schedule 2 releases" }));
      expect(await screen.findByText("Nothing was approved. That date can't be chosen any more. Nothing was scheduled. Pick another date.")).toBeVisible();
    });

    function withTwo() {
      return homeDto({
        actionsEnabled: true,
        proposals: [proposalDto({ id: "a", primaryEmail: "a@example.com" }), proposalDto({ id: "b", primaryEmail: "b@example.com" })],
        proposalCount: 2,
        releaseCount: 2,
        releaseMonthlyMinor: 2880,
      });
    }

    it("does not say waiting approvals run now after a grant when only scheduled ones wait", async () => {
      serve(homeDto(), approvedRead([dated("soon", "soon@example.com", "2026-12-01", "2026-12-01T05:00:00Z")]));
      renderPanel({ path: "/home?granted=1" });
      expect(await screen.findByText("Permission granted.")).toBeVisible();
      expect(screen.queryByText(/Waiting approvals are running now/)).toBeNull();
    });
  });

  // Review items 1 and 3.
  describe("scheduled rows, started or just scheduled", () => {
    const schedule = { scheduledFor: "2026-12-15", zone: "Europe/Berlin", dueAt: "2026-12-15T05:00:00Z", runBy: "2026-12-18T05:00:00Z", scheduledAt: "2026-11-21T10:00:00Z" };

    it("lists a scheduled row whose call has started under Approved, not finished", async () => {
      serve(
        homeDto({ actionsEnabled: true }),
        approvedRead([
          proposalDto({ id: "r", primaryEmail: "r@example.com", state: "APPROVED", schedule, latestAction: { id: "a1", outcome: "RUNNING", reason: null, startedAt: "2026-12-15T05:00:10Z", finishedAt: null } }),
        ]),
      );
      renderPanel();
      const underWay = (await screen.findByRole("heading", { level: 2, name: "Approved, not finished" })).closest("section")!;
      expect(within(underWay).getByText("r@example.com")).toBeVisible();
      expect(screen.queryByRole("heading", { level: 2, name: "Scheduled" })).toBeNull();
    });

    it("never shows a just-scheduled proposal twice while Home still lists it as open", async () => {
      // Home's read is behind: it still lists p1 as open, while the approved read already has it scheduled.
      serve(homeDto({ actionsEnabled: true }), approvedRead([proposalDto({ state: "APPROVED", schedule })]));
      renderPanel();
      const section = (await screen.findByRole("heading", { level: 2, name: "Scheduled" })).closest("section")!;
      expect(within(section).getByText("alex@example.com")).toBeVisible();
      expect(document.querySelectorAll("#proposal-p1")).toHaveLength(1);
    });
  });
});
