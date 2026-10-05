import { render } from "../test/render";
import { screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, describe, expect, it } from "vitest";
import ConsentBanner from "./ConsentBanner";
import { CONSENT_KEY } from "../lib/analytics";

const gtagScript = () => document.querySelector("script[src*='googletagmanager.com/gtag/js']");

afterEach(() => {
  document.getElementById("ga4-gtag")?.remove();
  delete (window as Window & { gtag?: unknown }).gtag;
  delete (window as Window & { dataLayer?: unknown }).dataLayer;
  window.localStorage.clear();
});

describe("ConsentBanner", () => {
  it("asks first and loads nothing before an answer", () => {
    render(<ConsentBanner enabled />);

    expect(screen.getByRole("region", { name: "Cookie consent" })).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Privacy policy" })).toHaveAttribute("href", "/privacy");
    expect(gtagScript()).toBeNull();
  });

  it("Accept and Decline carry equal weight", () => {
    render(<ConsentBanner enabled />);

    const accept = screen.getByRole("button", { name: "Accept" });
    const decline = screen.getByRole("button", { name: "Decline" });
    expect(accept.className).toBe(decline.className);
  });

  it("Accept loads GA, remembers the choice and closes", async () => {
    render(<ConsentBanner enabled />);

    await userEvent.click(screen.getByRole("button", { name: "Accept" }));

    expect(gtagScript()).not.toBeNull();
    expect(window.localStorage.getItem(CONSENT_KEY)).toBe("granted");
    expect(screen.queryByRole("region", { name: "Cookie consent" })).toBeNull();
  });

  it("Decline loads nothing, remembers the choice and closes", async () => {
    render(<ConsentBanner enabled />);

    await userEvent.click(screen.getByRole("button", { name: "Decline" }));

    expect(gtagScript()).toBeNull();
    expect(window.localStorage.getItem(CONSENT_KEY)).toBe("denied");
    expect(screen.queryByRole("region", { name: "Cookie consent" })).toBeNull();
  });

  it("an earlier yes loads GA without asking again; an earlier no stays quiet", () => {
    window.localStorage.setItem(CONSENT_KEY, "granted");
    const { unmount } = render(<ConsentBanner enabled />);
    expect(screen.queryByRole("region", { name: "Cookie consent" })).toBeNull();
    expect(gtagScript()).not.toBeNull();
    unmount();

    document.getElementById("ga4-gtag")?.remove();
    window.localStorage.setItem(CONSENT_KEY, "denied");
    render(<ConsentBanner enabled />);
    expect(screen.queryByRole("region", { name: "Cookie consent" })).toBeNull();
    expect(gtagScript()).toBeNull();
  });

  it("Cookie settings reopens it, and a later Decline withdraws", async () => {
    window.localStorage.setItem(CONSENT_KEY, "granted");
    const { rerender } = render(<ConsentBanner enabled reopen={0} />);
    expect(screen.queryByRole("region", { name: "Cookie consent" })).toBeNull();

    rerender(<ConsentBanner enabled reopen={1} />);
    await userEvent.click(screen.getByRole("button", { name: "Decline" }));

    expect(window.localStorage.getItem(CONSENT_KEY)).toBe("denied");
  });

  it("off the real site it renders nothing and loads nothing", () => {
    render(<ConsentBanner />);

    expect(screen.queryByRole("region", { name: "Cookie consent" })).toBeNull();
    expect(gtagScript()).toBeNull();
  });
});
