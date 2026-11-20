import userEvent from "@testing-library/user-event";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { LeaverDto } from "../api/types";
import { act, render, screen } from "../test/render";
import Leavers, { LEAVERS_INTRO } from "./Leavers";

function leaver(over: Partial<LeaverDto> = {}): LeaverDto {
  return {
    seatId: "s1",
    email: "leaver@x.test",
    kind: "SUSPENDED",
    summary: { seen: 1, total: 4, unknown: 1, logRead: true },
    steps: [
      { step: "SUSPENDED", title: "Suspended", status: "SEEN", lines: ["Suspended on 10 October 2026 by admin@x.test."], links: [] },
      { step: "DATA_TRANSFER", title: "Data transfer", status: "NOT_SEEN", lines: ["No transfer requested in the admin log since 23 May 2026."], links: [] },
      { step: "MAIL", title: "Mail", status: "UNKNOWN", lines: ["Could not check on this scan."], links: [] },
      {
        step: "NOT_VISIBLE", title: "Not visible to Radar", status: "INFO",
        lines: ["Groups, devices, Gmail delegates and files shared with others are not in what Radar reads. Check them in the Admin console:"],
        links: [{ label: "Users", url: "https://admin.google.com/ac/users" }],
      },
    ],
    ...over,
  };
}

/** Sets the page's hash without jsdom's own (queued) `hashchange`, so each test sends exactly the events it means to. */
function at(hash: string) {
  window.history.replaceState(null, "", hash || window.location.pathname);
}

describe("Leavers", () => {
  const scrollIntoView = Element.prototype.scrollIntoView;
  afterEach(() => {
    at("");
    Element.prototype.scrollIntoView = scrollIntoView;
  });

  it("lists each leaver with its summary, and opens to each step with its status", async () => {
    render(<Leavers leavers={[leaver()]} />);
    expect(screen.getByRole("heading", { name: "Leavers" })).toBeVisible();
    expect(screen.getByText(LEAVERS_INTRO)).toBeVisible();
    expect(screen.getByText("1 of 4 steps seen in Google's admin log; 1 could not be checked")).toBeVisible();
    expect(screen.getByText("No transfer requested in the admin log since 23 May 2026.")).not.toBeVisible();
    await userEvent.click(screen.getByRole("button", { name: /leaver@x\.test/ }));
    expect(screen.getByText("No transfer requested in the admin log since 23 May 2026.")).toBeVisible();
    expect(screen.getByText("Seen")).toBeVisible();
    expect(screen.getByText("Not seen")).toBeVisible();
    expect(screen.getByText("Unknown")).toBeVisible();
    expect(screen.getByRole("link", { name: "Users" })).toHaveAttribute("href", "https://admin.google.com/ac/users");
  });

  it("opens the leaver a link points at, and brings it into view", () => {
    const scroll = vi.fn();
    Element.prototype.scrollIntoView = scroll;
    at("#leaver-s1");
    render(<Leavers leavers={[leaver()]} />);
    expect(screen.getByText("No transfer requested in the admin log since 23 May 2026.")).toBeVisible();
    expect(scroll).toHaveBeenCalledTimes(1);
    expect(scroll.mock.contexts[0]).toHaveAttribute("id", "leaver-s1");
  });

  it("opens and brings into view the leaver a link points at after the page is up", async () => {
    const scroll = vi.fn();
    Element.prototype.scrollIntoView = scroll;
    render(<Leavers leavers={[leaver(), leaver({ seatId: "s2", email: "second@x.test", steps: [{ step: "MAIL", title: "Mail", status: "NOT_SEEN", lines: ["Second's mail line."], links: [] }] })]} />);
    expect(screen.getByText("Second's mail line.")).not.toBeVisible();
    expect(scroll).not.toHaveBeenCalled();
    await act(async () => {
      at("#leaver-s2");
      window.dispatchEvent(new HashChangeEvent("hashchange"));
    });
    expect(screen.getByText("Second's mail line.")).toBeVisible();
    expect(screen.getByText("No transfer requested in the admin log since 23 May 2026.")).not.toBeVisible();
    expect(scroll).toHaveBeenCalledTimes(1);
    expect(scroll.mock.contexts[0]).toHaveAttribute("id", "leaver-s2");
  });

  it("renders nothing without leavers, so an older scan never reads as no leavers", () => {
    const { container } = render(<Leavers leavers={[]} />);
    expect(container.textContent).toBe("");
  });
});
