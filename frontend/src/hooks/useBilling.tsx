/**
 * The billing state, read once per signed-in view (spec §4.3: "the frontend reads GET
 * /api/v1/billing once per session view and renders locked cards; the 402 is the backstop").
 *
 * Without a provider -- every screen rendered on its own, as most tests do -- `billing` is null,
 * which every screen reads as unlocked: billing never changes a screen nobody asked it to.
 */
import { createContext, type ReactNode, useCallback, useContext, useEffect, useMemo, useState } from "react";
import { fetchJson } from "../api/client";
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

export function BillingProvider({ onOpenPlan, children }: { onOpenPlan: () => void; children: ReactNode }) {
  const [billing, setBilling] = useState<BillingDto | null>(null);

  const refresh = useCallback(async () => {
    const result = await fetchJson<BillingDto>("/api/v1/billing");
    const value = result.kind === "ok" ? result.value : null;
    // A failed read keeps what was known: a blip must not unlock or relock the screens.
    if (value) setBilling(value);
    return value;
  }, []);

  useEffect(() => {
    let cancelled = false;
    void fetchJson<BillingDto>("/api/v1/billing").then((result) => {
      if (!cancelled && result.kind === "ok") setBilling(result.value);
    });
    return () => {
      cancelled = true;
    };
  }, []);

  const value = useMemo(() => ({ billing, refresh, openPlan: onOpenPlan }), [billing, refresh, onOpenPlan]);
  return <BillingContext.Provider value={value}>{children}</BillingContext.Provider>;
}

export function useBilling(): BillingContextValue {
  return useContext(BillingContext);
}
