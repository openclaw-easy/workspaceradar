/**
 * The billing state, read once per signed-in view (spec §4.3: "the frontend reads GET
 * /api/v1/billing once per session view and renders locked cards; the 402 is the backstop").
 *
 * Without a provider -- every screen rendered on its own, as most tests do -- `billing` is null,
 * which every screen reads as unlocked: billing never changes a screen nobody asked it to.
 */
import { createContext, useContext } from "react";
import type { BillingDto } from "../api/types";

export interface BillingContextValue {
  billing: BillingDto | null;
  /** Asks the server again; resolves to the fresh state, or null when it couldn't be read. */
  refresh: () => Promise<BillingDto | null>;
  /** Opens Settings → Plan, where the upgrade is chosen. */
  openPlan: () => void;
}

export const BillingContext = createContext<BillingContextValue>({
  billing: null,
  refresh: async () => null,
  openPlan: () => {},
});

export function useBilling(): BillingContextValue {
  return useContext(BillingContext);
}
