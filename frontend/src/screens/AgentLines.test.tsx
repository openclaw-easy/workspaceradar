import { describe, expect, it } from "vitest";
import { homeDto } from "../test/agent";
import { renderAt } from "../test/router";
import { screen } from "../test/render";
import { AgentLines, FindingChips } from "./AgentLines";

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

  it("shows the Drive sharing line under What changed, linking to Security's section (Drive sharing spec §6.4)", () => {
    const drive = "In Google's Drive log since 14 November 2026: 2 files made public on the web and 1 shared with people outside your domain (1 domain).";
    renderAt("/home", <AgentLines home={homeDto({ driveLine: drive })} />);
    expect(screen.getByText(/2 files made public on the web/)).toBeVisible();
    expect(screen.getByRole("link", { name: "See Drive sharing" })).toHaveAttribute("href", "/security#drive-sharing");
  });

  it("shows the Drive sharing line once when the lead already says it, and nothing without one", () => {
    const drive = "In Google's Drive log since 14 November 2026: 1 file made public on the web.";
    const first = renderAt("/home", <AgentLines home={homeDto({ driveLine: drive, lead: { headline: "Files shared outside example.com", text: drive, writtenBy: "TEMPLATE" } })} />);
    expect(screen.queryByText(/made public on the web/)).toBeNull();
    expect(screen.queryByRole("link", { name: "See Drive sharing" })).toBeNull();
    first.unmount();
    const { container } = renderAt("/home", <AgentLines home={homeDto({ driveLine: null })} />);
    expect(container.textContent).toBe("");
  });

  it("shows Google's alerts line under What changed, linking to its section, once (alert center spec §5.3)", () => {
    const alerts = "In Google's alert center since 14 November 2026: 3 new alerts of 2 types, 1 of high severity. Open the alert center in the Admin console for the details.";
    const first = renderAt("/home", <AgentLines home={homeDto({ alertsLine: alerts })} />);
    expect(screen.getByText(/3 new alerts of 2 types/)).toBeVisible();
    expect(screen.getByRole("link", { name: "See Google's alerts" })).toHaveAttribute("href", "/security#google-alerts");
    first.unmount();
    renderAt("/home", <AgentLines home={homeDto({ alertsLine: alerts, lead: { headline: "Google's alerts on example.com", text: alerts, writtenBy: "TEMPLATE" } })} />);
    expect(screen.queryByRole("link", { name: "See Google's alerts" })).toBeNull();
  });

  it("opens Security's Drive section from the finding chip", () => {
    renderAt("/home", <FindingChips counts={{ DRIVE_FILES_PUBLIC: 2 }} />);
    expect(screen.getByRole("link", { name: "2 people with files open to anyone" })).toHaveAttribute("href", "/security#drive-sharing");
  });

  it("shows Google's warnings line once when the lead already says it", () => {
    const flagged = "In case you missed it, Google flagged in its sign-in log since 12 November 2026: suspicious sign-ins on 1 account.";
    renderAt("/home", <AgentLines home={homeDto({ flaggedLine: flagged, lead: { headline: "Google's account warnings", text: flagged, writtenBy: "TEMPLATE" } })} />);
    expect(screen.queryByText(/suspicious sign-ins/)).toBeNull();
  });

  it("shows the daily check's line with the way to the admin changes", () => {
    const daily = "Since the scan on 18 November 2026, Radar's daily check found in Google's admin log: 1 account given admin rights.";
    renderAt("/home", <AgentLines home={homeDto({ dailyCheckLine: daily })} />);
    expect(screen.getByText(daily, { exact: false })).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "See admin changes" })).toHaveAttribute("href", "/security#admin-changes");
  });

  it("sends a daily-check line holding only Google's warnings to the warnings", () => {
    const daily = "Since the scan on 18 November 2026, Radar's daily check found that Google flagged in its sign-in log: 1 account disabled as hijacked.";
    renderAt("/home", <AgentLines home={homeDto({ dailyCheckLine: daily, dailyCheckAnchor: "flagged-by-google" })} />);
    expect(screen.getByRole("link", { name: "See Google's warnings" })).toHaveAttribute("href", "/security#flagged-by-google");
  });
});
