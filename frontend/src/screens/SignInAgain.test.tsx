/**
 * A write refused because another admin has connected the domain since this session began
 * (`CurrentAdminGuard`, 409 `SIGN_IN_AGAIN`, ruling 37). Trying again never helps, so every screen
 * that writes says why and links to signing in, instead of its generic "try again".
 */
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { TenantPricesDto } from "../api/types";
import { billingDto, jsonResponse, WithBilling } from "../test/billing";
import { render, screen } from "../test/render";
import DisconnectSection, { DELETE_CONTROL_LABEL } from "./DisconnectSection";
import PlanSection from "./PlanSection";
import { SaveNotice } from "./SettingsParts";
import SkuPriceList from "./SkuPriceList";
import { saveStateOf } from "../lib/saveState";

const SENTENCE = "Another admin has connected this domain since you signed in. Signing in again makes you the connected admin in their place.";

async function expectSignInAgain() {
  expect(await screen.findByText(SENTENCE)).toBeVisible();
  expect(screen.getByRole("link", { name: "Sign in again" })).toHaveAttribute("href", "/oauth2/authorize");
}

describe("a write refused with SIGN_IN_AGAIN", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn(async () => jsonResponse(409, { reason: "SIGN_IN_AGAIN" }))));
  afterEach(() => vi.unstubAllGlobals());

  it("Disconnect says so and links to signing in, not 'didn't complete'", async () => {
    const user = userEvent.setup();
    render(<DisconnectSection primaryDomain="example.com" />);
    await user.click(screen.getByRole("button", { name: /disconnect this domain/i }));
    await user.click(screen.getByRole("button", { name: DELETE_CONTROL_LABEL }));
    await expectSignInAgain();
    expect(screen.queryByText(/didn't complete/i)).toBeNull();
  });

  it("the Plan card says so, whether upgrading or opening the subscription page", async () => {
    render(
      <WithBilling billing={billingDto()}>
        <PlanSection navigate={vi.fn()} />
      </WithBilling>,
    );
    await userEvent.click(screen.getByRole("button", { name: "Upgrade" }));
    await expectSignInAgain();
    expect(screen.queryByText(/couldn't open the checkout/)).toBeNull();
  });

  it("the seats dialog says so when saving", async () => {
    const prices: TenantPricesDto = {
      currency: "EUR",
      skus: [
        {
          skuId: "1010020028",
          skuName: "Google Workspace Business Standard",
          seatCount: 31,
          listPrice: { minorUnits: 1360, currency: "EUR" },
          declaredPrice: null,
          committedSeats: null,
        },
      ],
    } as TenantPricesDto;
    vi.mocked(fetch).mockImplementation(async (_url, init) =>
      init?.method ? jsonResponse(409, { reason: "SIGN_IN_AGAIN" }) : jsonResponse(200, prices),
    );
    const user = userEvent.setup();
    render(<SkuPriceList onPick={vi.fn()} planType="ANNUAL_COMMITMENT" />);
    await user.click(await screen.findByRole("button", { name: /enter the seats you pay for/i }));
    await user.type(screen.getByLabelText("Seats on your invoice"), "40");
    await user.click(screen.getByRole("button", { name: "Save seats" }));
    await expectSignInAgain();
    expect(screen.queryByText(/couldn't save that/)).toBeNull();
  });

  it("a Settings save reads as its own state, not as a failure to try again", () => {
    expect(saveStateOf({ kind: "error", reason: "SIGN_IN_AGAIN" })).toBe("replaced");
    expect(saveStateOf({ kind: "error", reason: "SOMETHING_ELSE" })).toBe("error");
  });

  it("SaveNotice links to signing in", async () => {
    render(<SaveNotice state="replaced" />);
    await expectSignInAgain();
  });
});
