/**
 * Connect screen -- the first thing an admin sees. The tests here are the point (Task 21
 * brief): the first is Rule 4 (CLAUDE.md §8) made mechanical -- zero-friction onboarding is a
 * rule, not a preference, and a future growth experiment adding an email gate must fail the
 * build rather than quietly ship. The rest guard that the Admin-console objection is answered
 * on the page (not hidden behind a disclosure) and that the scope list stays honest about what
 * is and is not requested.
 */
import { render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import Connect from "./Connect";

describe("Connect", () => {
  it("offers connection with no email capture, no card and no demo booking", () => {
    render(<Connect />);
    expect(screen.queryByLabelText(/email/i)).toBeNull();
    expect(screen.queryByText(/book a demo|credit card|free trial/i)).toBeNull();
    expect(screen.getByRole("link", { name: /connect google workspace/i })).toHaveAttribute(
      "href",
      "/oauth2/authorize",
    );
  });

  it("answers the Admin console objection on the page, not behind a link", () => {
    render(<Connect />);
    expect(screen.getByText(/can't i just use the admin console/i)).toBeVisible();
  });

  it("states that no message, file or calendar content is requested", () => {
    render(<Connect />);
    expect(
      screen.getByText(/never ask for the contents of gmail, drive or calendar/i),
    ).toBeVisible();
  });

  it("never claims a savings figure before a scan has run", () => {
    render(<Connect />);
    const body = document.body.textContent ?? "";
    expect(body).not.toMatch(/save up to/i);
    expect(body).not.toMatch(/€\s?\d/);
    expect(body).not.toMatch(/\d[\d,]*\.\d\d/);
  });
});
