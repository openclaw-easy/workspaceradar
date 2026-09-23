import { useEffect, useState } from "react";

/**
 * The one hook every animated surface checks. The two-stage paint's write-in (`Reconciliation`)
 * is the only orchestrated motion in this app (plan: "Motion" section) -- this is how it learns
 * to skip itself and render the final state immediately instead.
 */
const QUERY = "(prefers-reduced-motion: reduce)";

function currentlyReduced(): boolean {
  if (typeof window === "undefined" || typeof window.matchMedia !== "function") return false;
  return window.matchMedia(QUERY).matches;
}

export function usePrefersReducedMotion(): boolean {
  const [reduced, setReduced] = useState(currentlyReduced);

  useEffect(() => {
    if (typeof window === "undefined" || typeof window.matchMedia !== "function") return;
    const mql = window.matchMedia(QUERY);
    const listener = () => setReduced(mql.matches);
    mql.addEventListener("change", listener);
    return () => mql.removeEventListener("change", listener);
  }, []);

  return reduced;
}
