import { describe, expect, it } from "vitest";
import type { AuthorizedAppsDto } from "../api/types";
import { render, screen } from "../test/render";
import AuthorizedAppsList from "./AuthorizedAppsList";

function apps(over: Partial<AuthorizedAppsDto> = {}): AuthorizedAppsDto {
  return {
    state: "READY", readState: "READ", unavailableReason: null, reportDate: "2026-11-18", truncated: false,
    apps: [{ name: "Slack", users: 12 }, { name: null, users: 3 }],
    ...over,
  };
}

describe("AuthorizedAppsList", () => {
  it("lists each app with its users, names an unnamed one, and dates the report", () => {
    render(<AuthorizedAppsList apps={apps()} />);
    expect(screen.getByRole("heading", { name: "Apps with access to your users' data" })).toBeVisible();
    const rows = screen.getAllByRole("row").slice(1).map((r) => r.textContent);
    expect(rows).toEqual(["Slack12", "An app Google gives no name for3"]);
    expect(screen.getByText(/^From Google's report of 18 November 2026\./)).toBeVisible();
    expect(screen.queryByText(/500 with the most users/)).toBeNull();
  });

  it("groups a large user count as the app's other numbers are (en-GB)", () => {
    render(<AuthorizedAppsList apps={apps({ apps: [{ name: "Zoom", users: 12345 }] })} />);
    expect(screen.getAllByRole("row")[1]).toHaveTextContent("Zoom12,345");
  });

  it("says when Google listed more than are kept", () => {
    render(<AuthorizedAppsList apps={apps({ truncated: true })} />);
    expect(screen.getByText(/the 500 with the most users are shown/)).toBeVisible();
  });

  it("says Google lists none only for a present, empty list", () => {
    render(<AuthorizedAppsList apps={apps({ readState: "NONE_LISTED", apps: [] })} />);
    expect(screen.getByText("Google lists no third-party apps with access.")).toBeVisible();
    expect(screen.queryByRole("table")).toBeNull();
  });

  it.each([
    ["UNAVAILABLE", "UNREADABLE"],
    ["UNAVAILABLE", "UNREAD"],
    ["UNAVAILABLE", "NOT_READABLE"],
    ["UNAVAILABLE", null],
    ["READY", null],
  ] as const)("a list it could not read (%s, %s) is 'Could not read', never 'no apps'", (state, readState) => {
    render(<AuthorizedAppsList apps={apps({ state, readState, apps: [] })} />);
    expect(screen.getByText("Could not read Google's app list on this scan.")).toBeVisible();
    expect(screen.queryByText(/lists no third-party apps/)).toBeNull();
  });

  it("does not read an empty READ answer as none", () => {
    render(<AuthorizedAppsList apps={apps({ apps: [] })} />);
    expect(screen.getByText("Could not read Google's app list on this scan.")).toBeVisible();
  });

  it("has its own words before the read existed and while the scan runs", () => {
    const { rerender } = render(<AuthorizedAppsList apps={apps({ state: "NOT_RECORDED", readState: null, apps: [] })} />);
    expect(screen.getByText(/ran before Google's app list was read/)).toBeVisible();
    rerender(<AuthorizedAppsList apps={apps({ state: "PENDING", readState: null, apps: [] })} />);
    expect(screen.getByText(/still running/)).toBeVisible();
  });
});
