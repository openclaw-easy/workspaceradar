import { useEffect, useState } from "react";
import { usePrefersReducedMotion } from "./usePrefersReducedMotion";

/**
 * Spec 2026-11-20 §2.4, ruling 293: brings the section the address's hash names into view, on arrival and on a later
 * `hashchange`, once [ready] (the section is rendered). Only for [ids], so a hash meant for another part of the screen
 * (`#leaver-{seatId}`) is left to its own code. Reads `window.location`, not the router, so a screen rendered without one works.
 */
export function useHashScroll(ids: readonly string[], ready = true): void {
  const [hash, setHash] = useState(() => (typeof window === "undefined" ? "" : window.location.hash.slice(1)));
  const reduced = usePrefersReducedMotion();
  useEffect(() => {
    const onHash = () => setHash(window.location.hash.slice(1));
    window.addEventListener("hashchange", onHash);
    return () => window.removeEventListener("hashchange", onHash);
  }, []);
  const key = ids.join("|");
  useEffect(() => {
    if (!ready || hash === "" || !key.split("|").includes(hash)) return;
    document.getElementById(hash)?.scrollIntoView?.({ block: "start", behavior: reduced ? "auto" : "smooth" });
  }, [ready, hash, key, reduced]);
}
