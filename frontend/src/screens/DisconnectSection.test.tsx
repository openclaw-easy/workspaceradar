/**
 * The disconnect flow. The behaviours that matter are the ones that protect an admin who did
 * not mean to click: nothing is sent until the second, explicitly-worded button; focus lands on
 * the safe choice; and what the screen reports afterwards is only what the server confirmed.
 */
import { act, render, screen } from "../test/render";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import DisconnectSection, { DELETE_CONTROL_LABEL } from "./DisconnectSection";
import { billingDto, WithBilling } from "../test/billing";

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
}

describe("DisconnectSection", () => {
  beforeEach(() => {
    vi.stubGlobal("fetch", vi.fn());
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("sends nothing until the admin has read what disconnecting does and confirmed it", async () => {
    const user = userEvent.setup();
    render(<DisconnectSection primaryDomain="example.com" />);

    await user.click(screen.getByRole("button", { name: /disconnect this domain/i }));

    // The first click only explains. No request has been made.
    expect(fetch).not.toHaveBeenCalled();
    expect(screen.getByRole("heading", { name: "Disconnect example.com?" })).toBeVisible();
    expect(screen.getByRole("button", { name: DELETE_CONTROL_LABEL })).toBeVisible();
  });

  it("says in plain words that nothing in Workspace changes -- this is not a licence action", async () => {
    const user = userEvent.setup();
    render(<DisconnectSection primaryDomain="example.com" />);
    await user.click(screen.getByRole("button", { name: /disconnect this domain/i }));

    expect(screen.getByText(/nothing in your google workspace changes/i)).toBeVisible();
    expect(screen.getByText(/no user, licence or file is removed or altered/i)).toBeVisible();
  });

  it("lists only data the app actually stores -- email addresses, never names", async () => {
    const user = userEvent.setup();
    render(<DisconnectSection primaryDomain="example.com" />);
    await user.click(screen.getByRole("button", { name: /disconnect this domain/i }));

    const text = document.body.textContent ?? "";
    expect(text).toMatch(/email address/i);
    // docs/DATA-INVENTORY.md: no table stores a person's name. Claiming to delete one would be
    // a claim about data we never held.
    expect(text).not.toMatch(/\bnames?\b/i);
  });

  it("puts focus on the safe choice when the confirmation opens", async () => {
    const user = userEvent.setup();
    render(<DisconnectSection primaryDomain="example.com" />);
    await user.click(screen.getByRole("button", { name: /disconnect this domain/i }));

    expect(screen.getByRole("button", { name: "Keep connected" })).toHaveFocus();
    // Enter on the focused element returns to where the admin started, sending nothing.
    await user.keyboard("{Enter}");
    expect(screen.getByRole("button", { name: /disconnect this domain/i })).toBeVisible();
    expect(fetch).not.toHaveBeenCalled();
  });

  it("confirming sends exactly one DELETE and reports a confirmed disconnect", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(200, { revokedAtGoogle: true, dataDeleted: true }));
    const user = userEvent.setup();
    render(<DisconnectSection primaryDomain="example.com" />);

    await user.click(screen.getByRole("button", { name: /disconnect this domain/i }));
    await act(async () => {
      await user.click(screen.getByRole("button", { name: DELETE_CONTROL_LABEL }));
    });

    expect(fetch).toHaveBeenCalledTimes(1);
    const [url, init] = vi.mocked(fetch).mock.calls[0];
    expect(url).toBe("/api/v1/tenant");
    expect(init?.method).toBe("DELETE");
    expect(screen.getByRole("status")).toHaveTextContent(/no longer has access to example\.com/i);
  });

  it("tells the admin to finish the job themselves when Google did not confirm the revoke", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(200, { revokedAtGoogle: false, dataDeleted: true }));
    const user = userEvent.setup();
    render(<DisconnectSection primaryDomain="example.com" />);

    await user.click(screen.getByRole("button", { name: /disconnect this domain/i }));
    await act(async () => {
      await user.click(screen.getByRole("button", { name: DELETE_CONTROL_LABEL }));
    });

    const status = screen.getByRole("status");
    expect(status).toHaveTextContent(/google did not confirm/i);
    expect(status).toHaveTextContent(/admin console/i);
    // It must not claim the access is gone when Google never said so.
    expect(status).not.toHaveTextContent(/no longer has access/i);
  });

  it("on a failure, does not claim to know whether anything was deleted", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(new Response(null, { status: 500 }));
    const user = userEvent.setup();
    render(<DisconnectSection primaryDomain="example.com" />);

    await user.click(screen.getByRole("button", { name: /disconnect this domain/i }));
    await act(async () => {
      await user.click(screen.getByRole("button", { name: DELETE_CONTROL_LABEL }));
    });

    const alert = screen.getByRole("alert");
    expect(alert).toHaveTextContent(/didn.t complete/i);
    // A 500 can arrive after the delete ran. "Nothing was deleted" would be a guess.
    expect(alert).not.toHaveTextContent(/nothing was deleted/i);
  });

  it("a network failure ends in the error notice, not a panel stuck with both buttons disabled", async () => {
    // `fetch` rejects outright when the request never reaches the server. That used to escape
    // `fetchJson`, leave this panel in "pending", and disable "Keep connected" for good.
    vi.mocked(fetch).mockRejectedValueOnce(new TypeError("Failed to fetch"));
    const user = userEvent.setup();
    render(<DisconnectSection primaryDomain="example.com" />);

    await user.click(screen.getByRole("button", { name: /disconnect this domain/i }));
    await act(async () => {
      await user.click(screen.getByRole("button", { name: DELETE_CONTROL_LABEL }));
    });

    expect(screen.getByRole("alert")).toHaveTextContent(/didn.t complete/i);
    expect(screen.queryByRole("button", { name: "Keep connected" })).toBeNull();
  });

  it("tells its caller once the disconnect is confirmed, with what Google said", async () => {
    const onDisconnected = vi.fn();
    vi.mocked(fetch).mockResolvedValueOnce(jsonResponse(200, { revokedAtGoogle: false, dataDeleted: true }));
    const user = userEvent.setup();
    render(<DisconnectSection primaryDomain="example.com" onDisconnected={onDisconnected} />);

    await user.click(screen.getByRole("button", { name: /disconnect this domain/i }));
    await act(async () => {
      await user.click(screen.getByRole("button", { name: DELETE_CONTROL_LABEL }));
    });

    expect(onDisconnected).toHaveBeenCalledExactlyOnceWith({ revokedAtGoogle: false });
  });

  it("never tells its caller it disconnected when the request failed or the session had expired", async () => {
    const onDisconnected = vi.fn();
    const user = userEvent.setup();
    for (const status of [500, 401]) {
      vi.mocked(fetch).mockResolvedValueOnce(new Response(null, { status }));
      const { unmount } = render(<DisconnectSection primaryDomain="example.com" onDisconnected={onDisconnected} />);
      await user.click(screen.getByRole("button", { name: /disconnect this domain/i }));
      await act(async () => {
        await user.click(screen.getByRole("button", { name: DELETE_CONTROL_LABEL }));
      });
      expect(screen.getByRole("alert")).toBeVisible();
      unmount();
    }

    expect(onDisconnected).not.toHaveBeenCalled();
  });

  it("an expired session says so rather than reporting a generic failure", async () => {
    vi.mocked(fetch).mockResolvedValueOnce(new Response(null, { status: 401 }));
    const user = userEvent.setup();
    render(<DisconnectSection primaryDomain="example.com" />);

    await user.click(screen.getByRole("button", { name: /disconnect this domain/i }));
    await act(async () => {
      await user.click(screen.getByRole("button", { name: DELETE_CONTROL_LABEL }));
    });

    expect(screen.getByRole("alert")).toHaveTextContent(/session has expired/i);
  });

  it("tells a domain with an overdue payment its plan ends now, since that period was never paid", async () => {
    render(
      <WithBilling billing={billingDto({ paid: true, status: "past_due", currentPeriodEnd: "2026-11-09T00:00:00Z" })}>
        <DisconnectSection primaryDomain="example.com" />
      </WithBilling>,
    );
    await userEvent.click(screen.getByRole("button", { name: /disconnect this domain/i }));
    expect(screen.getByText("Your paid plan ends now; you won't be charged again.")).toBeVisible();
  });

  it("tells a paying domain its plan ends with the period paid and is not charged again", async () => {
    render(
      <WithBilling billing={billingDto({ paid: true, status: "active", currentPeriodEnd: "2026-11-09T00:00:00Z" })}>
        <DisconnectSection primaryDomain="example.com" />
      </WithBilling>,
    );
    await userEvent.click(screen.getByRole("button", { name: /disconnect this domain/i }));
    expect(screen.getByText("Your paid plan ends on 9 November 2026; you won't be charged again.")).toBeVisible();
  });
});
