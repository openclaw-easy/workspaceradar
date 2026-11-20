/**
 * Ask Radar on Home (spec 2026-11-20 §2): chips that ask, an answer card that shows the server's words, and the existing
 * Approve all dialog over exactly the answer's releases. `fetch` is routed by URL, never by call order.
 */
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { AskAnswerDto, AskQuestionDto, AskQuestionId, AskGroup } from "../api/types";
import { proposalDto } from "../test/agent";
import { billingDto, jsonResponse, WithBilling } from "../test/billing";
import { render, screen, waitFor, within } from "../test/render";
import { renderAt } from "../test/router";
import AskRadar from "./AskRadar";

function q(id: AskQuestionId, group: AskGroup, groupHeading: string, text: string, starred = false, locked = false): AskQuestionDto {
  return { id, group, groupHeading, text, starred, locked };
}

const QUESTIONS: AskQuestionDto[] = [
  q("SAVINGS_WHEN", "LICENCES", "Licences and money", "What can I save, and when?", true),
  q("SUSPENDED_LICENSED", "LICENCES", "Licences and money", "Which suspended accounts still hold a licence?"),
  q("GEMINI_NO_ACTIVITY", "LICENCES", "Licences and money", "Who has Gemini but no Gemini activity?", false, true),
  q("LEAVERS", "PEOPLE", "People and leavers", "Who has left, and what is still to do?", true),
  q("ADMINS_NO_2SV", "SECURITY", "Security", "Which admins have no 2-step verification?", true),
  q("ADMIN_CHANGES", "ADMIN_CHANGES", "Admin changes", "What changed in the Admin console since the last scan?", true),
];

function answer(over: Partial<AskAnswerDto> = {}): AskAnswerDto {
  return {
    question: "SAVINGS_WHEN",
    questionText: "What can I save, and when?",
    jobId: "job-1",
    scanOn: "2026-11-19",
    scanAgeDays: 1,
    state: "ANSWERED",
    sentence: "5 idle seats cost 72.00 EUR a month at Google's list prices.",
    notes: ["When you save it depends on your plan: from the next billing cycle on Flexible, at renewal on an annual plan. Tell Radar your plan in Settings."],
    figures: [
      { value: 5, unit: "COUNT", currency: null, provenance: "MEASURED", parts: {}, source: "People, Idle, scan of 19 November 2026", label: "counted",
        line: "5 seats · counted · People, Idle, scan of 19 November 2026" },
      { value: 7200, unit: "MONEY_MONTHLY", currency: "EUR", provenance: "LIST_PRICE_ESTIMATE", parts: { LIST_PRICE_ESTIMATE: 7200 },
        source: "the idle figure, scan of 19 November 2026", label: "list price",
        line: "72.00 EUR a month · list price · the idle figure, scan of 19 November 2026" },
    ],
    items: [
      { label: "dormant1@e2e.example", detail: "14.40 EUR a month · no activity for 120 days", seatId: "seat-7", href: "/people#leaver-seat-7", proposalId: "p-1", proposalLabel: "Review the release" },
    ],
    itemsHeading: null,
    moreCount: 3,
    listHref: "/people?filter=IDLE",
    listLabel: "See the idle seats",
    next: [{ kind: "APPROVE_ALL", label: "Review the 3 releases", href: null, proposalIds: ["p-1", "p-2", "p-3"] }],
    related: [QUESTIONS[1]],
    footer: "From the scan of 19 November 2026.",
    ...over,
  };
}

type Route = (url: string, init?: RequestInit) => Response | Promise<Response>;
function serve(routes: Array<[string, Route]>) {
  vi.mocked(fetch).mockImplementation(async (input, init) => {
    const url = String(input);
    for (const [prefix, respond] of routes) if (url.startsWith(prefix)) return respond(url, init);
    return new Response(null, { status: 404 });
  });
}
const calls = (prefix: string) => vi.mocked(fetch).mock.calls.filter(([u]) => String(u).startsWith(prefix));

function renderAsk(path = "/home") {
  return renderAt(
    path,
    <WithBilling billing={null}>
      <AskRadar questions={QUESTIONS} jobId="job-1" agentName="Radar" currency="EUR" planType="UNKNOWN" pollMs={1} onChanged={() => {}} />
    </WithBilling>,
  );
}

describe("AskRadar", () => {
  beforeEach(() => {
    vi.stubGlobal("fetch", vi.fn());
    window.localStorage.clear();
  });
  afterEach(() => {
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it("shows the heading, the intro and the four starred questions, collapsed", () => {
    renderAsk();
    expect(screen.getByRole("heading", { level: 2, name: "Ask Radar" })).toBeVisible();
    expect(screen.getByText("Answers come from your latest scan, counted by code. Nothing changes until you approve it.")).toBeVisible();
    for (const text of ["What can I save, and when?", "Who has left, and what is still to do?", "Which admins have no 2-step verification?", "What changed in the Admin console since the last scan?"]) {
      expect(screen.getByRole("button", { name: text })).toHaveAttribute("aria-pressed", "false");
    }
    expect(screen.queryByRole("button", { name: "Which suspended accounts still hold a licence?" })).toBeNull();
    expect(screen.getByRole("button", { name: "More questions" })).toHaveAttribute("aria-expanded", "false");
  });

  it("expands to every group, remembers it per browser, and starts collapsed when storage throws", async () => {
    const user = userEvent.setup();
    const { unmount } = renderAsk();
    await user.click(screen.getByRole("button", { name: "More questions" }));
    expect(screen.getByRole("button", { name: "Fewer questions" })).toHaveAttribute("aria-expanded", "true");
    expect(screen.getAllByRole("heading", { level: 3 }).map((h) => h.textContent)).toEqual(["Licences and money", "People and leavers", "Security", "Admin changes"]);
    expect(screen.getByRole("button", { name: "Which suspended accounts still hold a licence?" })).toBeVisible();
    expect(window.localStorage.getItem("wr.askRadar.expanded")).toBe("1");
    unmount();
    const second = renderAsk();
    expect(screen.getByRole("button", { name: "Fewer questions" })).toBeVisible();
    second.unmount();
    vi.spyOn(Storage.prototype, "getItem").mockImplementation(() => {
      throw new Error("blocked");
    });
    renderAsk();
    expect(screen.getByRole("button", { name: "More questions" })).toBeVisible();
  });

  it("asks the pressed question about the scan Home shows, marks it pressed and moves focus to the answer", async () => {
    serve([["/api/v1/agent/ask/SAVINGS_WHEN", () => jsonResponse(200, answer())]]);
    const user = userEvent.setup();
    renderAsk();
    await user.click(screen.getByRole("button", { name: "What can I save, and when?" }));
    const heading = await screen.findByRole("heading", { level: 3, name: "What can I save, and when?" });
    expect(calls("/api/v1/agent/ask/")[0][0]).toBe("/api/v1/agent/ask/SAVINGS_WHEN?jobId=job-1");
    expect(screen.getByRole("button", { name: "What can I save, and when?" })).toHaveAttribute("aria-pressed", "true");
    await waitFor(() => expect(heading).toHaveFocus());
    expect(screen.getByRole("status")).toHaveTextContent("Answer ready.");
    expect(screen.getByRole("region", { name: "What can I save, and when?" })).toBeVisible();
  });

  it("pressing the open question again closes the answer", async () => {
    serve([["/api/v1/agent/ask/SAVINGS_WHEN", () => jsonResponse(200, answer())]]);
    const user = userEvent.setup();
    renderAsk();
    const chip = screen.getByRole("button", { name: "What can I save, and when?" });
    await user.click(chip);
    await screen.findByRole("region", { name: "What can I save, and when?" });
    await user.click(chip);
    expect(screen.queryByRole("region", { name: "What can I save, and when?" })).toBeNull();
    expect(chip).toHaveAttribute("aria-pressed", "false");
  });

  it("shows the sentence, the provenance, the notes, the items and how many more, with their links", async () => {
    serve([["/api/v1/agent/ask/SAVINGS_WHEN", () => jsonResponse(200, answer())]]);
    const user = userEvent.setup();
    renderAsk();
    await user.click(screen.getByRole("button", { name: "What can I save, and when?" }));
    const card = within(await screen.findByRole("region", { name: "What can I save, and when?" }));
    expect(card.getByText("5 idle seats cost 72.00 EUR a month at Google's list prices.")).toBeVisible();
    expect(card.getByText("counted")).toBeVisible();
    expect(card.getByText("list price")).toBeVisible();
    expect(card.getByRole("link", { name: "dormant1@e2e.example" })).toHaveAttribute("href", "/people#leaver-seat-7");
    expect(card.getByRole("link", { name: "Review the release" })).toHaveAttribute("href", "/p/p-1");
    expect(card.getByText(/^and 3 more/)).toBeVisible();
    expect(card.getByRole("link", { name: "See the idle seats" })).toHaveAttribute("href", "/people?filter=IDLE");
    expect(card.getByText("How this was counted")).toBeInTheDocument();
    expect(card.getByText("5 seats · counted · People, Idle, scan of 19 November 2026")).toBeInTheDocument();
    expect(card.getByText("From the scan of 19 November 2026.")).toBeVisible();
    expect(card.getByRole("heading", { name: "Ask next" })).toBeVisible();
    expect(card.queryByText("Could not check")).toBeNull();
  });

  it("says which part could not be checked, as text with an icon, never as an error", async () => {
    serve([["/api/v1/agent/ask/ADMINS_NO_2SV", () => jsonResponse(200, answer({
      question: "ADMINS_NO_2SV", questionText: "Which admins have no 2-step verification?", state: "UNKNOWN",
      sentence: "Radar could not read Google's account report on this scan, so it cannot say who uses 2-step verification.", figures: [], items: [], moreCount: 0, next: [],
    }))]]);
    const user = userEvent.setup();
    renderAsk();
    await user.click(screen.getByRole("button", { name: "Which admins have no 2-step verification?" }));
    const card = within(await screen.findByRole("region", { name: "Which admins have no 2-step verification?" }));
    expect(card.getByText("Could not check")).toBeVisible();
    expect(card.queryByRole("alert")).toBeNull();
    expect(card.queryByText("How this was counted")).toBeNull();
  });

  it("opens the existing dialog with exactly the answer's open releases, and approves nothing without its confirm", async () => {
    serve([
      ["/api/v1/agent/ask/SAVINGS_WHEN", () => jsonResponse(200, answer())],
      ["/api/v1/agent/proposals/p-1", () => jsonResponse(200, proposalDto({ id: "p-1", primaryEmail: "dormant1@e2e.example" }))],
      ["/api/v1/agent/proposals/p-2", () => jsonResponse(200, proposalDto({ id: "p-2", primaryEmail: "approved@e2e.example", state: "APPROVED" }))],
      ["/api/v1/agent/proposals/p-3", () => new Response(null, { status: 404 })],
    ]);
    const user = userEvent.setup();
    renderAsk();
    await user.click(screen.getByRole("button", { name: "What can I save, and when?" }));
    await user.click(await screen.findByRole("button", { name: "Review the 3 releases" }));
    const dialog = within(await screen.findByRole("dialog", { name: "Approve 1 release?" }));
    expect(dialog.getByText("dormant1@e2e.example")).toBeVisible();
    expect(dialog.queryByText("approved@e2e.example")).toBeNull();
    expect(calls("/api/v1/agent/proposals/").map(([u]) => String(u)).sort()).toEqual([
      "/api/v1/agent/proposals/p-1", "/api/v1/agent/proposals/p-2", "/api/v1/agent/proposals/p-3",
    ]);
    await user.click(dialog.getByRole("button", { name: "Cancel" }));
    expect(calls("/api/v1/agent/proposals/approve-all")).toHaveLength(0);
  });

  it("reads only the first 200 of 201 ids and says the dialog holds these, not all (ruling 305)", async () => {
    const ids = Array.from({ length: 201 }, (_, i) => `p-${i + 1}`);
    serve([
      ["/api/v1/agent/ask/SAVINGS_WHEN", () => jsonResponse(200, answer({ next: [{ kind: "APPROVE_ALL", label: "Review the first 200 releases", href: null, proposalIds: ids }] }))],
      // Two still open; the rest decided since the answer, so the dialog stays small.
      ["/api/v1/agent/proposals/", (url) =>
        url === "/api/v1/agent/proposals/p-1" || url === "/api/v1/agent/proposals/p-2"
          ? jsonResponse(200, proposalDto({ id: url.slice(url.lastIndexOf("/") + 1), primaryEmail: `${url.slice(url.lastIndexOf("/") + 1)}@e2e.example` }))
          : jsonResponse(200, proposalDto({ id: url.slice(url.lastIndexOf("/") + 1), state: "APPROVED" }))],
    ]);
    const user = userEvent.setup();
    renderAsk();
    await user.click(screen.getByRole("button", { name: "What can I save, and when?" }));
    await user.click(await screen.findByRole("button", { name: "Review the first 200 releases" }));
    const dialog = within(await screen.findByRole("dialog", { name: "Approve these 2 releases?" }));
    expect(dialog.getByText("More are open than fit in one approval. Approve these, then come back for the rest.")).toBeVisible();
    const read = calls("/api/v1/agent/proposals/").map(([u]) => String(u));
    expect(read).toHaveLength(200);
    expect(read).not.toContain("/api/v1/agent/proposals/p-201");
  });

  it("with actions off, See the releases brings Home's proposals into view and asks for nothing", async () => {
    serve([["/api/v1/agent/ask/SAVINGS_WHEN", () => jsonResponse(200, answer({
      next: [{ kind: "HOME", label: "See the 3 releases", href: "/home#agent-proposals-heading", proposalIds: ["p-1", "p-2", "p-3"] }],
    }))]]);
    const original = Element.prototype.scrollIntoView;
    const scroll = vi.fn();
    Element.prototype.scrollIntoView = scroll;
    try {
      const user = userEvent.setup();
      renderAt(
        "/home",
        <WithBilling billing={null}>
          <h2 id="agent-proposals-heading">What I propose</h2>
          <AskRadar questions={QUESTIONS} jobId="job-1" agentName="Radar" currency="EUR" planType="UNKNOWN" pollMs={1} onChanged={() => {}} />
        </WithBilling>,
      );
      await user.click(screen.getByRole("button", { name: "What can I save, and when?" }));
      await user.click(await screen.findByRole("button", { name: "See the 3 releases" }));
      expect(scroll.mock.contexts).toContain(document.getElementById("agent-proposals-heading"));
      expect(calls("/api/v1/agent/proposals/")).toHaveLength(0);
    } finally {
      Element.prototype.scrollIntoView = original;
    }
  });

  it("on a free domain the approve step is the paid button, and reads no proposal", async () => {
    serve([["/api/v1/agent/ask/SAVINGS_WHEN", () => jsonResponse(200, answer())]]);
    const openPlan = vi.fn();
    const user = userEvent.setup();
    renderAt(
      "/home",
      <WithBilling billing={billingDto({ enabled: true, paid: false })} openPlan={openPlan}>
        <AskRadar questions={QUESTIONS} jobId="job-1" agentName="Radar" currency="EUR" planType="UNKNOWN" pollMs={1} onChanged={() => {}} />
      </WithBilling>,
    );
    await user.click(screen.getByRole("button", { name: "What can I save, and when?" }));
    await user.click(await screen.findByRole("button", { name: /^Review the 3 releases, part of / }));
    expect(openPlan).toHaveBeenCalledTimes(1);
    expect(calls("/api/v1/agent/proposals/")).toHaveLength(0);
  });

  it("shows a locked answer with Upgrade and no figures", async () => {
    serve([["/api/v1/agent/ask/GEMINI_NO_ACTIVITY", () => jsonResponse(200, answer({
      question: "GEMINI_NO_ACTIVITY", questionText: "Who has Gemini but no Gemini activity?", state: "LOCKED",
      sentence: "Gemini licence use is part of the paid plan.", notes: [], figures: [], items: [], moreCount: 0,
      next: [{ kind: "UPGRADE", label: "Upgrade", href: null, proposalIds: [] }],
    }))]]);
    renderAsk("/home?ask=GEMINI_NO_ACTIVITY");
    const card = within(await screen.findByRole("region", { name: "Who has Gemini but no Gemini activity?" }));
    expect(card.getByText("Paid plan")).toBeVisible();
    expect(card.getByText("Gemini licence use is part of the paid plan.")).toBeVisible();
    expect(card.getByRole("button", { name: "Upgrade" })).toBeVisible();
    expect(card.queryByText("How this was counted")).toBeNull();
    expect(screen.getByRole("button", { name: "Fewer questions" })).toBeVisible();
  });

  it("says a newer scan has finished on a 409 and offers Reload", async () => {
    serve([["/api/v1/agent/ask/LEAVERS", () => jsonResponse(409, { reason: "NOT_LATEST_SCAN", latestJobId: "job-2" })]]);
    const user = userEvent.setup();
    renderAsk();
    await user.click(screen.getByRole("button", { name: "Who has left, and what is still to do?" }));
    const card = within(await screen.findByRole("region", { name: "Who has left, and what is still to do?" }));
    expect(card.getByText("A newer scan has finished. Reload to ask about it.")).toBeVisible();
    expect(card.getByRole("button", { name: "Reload" })).toBeVisible();
    // News, not a fault: no alert, and the answer is never shown about a scan Home is not showing.
    expect(card.queryByRole("alert")).toBeNull();
    expect(calls("/api/v1/agent/ask/")).toHaveLength(1);
  });

  it("says it couldn't answer, and asks again on Try again", async () => {
    let n = 0;
    serve([["/api/v1/agent/ask/LEAVERS", () => (++n === 1 ? new Response(null, { status: 500 }) : jsonResponse(200, answer({ question: "LEAVERS", questionText: "Who has left, and what is still to do?" })))]]);
    const user = userEvent.setup();
    renderAsk();
    await user.click(screen.getByRole("button", { name: "Who has left, and what is still to do?" }));
    const card = within(await screen.findByRole("region", { name: "Who has left, and what is still to do?" }));
    expect(card.getByText("Radar couldn't answer right now.")).toBeVisible();
    await user.click(card.getByRole("button", { name: "Try again" }));
    expect(await screen.findByText("5 idle seats cost 72.00 EUR a month at Google's list prices.")).toBeVisible();
    expect(calls("/api/v1/agent/ask/LEAVERS")).toHaveLength(2);
  });

  it("opens a deep-linked answer without moving focus, and expands the strip for a question that is not starred", async () => {
    serve([["/api/v1/agent/ask/SUSPENDED_LICENSED", () => jsonResponse(200, answer({ question: "SUSPENDED_LICENSED", questionText: "Which suspended accounts still hold a licence?" }))]]);
    renderAsk("/home?ask=SUSPENDED_LICENSED");
    await screen.findByRole("region", { name: "Which suspended accounts still hold a licence?" });
    expect(calls("/api/v1/agent/ask/")[0][0]).toBe("/api/v1/agent/ask/SUSPENDED_LICENSED?jobId=job-1");
    expect(screen.getByRole("button", { name: "Fewer questions" })).toBeVisible();
    expect(document.activeElement).toBe(document.body);
  });

  it("ignores an ask in the address that is no question", () => {
    serve([]);
    renderAsk("/home?ask=DROP_TABLE");
    expect(calls("/api/v1/agent/ask/")).toHaveLength(0);
  });

  it("closes on Escape inside the answer and gives focus back to its question", async () => {
    serve([["/api/v1/agent/ask/SAVINGS_WHEN", () => jsonResponse(200, answer())]]);
    const user = userEvent.setup();
    renderAsk();
    const chip = screen.getByRole("button", { name: "What can I save, and when?" });
    await user.click(chip);
    await waitFor(() => expect(screen.getByRole("heading", { level: 3, name: "What can I save, and when?" })).toHaveFocus());
    await user.keyboard("{Escape}");
    expect(screen.queryByRole("region", { name: "What can I save, and when?" })).toBeNull();
    expect(chip).toHaveFocus();
  });

  it("names a link that leaves the app for screen readers, and opens it in a new tab", async () => {
    serve([["/api/v1/agent/ask/ADMINS_NO_2SV", () => jsonResponse(200, answer({
      question: "ADMINS_NO_2SV", questionText: "Which admins have no 2-step verification?",
      next: [{ kind: "CONSOLE", label: "Open 2-step verification in the Admin console", href: "https://admin.google.com/ac/security/2sv", proposalIds: [] }],
    }))]]);
    const user = userEvent.setup();
    renderAsk();
    await user.click(screen.getByRole("button", { name: "Which admins have no 2-step verification?" }));
    const link = await screen.findByRole("link", { name: "Open 2-step verification in the Admin console (opens in a new tab)" });
    expect(link).toHaveAttribute("target", "_blank");
    expect(link).toHaveAttribute("href", "https://admin.google.com/ac/security/2sv");
  });

  it("renders in the dark scheme", () => {
    render(
      <MemoryRouter initialEntries={["/home"]}>
        <WithBilling billing={null}>
          <AskRadar questions={QUESTIONS} jobId="job-1" agentName="" currency="EUR" planType="UNKNOWN" pollMs={1} onChanged={() => {}} />
        </WithBilling>
      </MemoryRouter>,
      { scheme: "dark" },
    );
    expect(screen.getByRole("heading", { level: 2, name: "Ask your agent" })).toBeVisible();
  });
});
