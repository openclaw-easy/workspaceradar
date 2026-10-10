import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { render, screen, waitFor } from "../test/render";
import { billingDto, jsonResponse } from "../test/billing";
import { BillingProvider } from "./BillingProvider";
import { useBilling } from "./useBilling";

function Probe() {
  const { billing, refresh, openPlan } = useBilling();
  return (
    <div>
      <p>{billing === null ? "none" : billing.paid ? "paid" : "free"}</p>
      <button type="button" onClick={() => void refresh()}>
        refresh
      </button>
      <button type="button" onClick={openPlan}>
        plan
      </button>
    </div>
  );
}

describe("useBilling", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));
  afterEach(() => vi.unstubAllGlobals());

  it("has no billing state without a provider, so a screen rendered on its own stays unlocked", async () => {
    render(<Probe />);
    expect(screen.getByText("none")).toBeVisible();
    await userEvent.click(screen.getByRole("button", { name: "plan" }));
    expect(fetch).not.toHaveBeenCalled();
  });

  it("loads the billing state once, refreshes it on request, and opens the plan", async () => {
    vi.mocked(fetch)
      .mockResolvedValueOnce(jsonResponse(200, billingDto()))
      .mockResolvedValueOnce(jsonResponse(200, billingDto({ paid: true })));
    const onOpenPlan = vi.fn();
    render(
      <BillingProvider onOpenPlan={onOpenPlan}>
        <Probe />
      </BillingProvider>,
    );

    expect(await screen.findByText("free")).toBeVisible();
    await userEvent.click(screen.getByRole("button", { name: "refresh" }));
    expect(await screen.findByText("paid")).toBeVisible();
    await userEvent.click(screen.getByRole("button", { name: "plan" }));

    expect(onOpenPlan).toHaveBeenCalledOnce();
    expect(vi.mocked(fetch).mock.calls.map((c) => String(c[0]))).toEqual(["/api/v1/billing", "/api/v1/billing"]);
  });

  it("keeps the last known state when a refresh fails", async () => {
    vi.mocked(fetch)
      .mockResolvedValueOnce(jsonResponse(200, billingDto({ paid: true })))
      .mockResolvedValueOnce(new Response(null, { status: 502 }));
    render(
      <BillingProvider onOpenPlan={() => {}}>
        <Probe />
      </BillingProvider>,
    );
    expect(await screen.findByText("paid")).toBeVisible();
    await userEvent.click(screen.getByRole("button", { name: "refresh" }));
    await waitFor(() => expect(fetch).toHaveBeenCalledTimes(2));
    expect(screen.getByText("paid")).toBeVisible();
  });
});
