/**
 * AgentPanel: the agent's front page. Every count and figure on it comes from a DTO field; the
 * lead's text may have been written by the model, so the tests give it a wrong number and check
 * the chips do not repeat it (Rule 9).
 */
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { HomeDto, ProposalDto, ScanStatus } from "../api/types";
import { homeDto, proposalDto, routineDto } from "../test/agent";
import { billingDto, jsonResponse, WithBilling } from "../test/billing";
import { renderAt } from "../test/router";
import { screen, waitFor, within } from "../test/render";
import AgentPanel from "./AgentPanel";

type Handler = (url: string, init?: RequestInit) => Response | Promise<Response>;

function serve(home: HomeDto | Response, extra: Handler = () => new Response(null, { status: 404 })) {
  vi.mocked(fetch).mockImplementation(async (input, init) => {
    const url = String(input);
    if (url.startsWith("/api/v1/agent/home")) return home instanceof Response ? home.clone() : jsonResponse(200, home);
    return extra(url, init);
  });
}

function renderPanel(
  props: Partial<{ jobId: string | null; status: ScanStatus | null; openProposalId: string | null; locked: boolean }> = {},
) {
  return renderAt(
    "/home",
    <WithBilling billing={props.locked ? billingDto() : null}>
      <AgentPanel
        jobId={props.jobId === undefined ? "job-1" : props.jobId}
        status={props.status === undefined ? "COMPLETE" : props.status}
        openProposalId={props.openProposalId ?? null}
      />
    </WithBilling>,
  );
}

const calls = (prefix: string) => vi.mocked(fetch).mock.calls.filter(([u]) => String(u).startsWith(prefix));

describe("AgentPanel", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));
  afterEach(() => vi.unstubAllGlobals());

  it("waits for the scan to finish before asking for Home", () => {
    serve(homeDto());
    renderPanel({ status: "ROSTER_READY" });
    expect(fetch).not.toHaveBeenCalled();
  });

  it("asks for Home for the scan the dashboard shows, and shows a skeleton meanwhile", async () => {
    serve(homeDto());
    renderPanel();
    expect(screen.getByLabelText("Loading what your agent found")).toBeInTheDocument();
    expect(await screen.findByRole("heading", { level: 2, name: "Four seats are idle" })).toBeVisible();
    expect(calls("/api/v1/agent/home")[0][0]).toBe("/api/v1/agent/home?jobId=job-1");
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
    expect(await screen.findByText("4 idle seats · 54.00 EUR a month at renewal (estimate)")).toBeVisible();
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
    ["ANNUAL_COMMITMENT", "2 licences released, worth 28.80 EUR a month, saved at renewal"],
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

  describe("a proposal opened by its link", () => {
    it("brings the card into view and focuses it", async () => {
      const scrollIntoView = vi.fn();
      Element.prototype.scrollIntoView = scrollIntoView;
      serve(homeDto({ proposals: [proposalDto({ id: "a" }), proposalDto({ id: "b", primaryEmail: "b@example.com" })], proposalCount: 2 }));
      renderPanel({ openProposalId: "b" });
      await waitFor(() => expect(document.activeElement).toHaveAttribute("id", "proposal-b"));
      expect(scrollIntoView).toHaveBeenCalled();
      expect(calls("/api/v1/agent/proposals")).toHaveLength(0);
    });

    it("finds one Home doesn't list and shows it first", async () => {
      const deep: ProposalDto = proposalDto({ id: "deep", primaryEmail: "deep@example.com" });
      serve(homeDto({ proposalCount: 7 }), (url) =>
        url.startsWith("/api/v1/agent/proposals?") ? jsonResponse(200, [proposalDto(), deep]) : new Response(null, { status: 404 }),
      );
      renderPanel({ openProposalId: "deep" });
      expect(await screen.findByText("The proposal you opened:")).toBeVisible();
      const cards = screen.getAllByRole("article");
      expect(within(cards[0]).getByText("deep@example.com")).toBeVisible();
      await waitFor(() => expect(document.activeElement).toHaveAttribute("id", "proposal-deep"));
      expect(calls("/api/v1/agent/proposals")[0][0]).toBe("/api/v1/agent/proposals?state=PROPOSED&size=200");
    });

    it("says when that proposal is no longer open", async () => {
      serve(homeDto(), (url) => (url.startsWith("/api/v1/agent/proposals?") ? jsonResponse(200, []) : new Response(null, { status: 404 })));
      renderPanel({ openProposalId: "gone" });
      expect(await screen.findByText("That proposal is no longer open: it was decided, snoozed or has expired.")).toBeVisible();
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
      serve(homeDto({ routines: [routineDto({ enabled: true, recipient: "admin@example.com", nextRunAt: "2026-11-02T07:00:00Z" })] }), () =>
        jsonResponse(200, routineDto({ enabled: false })),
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
      expect(await screen.findByText("Sign in again to turn this on: we need to know where to send it.")).toBeVisible();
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
      ["SIGN_IN_AGAIN", "Sign in again to turn this on: we need to know where to send it.", false],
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
});
