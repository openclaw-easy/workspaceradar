/**
 * UpgradeNotice: told once that the subscription switched the weekly briefing on.
 */
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { routineDto } from "../test/agent";
import { renderAt } from "../test/router";
import { screen } from "../test/render";
import UpgradeNotice from "./UpgradeNotice";

const NOW = new Date("2026-11-08T10:00:00Z");
const daysAgo = (n: number) => new Date(NOW.getTime() - n * 86_400_000).toISOString();
const on = (over = {}) => routineDto({ enabled: true, recipient: "admin@example.com", enabledVia: "UPGRADE", enabledAt: daysAgo(2), ...over });
const TEXT = /Your weekly briefing is on: Mondays from 07:00 to admin@example\.com\. Turn it off in/;

function renderNotice(routines = [on()]) {
  return renderAt("/home", <UpgradeNotice tenantId="t1" routines={routines} />);
}

describe("UpgradeNotice", () => {
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ["Date"] });
    vi.setSystemTime(NOW);
    localStorage.clear();
  });
  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
  });

  it("shows for a briefing the subscription switched on within 14 days", () => {
    renderNotice();
    expect(screen.getByText(TEXT)).toBeVisible();
    expect(screen.getByRole("link", { name: "Settings" })).toHaveAttribute("href", "/settings");
  });

  it.each([
    ["switched on in the app", on({ enabledVia: "APP" })],
    ["switched on 15 days ago", on({ enabledAt: daysAgo(15) })],
    ["switched off", on({ enabled: false })],
    ["undated", on({ enabledAt: null })],
  ])("is hidden when %s", (_name, routine) => {
    renderNotice([routine]);
    expect(screen.queryByText(TEXT)).not.toBeInTheDocument();
  });

  it("closes, remembers it, and stays closed", async () => {
    const user = userEvent.setup({ advanceTimers: vi.advanceTimersByTime });
    const first = renderNotice();
    await user.click(screen.getByRole("button", { name: "Close this notice" }));
    expect(screen.queryByText(TEXT)).not.toBeInTheDocument();
    expect(localStorage.getItem("wr.upgradeNotice.t1")).not.toBeNull();
    first.unmount();
    renderNotice();
    expect(screen.queryByText(TEXT)).not.toBeInTheDocument();
  });

  it("still shows and closes when storage throws", async () => {
    vi.spyOn(Storage.prototype, "getItem").mockImplementation(() => {
      throw new Error("blocked");
    });
    vi.spyOn(Storage.prototype, "setItem").mockImplementation(() => {
      throw new Error("blocked");
    });
    const user = userEvent.setup({ advanceTimers: vi.advanceTimersByTime });
    renderNotice();
    expect(screen.getByText(TEXT)).toBeVisible();
    await user.click(screen.getByRole("button", { name: "Close this notice" }));
    expect(screen.queryByText(TEXT)).not.toBeInTheDocument();
  });
});
