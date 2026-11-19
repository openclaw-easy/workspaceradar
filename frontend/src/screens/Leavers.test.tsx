import userEvent from "@testing-library/user-event";
import { afterEach, describe, expect, it } from "vitest";
import type { LeaverDto } from "../api/types";
import { render, screen } from "../test/render";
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

describe("Leavers", () => {
  afterEach(() => {
    window.location.hash = "";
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

  it("opens the leaver a link points at", () => {
    window.location.hash = "#leaver-s1";
    render(<Leavers leavers={[leaver()]} />);
    expect(screen.getByText("No transfer requested in the admin log since 23 May 2026.")).toBeVisible();
  });

  it("renders nothing without leavers, so an older scan never reads as no leavers", () => {
    const { container } = render(<Leavers leavers={[]} />);
    expect(container.textContent).toBe("");
  });
});
