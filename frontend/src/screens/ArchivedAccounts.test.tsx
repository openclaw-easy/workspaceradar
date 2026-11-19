import { render, screen } from "../test/render";
import { describe, expect, it } from "vitest";
import ArchivedAccounts from "./ArchivedAccounts";

describe("ArchivedAccounts", () => {
  it("lists archived accounts with their Archived User licence, and Vault Former Employee seats", () => {
    render(
      <ArchivedAccounts
        archived={[{ seatId: "s1", email: "old@example.com", skuName: "Business Standard - Archived User" }]}
        vaultFormerEmployees={[{ seatId: "s2", email: "gone@example.com", skuName: "Google Vault - Former Employee" }]}
      />,
    );
    expect(screen.getByRole("heading", { name: "Archived accounts" })).toBeVisible();
    expect(screen.getByText("old@example.com")).toBeVisible();
    expect(screen.getByText("Business Standard - Archived User")).toBeVisible();
    expect(screen.getByText("gone@example.com")).toBeVisible();
  });

  it("renders nothing when there is nothing to list, never a claim of none", () => {
    const { container } = render(<ArchivedAccounts archived={[]} vaultFormerEmployees={[]} />);
    expect(container).toBeEmptyDOMElement();
  });
});
