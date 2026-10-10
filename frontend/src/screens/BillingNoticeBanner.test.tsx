import userEvent from "@testing-library/user-event";
import { afterEach, describe, expect, it } from "vitest";
import { billingDto, WithBilling } from "../test/billing";
import { render, screen } from "../test/render";
import BillingNoticeBanner, { NOTICE_STORAGE_PREFIX } from "./BillingNoticeBanner";

describe("BillingNoticeBanner", () => {
  afterEach(() => window.localStorage.clear());

  it("announces the paid plan, its prices with their currency and the start date, linking the terms", () => {
    render(
      <WithBilling billing={billingDto({ enabled: false, paid: true, chargesFrom: "2026-11-15", prices: [] })}>
        <BillingNoticeBanner />
      </WithBilling>,
    );
    expect(screen.getByText(/From 15 November 2026, WorkspaceRadar has a paid plan/)).toBeVisible();
    expect(screen.getByText(/€5 a month per domain, or €15 from 26 licensed users/)).toBeVisible();
    expect(screen.getByText(/Finding your savings number stays free/)).toBeVisible();
    expect(screen.getByRole("link", { name: "Read the updated terms" })).toHaveAttribute("href", "/terms");
  });

  it("stays dismissed for this date, and shows again for a new one", async () => {
    const { unmount } = render(
      <WithBilling billing={billingDto({ chargesFrom: "2026-11-15" })}>
        <BillingNoticeBanner />
      </WithBilling>,
    );
    await userEvent.click(screen.getByRole("button", { name: "Got it" }));
    expect(screen.queryByText(/has a paid plan/)).toBeNull();
    expect(window.localStorage.getItem(`${NOTICE_STORAGE_PREFIX}2026-11-15`)).toBe("1");
    unmount();

    render(
      <WithBilling billing={billingDto({ chargesFrom: "2026-12-01" })}>
        <BillingNoticeBanner />
      </WithBilling>,
    );
    expect(screen.getByText(/From 1 December 2026/)).toBeVisible();
  });

  it("shows nothing outside the notice period or before the state is known", () => {
    const { container } = render(
      <WithBilling billing={billingDto({ chargesFrom: null })}>
        <BillingNoticeBanner />
      </WithBilling>,
    );
    expect(container).toBeEmptyDOMElement();
    render(<BillingNoticeBanner />);
    expect(screen.queryByRole("alert")).toBeNull();
  });
});
