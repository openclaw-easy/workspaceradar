/**
 * ForwardingSection -- mail forwarded outside the domain. "Couldn't check" must never read as
 * "nobody", only the destination domain is shown, and the wording says forwarding was turned on,
 * not that mail is leaving now.
 */
import { describe, expect, it } from "vitest";
import type { ForwardingViewDto } from "../api/types";
import { render, screen, within } from "../test/render";
import ForwardingSection from "./ForwardingSection";

function view(over: Partial<ForwardingViewDto> = {}): ForwardingViewDto {
  return {
    state: "READY",
    unavailableReason: null,
    windowStart: "2026-04-08T00:00:00Z",
    windowEnd: "2026-10-06T00:00:00Z",
    events: [
      { primaryEmail: "ben@example.com", destinationDomain: "outlook.com", turnedOnAt: "2026-09-30T08:00:00Z" },
      { primaryEmail: "anna@example.com", destinationDomain: "gmail.com", turnedOnAt: "2026-09-25T08:00:00Z" },
    ],
    ...over,
  };
}

describe("ForwardingSection", () => {
  it("lists who turned forwarding on, to which outside domain and when", () => {
    render(<ForwardingSection forwarding={view()} />);

    expect(screen.getByRole("heading", { name: "Mail forwarded outside your domain" })).toBeVisible();
    const list = within(screen.getByRole("list", { name: "Forwarding turned on" }));
    expect(list.getByText("ben@example.com")).toBeVisible();
    expect(list.getByText("to outlook.com")).toBeVisible();
    expect(list.getByText("Turned on 30 Sept")).toBeVisible();
    expect(screen.getByText(/since 8 April 2026/)).toBeVisible();
    expect(screen.getByText(/records forwarding being turned on, not off/)).toBeVisible();
  });

  it("says plainly when nobody turned it on", () => {
    render(<ForwardingSection forwarding={view({ events: [] })} />);

    expect(screen.getByText(/Nobody turned on forwarding to an outside address since 8 April 2026/)).toBeVisible();
    expect(screen.queryByRole("list")).toBeNull();
  });

  it("says it couldn't check -- never 'nobody' -- when the log couldn't be read", () => {
    render(<ForwardingSection forwarding={view({ state: "UNAVAILABLE", unavailableReason: "HTTP_403", events: [] })} />);

    expect(screen.getByText(/couldn't read Google's sign-in audit log/)).toBeVisible();
    expect(screen.queryByText(/Nobody/)).toBeNull();
  });

  it("shows nothing while the scan runs or for a scan from before the check existed", () => {
    const { container, rerender } = render(<ForwardingSection forwarding={view({ state: "PENDING", events: [] })} />);
    expect(container).toBeEmptyDOMElement();
    rerender(<ForwardingSection forwarding={view({ state: "NOT_RECORDED", events: [] })} />);
    expect(container).toBeEmptyDOMElement();
  });
});
