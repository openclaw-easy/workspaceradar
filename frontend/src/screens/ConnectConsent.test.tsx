/**
 * Connect as it is on the real site, where the consent banner and "Cookie settings" exist. Its
 * own file because it pretends to be workspaceradar.com for every test in it.
 */
import { render } from "../test/render";
import { screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, describe, expect, it, vi } from "vitest";
import Connect from "./Connect";
import { CONSENT_KEY } from "../lib/analytics";

vi.mock("../lib/analytics", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../lib/analytics")>()),
  analyticsAllowedHere: () => true,
}));

afterEach(() => {
  document.getElementById("ga4-gtag")?.remove();
  window.localStorage.clear();
});

describe("Connect on the real site", () => {
  it("shows the consent banner beside, not over, the Connect button", () => {
    render(<Connect />);

    expect(screen.getByRole("region", { name: "Cookie consent" })).toBeInTheDocument();
    expect(screen.getAllByRole("link", { name: /connect/i })[0]).toBeEnabled();
  });

  it("Cookie settings brings the banner back after a choice", async () => {
    window.localStorage.setItem(CONSENT_KEY, "denied");
    render(<Connect />);
    expect(screen.queryByRole("region", { name: "Cookie consent" })).toBeNull();

    await userEvent.click(screen.getByRole("button", { name: "Cookie settings" }));

    expect(screen.getByRole("region", { name: "Cookie consent" })).toBeInTheDocument();
  });

  it("with analytics off (a sign-out, not a fresh load) there is no banner and no Cookie settings", () => {
    render(<Connect analytics={false} />);

    expect(screen.queryByRole("region", { name: "Cookie consent" })).toBeNull();
    expect(screen.queryByRole("button", { name: "Cookie settings" })).toBeNull();
  });

  it("a click on Connect adds where the visit came from; the href stays plain until then", async () => {
    render(<Connect />);
    const connect = screen.getAllByRole("link", { name: /connect google workspace/i })[0];
    expect(connect).toHaveAttribute("href", "/oauth2/authorize");

    connect.addEventListener("click", (e) => e.preventDefault());
    await userEvent.click(connect);

    expect(connect.getAttribute("href")).toMatch(/^\/oauth2\/authorize\?ref=/);
  });
});
