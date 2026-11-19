/**
 * ProfileCard: the facts the agent read, and three closed questions. Nothing is optimistic.
 */
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { ProfileDto } from "../api/types";
import { profileDto } from "../test/agent";
import { jsonResponse } from "../test/billing";
import { render, screen, waitFor, within } from "../test/render";
import ProfileCard from "./ProfileCard";

type Handler = (init?: RequestInit) => Response;

function serve(profile: ProfileDto | null, writes: Record<string, Handler> = {}) {
  vi.mocked(fetch).mockImplementation(async (input, init) => {
    const url = String(input);
    const method = init?.method ?? "GET";
    const write = writes[`${method} ${url}`];
    if (write) return write(init);
    if (method === "GET" && url === "/api/v1/agent/profile") return profile ? jsonResponse(200, profile) : new Response(null, { status: 204 });
    if (method === "PUT" && url === "/api/v1/agent/profile/answered") return new Response(null, { status: 204 });
    if (method === "PUT" && url === "/api/v1/tenant/plan") return new Response(null, { status: 204 });
    if (method === "POST" && url === "/api/v1/agent/preferences") return jsonResponse(200, {});
    return new Response(null, { status: 500 });
  });
}

const calls = (method: string, url: string) => vi.mocked(fetch).mock.calls.filter(([u, i]) => String(u) === url && (i?.method ?? "GET") === method);

function renderCard(onPlanSaved = vi.fn()) {
  render(<ProfileCard planType="UNKNOWN" renewalDate={null} onPlanSaved={onPlanSaved} />);
  return onPlanSaved;
}

const seat = (n: number, over = {}) => ({ seatId: `s${n}`, email: `box${n}@example.com`, skuName: "Business Standard", monthlyMinor: 1440, currency: "EUR", ...over });

describe("ProfileCard", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));
  afterEach(() => vi.unstubAllGlobals());

  it("states the facts it read", async () => {
    serve(profileDto());
    renderCard();
    expect(await screen.findByRole("heading", { name: "Your domain as I see it" })).toBeVisible();
    expect(screen.getByText("12 × Business Standard")).toBeVisible();
    expect(screen.getByText("3 × Business Plus")).toBeVisible();
    expect(screen.getByText("15 of 16 seats judged · 1 I couldn't judge")).toBeVisible();
    expect(screen.getByText("3 admin roles · only one super admin")).toBeVisible();
    expect(screen.getByText("I'm assuming an annual plan, the lower figure, so I never overstate a saving.")).toBeVisible();
  });

  it("says one admin role in the singular", async () => {
    serve(profileDto({ adminRoles: 1, soleSuperAdmin: false }));
    renderCard();
    expect(await screen.findByText("1 admin role")).toBeVisible();
  });

  it("saves Flexible at once, marks the card answered and says so", async () => {
    serve(profileDto());
    const onPlanSaved = renderCard();
    await userEvent.click(await screen.findByRole("button", { name: "Flexible" }));
    expect(await screen.findByText("Saved.")).toBeVisible();
    expect(calls("PUT", "/api/v1/tenant/plan")[0][1]?.body).toBe('{"planType":"FLEXIBLE","renewalDate":null}');
    expect(calls("PUT", "/api/v1/agent/profile/answered")).toHaveLength(1);
    expect(onPlanSaved).toHaveBeenCalledWith("FLEXIBLE", null);
    expect(screen.getByText("You're on the Flexible plan.")).toBeVisible();
  });

  it("states archived accounts by their Archived User licence", async () => {
    serve(profileDto({ archived: [{ skuId: "a", name: "Business Standard – Archived User", count: 3 }], vaultFormerEmployees: 0 }));
    renderCard();
    expect(await screen.findByText("3 archived accounts on Business Standard – Archived User")).toBeVisible();
  });

  it("saves I don't know with no date", async () => {
    serve(profileDto());
    const onPlanSaved = renderCard();
    await userEvent.click(await screen.findByRole("button", { name: "I don't know" }));
    await waitFor(() => expect(onPlanSaved).toHaveBeenCalledWith("UNKNOWN", null));
  });

  it("asks for the renewal date before saving Annual", async () => {
    serve(profileDto());
    const onPlanSaved = renderCard();
    await userEvent.click(await screen.findByRole("button", { name: "Annual commitment" }));
    const save = screen.getByRole("button", { name: "Save" });
    expect(save).toBeDisabled();
    expect(calls("PUT", "/api/v1/tenant/plan")).toHaveLength(0);
    await userEvent.type(screen.getByLabelText("When does it renew?"), "2027-03-01");
    expect(save).toBeEnabled();
    await userEvent.click(save);
    expect(await screen.findByText("Saved.")).toBeVisible();
    expect(calls("PUT", "/api/v1/tenant/plan")[0][1]?.body).toBe('{"planType":"ANNUAL_COMMITMENT","renewalDate":"2027-03-01"}');
    expect(onPlanSaved).toHaveBeenCalledWith("ANNUAL_COMMITMENT", "2027-03-01");
    expect(screen.getByText("You're on an annual plan, renewing on 1 March 2027.")).toBeVisible();
  });

  it("shows the error of a failed plan save and tells nobody", async () => {
    serve(profileDto(), { "PUT /api/v1/tenant/plan": () => new Response(null, { status: 500 }) });
    const onPlanSaved = renderCard();
    await userEvent.click(await screen.findByRole("button", { name: "Flexible" }));
    expect(await screen.findByText("That didn't save. Try again in a minute.")).toBeVisible();
    expect(screen.queryByText("Saved.")).not.toBeInTheDocument();
    expect(onPlanSaved).not.toHaveBeenCalled();
    expect(calls("PUT", "/api/v1/agent/profile/answered")).toHaveLength(0);
  });

  it("posts one preference per ticked seat and drops them from the list", async () => {
    serve(profileDto({ idleSeats: [seat(1), seat(2), seat(3, { skuName: null, monthlyMinor: null, currency: null })] }));
    renderCard();
    expect(await screen.findByText("Should I leave any of these alone? Shared mailboxes and archive accounts often look idle.")).toBeVisible();
    expect(screen.getByRole("checkbox", { name: "box1@example.com · Business Standard · 14.40 EUR a month" })).toBeInTheDocument();
    expect(screen.getByRole("checkbox", { name: "box3@example.com" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Leave these alone" })).toBeDisabled();
    await userEvent.click(screen.getByRole("checkbox", { name: /box1@/ }));
    await userEvent.click(screen.getByRole("checkbox", { name: /box2@/ }));
    await userEvent.click(screen.getByRole("button", { name: "Leave these alone" }));
    expect(await screen.findByText("Saved.")).toBeVisible();
    const bodies = calls("POST", "/api/v1/agent/preferences").map(([, i]) => JSON.parse(String(i?.body)));
    expect(bodies).toEqual([
      { kind: "IGNORE_SEAT", value: "s1", reason: "Leave alone (told on Home)" },
      { kind: "IGNORE_SEAT", value: "s2", reason: "Leave alone (told on Home)" },
    ]);
    expect(screen.queryByRole("checkbox", { name: /box1@/ })).not.toBeInTheDocument();
    expect(screen.getByRole("checkbox", { name: /box3@/ })).toBeInTheDocument();
    expect(calls("PUT", "/api/v1/agent/profile/answered")).toHaveLength(1);
  });

  it("keeps a seat in the list when its preference did not save", async () => {
    serve(profileDto({ idleSeats: [seat(1)] }), { "POST /api/v1/agent/preferences": () => new Response(null, { status: 500 }) });
    renderCard();
    await userEvent.click(await screen.findByRole("checkbox", { name: /box1@/ }));
    await userEvent.click(screen.getByRole("button", { name: "Leave these alone" }));
    expect(await screen.findByText("That didn't save. Try again in a minute.")).toBeVisible();
    expect(screen.getByRole("checkbox", { name: /box1@/ })).toBeInTheDocument();
  });

  it("shows no figure for a currency it does not know", async () => {
    serve(profileDto({ idleSeats: [seat(1, { currency: "CHF" })] }));
    renderCard();
    expect(await screen.findByRole("checkbox", { name: "box1@example.com · Business Standard" })).toBeInTheDocument();
  });

  it("says an error as an alert", async () => {
    serve(profileDto(), { "PUT /api/v1/tenant/plan": () => new Response(null, { status: 500 }) });
    renderCard();
    await userEvent.click(await screen.findByRole("button", { name: "Flexible" }));
    expect(await screen.findByRole("alert")).toHaveTextContent("That didn't save.");
  });

  it("asks no third question without idle seats", async () => {
    serve(profileDto());
    renderCard();
    await screen.findByRole("heading", { name: "Your domain as I see it" });
    expect(screen.queryByRole("button", { name: "Leave these alone" })).not.toBeInTheDocument();
  });

  it("renders nothing once answered, or without a scan", async () => {
    serve(profileDto({ answered: true }));
    const { container } = render(<ProfileCard planType="UNKNOWN" renewalDate={null} onPlanSaved={vi.fn()} />);
    await waitFor(() => expect(calls("GET", "/api/v1/agent/profile")).toHaveLength(1));
    expect(container).toBeEmptyDOMElement();
    serve(null);
    const second = render(<ProfileCard planType="UNKNOWN" renewalDate={null} onPlanSaved={vi.fn()} />);
    await waitFor(() => expect(calls("GET", "/api/v1/agent/profile")).toHaveLength(2));
    expect(second.container).toBeEmptyDOMElement();
  });

  it.each(["Not now", "Done"])("%s marks it answered and hides the card", async (name) => {
    serve(profileDto());
    renderCard();
    await userEvent.click(await screen.findByRole("button", { name }));
    await waitFor(() => expect(screen.queryByRole("heading", { name: "Your domain as I see it" })).not.toBeInTheDocument());
    expect(calls("PUT", "/api/v1/agent/profile/answered")).toHaveLength(1);
  });

  it("stays open and says why when the answer did not save", async () => {
    serve(profileDto(), { "PUT /api/v1/agent/profile/answered": () => jsonResponse(409, { reason: "NOT_CREDENTIAL_HOLDER" }) });
    renderCard();
    await userEvent.click(await screen.findByRole("button", { name: "Not now" }));
    expect(await screen.findByText("Only the admin who connected this domain can answer this.")).toBeVisible();
    expect(screen.getByRole("heading", { name: "Your domain as I see it" })).toBeVisible();
  });

  it("is reachable by keyboard, every control named", async () => {
    serve(profileDto({ idleSeats: [seat(1)] }));
    renderCard();
    const card = within(await screen.findByRole("region", { name: "Your domain as I see it" }));
    await userEvent.tab();
    expect(card.getByRole("button", { name: "Flexible" })).toHaveFocus();
    await userEvent.tab();
    expect(card.getByRole("button", { name: "Annual commitment" })).toHaveFocus();
    await userEvent.tab();
    expect(card.getByRole("button", { name: "I don't know" })).toHaveFocus();
    await userEvent.tab();
    expect(card.getByRole("checkbox", { name: /box1@/ })).toHaveFocus();
    await userEvent.keyboard(" ");
    await userEvent.tab();
    expect(card.getByRole("button", { name: "Leave these alone" })).toHaveFocus();
    await userEvent.tab();
    expect(card.getByRole("button", { name: "Done" })).toHaveFocus();
    await userEvent.tab();
    expect(card.getByRole("button", { name: "Not now" })).toHaveFocus();
  });
});
