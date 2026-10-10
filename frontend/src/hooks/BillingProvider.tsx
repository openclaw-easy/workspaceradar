/** Reads the billing state once and provides it (see useBilling.ts). */
import { type ReactNode, useCallback, useEffect, useMemo, useState } from "react";
import { fetchJson } from "../api/client";
import type { BillingDto } from "../api/types";
import { BillingContext } from "./useBilling";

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
