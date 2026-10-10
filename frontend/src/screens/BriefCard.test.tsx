/**
 * BriefCard -- the dashboard action brief (Task 10, AI insights Phase 1). Loads on its own via
 * its own `fetch` of `GET /api/v1/scans/{id}/brief`, so a slow or down Bedrock never blocks the
 * rest of the dashboard (review focus 3) -- see `Dashboard.test.tsx` for the test that proves the
 * card loading forever does not block `Reconciliation`.
 *
 * Figures are rendered from `BriefActionDto.figures`, never parsed from `body` text (Rule 9) --
 * the first test below deliberately gives the AI's text a wrong number to prove the chips don't
 * come from it.
 */
import { render, screen, waitFor } from "../test/render";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import BriefCard from "./BriefCard";
import type { BriefDto } from "../api/types";

const brief = (over: Partial<BriefDto> = {}): BriefDto => ({
  jobId: "job-1",
  writtenBy: "AI",
  headline: "Two things this week",
  actions: [
    {
      id: "a1", kind: "DORMANT_ENABLED", title: "Inactive seats",
      // The text deliberately disagrees with the figures: the chips must show the figures.
      body: "Some text that says 999.",
      figures: [
        { value: 7, unit: "COUNT", currency: null, provenance: "MEASURED", display: "7" },
        { value: 120000, unit: "MONEY_MONTHLY", currency: "EUR", provenance: "LIST_PRICE_ESTIMATE", display: "1200.00 EUR" },
      ],
      link: { view: "seats", seatsFilter: "DORMANT_ENABLED" },
    },
  ],
  ...over,
});

function mockBrief(status: number, body?: unknown) {
  vi.mocked(fetch).mockResolvedValue(new Response(body === undefined ? null : JSON.stringify(body), {
    status, headers: { "Content-Type": "application/json" },
  }));
}

describe("BriefCard", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));
  afterEach(() => vi.unstubAllGlobals());

  it("renders figure chips from the figures, never from the AI's text", async () => {
    mockBrief(200, brief());
    render(<BriefCard jobId="job-1" />);
    expect(await screen.findByText("Two things this week")).toBeVisible();
    expect(screen.getByText("7 seats")).toBeVisible();
    // With its currency, like every other money figure in the app (pre-launch audit).
    expect(screen.getByText("1,200.00 EUR a month (list-price estimate)")).toBeVisible();
    expect(screen.queryByText(/999 seats/)).toBeNull();
  });

  it("says 1 seat, not 1 seats", async () => {
    mockBrief(200, brief({ actions: [{ ...brief().actions[0], figures: [
      { value: 1, unit: "COUNT", currency: null, provenance: "MEASURED", display: "1" },
    ] }] }));
    render(<BriefCard jobId="job-1" />);
    expect(await screen.findByText("1 seat")).toBeVisible();
    expect(screen.queryByText("1 seats")).toBeNull();
  });

  it("says AI wrote it only when AI wrote it", async () => {
    mockBrief(200, brief());
    const { unmount } = render(<BriefCard jobId="job-1" />);
    expect(await screen.findByText("Written by AI from your scan results. Figures are computed, not generated.")).toBeVisible();
    unmount();
    mockBrief(200, brief({ writtenBy: "TEMPLATE" }));
    render(<BriefCard jobId="job-1" />);
    expect(await screen.findByText("Summary of your scan results.")).toBeVisible();
    expect(screen.queryByText(/Written by AI/)).toBeNull();
  });

  it("labels projections and estimates", async () => {
    mockBrief(200, brief({ actions: [{ ...brief().actions[0], figures: [
      { value: 3, unit: "COUNT", currency: null, provenance: "PROJECTION", display: "3" },
    ] }] }));
    render(<BriefCard jobId="job-1" />);
    expect(await screen.findByText(/projected/i)).toBeVisible();
  });

  it("opens the action's link", async () => {
    mockBrief(200, brief());
    const onOpenLink = vi.fn();
    render(<BriefCard jobId="job-1" onOpenLink={onOpenLink} />);
    await userEvent.click(await screen.findByRole("button", { name: /review/i }));
    expect(onOpenLink).toHaveBeenCalledWith("seats", "DORMANT_ENABLED");
  });

  it("renders nothing when the brief can't be loaded", async () => {
    mockBrief(404);
    const { container } = render(<BriefCard jobId="job-1" />);
    await waitFor(() => expect(vi.mocked(fetch)).toHaveBeenCalled());
    await waitFor(() => expect(container.textContent).toBe(""));
  });

  it("shows the loading state, not the old brief, when the scan changes", async () => {
    mockBrief(200, brief());
    const { rerender } = render(<BriefCard jobId="job-1" />);
    expect(await screen.findByText("Two things this week")).toBeInTheDocument();

    let release!: (r: Response) => void;
    vi.mocked(fetch).mockReturnValue(new Promise<Response>((r) => { release = r; }));
    rerender(<BriefCard jobId="job-2" />);
    expect(screen.queryByText("Two things this week")).not.toBeInTheDocument();
    expect(screen.getByLabelText("Loading this week's actions")).toBeInTheDocument();

    release(new Response(JSON.stringify(brief({ jobId: "job-2", headline: "One thing" })), {
      status: 200, headers: { "Content-Type": "application/json" },
    }));
    expect(await screen.findByText("One thing")).toBeInTheDocument();
  });
});
