import { describe, expect, it } from "vitest";
import { homeDto } from "../test/agent";
import { renderAt } from "../test/router";
import { screen } from "../test/render";
import { AgentLines } from "./AgentLines";

describe("AgentLines", () => {
  it("shows the admin log line under What changed, with a link to Security", () => {
    renderAt("/home", <AgentLines home={homeDto({ adminLogLine: "In Google's admin log since 12 November 2026: 1 account suspended." })} />);
    expect(screen.getByRole("heading", { name: "What changed" })).toBeVisible();
    expect(screen.getByText(/In Google's admin log since 12 November 2026: 1 account suspended\./)).toBeVisible();
    expect(screen.getByRole("link", { name: "See admin changes" })).toHaveAttribute("href", "/security");
  });

  it("renders nothing with no change, no watch and no admin log line", () => {
    const { container } = renderAt("/home", <AgentLines home={homeDto({ adminLogLine: null })} />);
    expect(container.textContent).toBe("");
  });

  it("shows the line once when the lead already says it", () => {
    const line = "In Google's admin log since 12 November 2026: 1 account suspended.";
    renderAt("/home", <AgentLines home={homeDto({ adminLogLine: line, lead: { headline: "Admin changes", text: line, writtenBy: "TEMPLATE" } })} />);
    expect(screen.queryByText(/1 account suspended/)).toBeNull();
  });

  it("shows the line when the lead says something else", () => {
    const line = "In Google's admin log since 12 November 2026: 1 account suspended.";
    renderAt("/home", <AgentLines home={homeDto({ adminLogLine: line })} />);
    expect(screen.getByText(/1 account suspended/)).toBeVisible();
  });

  it("shows Google's warnings line under What changed beside the other parts, with a link to Security", () => {
    const flagged =
      "In case you missed it, Google flagged in its sign-in log since 12 November 2026: 1 account disabled as hijacked. The Admin console's alert center and the account's page have the details.";
    renderAt(
      "/home",
      <AgentLines home={homeDto({ adminLogLine: "In Google's admin log since 12 November 2026: 1 account suspended.", flaggedLine: flagged })} />,
    );
    expect(screen.getByText(/1 account disabled as hijacked/)).toBeVisible();
    expect(screen.getByText(/1 account suspended/)).toBeVisible();
    expect(screen.getByRole("link", { name: "See Google's warnings" })).toHaveAttribute("href", "/security");
  });

  it("shows Google's warnings line once when the lead already says it", () => {
    const flagged = "In case you missed it, Google flagged in its sign-in log since 12 November 2026: suspicious sign-ins on 1 account.";
    renderAt("/home", <AgentLines home={homeDto({ flaggedLine: flagged, lead: { headline: "Google's account warnings", text: flagged, writtenBy: "TEMPLATE" } })} />);
    expect(screen.queryByText(/suspicious sign-ins/)).toBeNull();
  });
});
