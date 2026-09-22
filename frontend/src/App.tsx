/**
 * Root component. A small state machine on the session response -- no router library, per the
 * Task 22 brief: unauthenticated -> Connect; authenticated -> Dashboard. Task 21 flagged this
 * routing as unwired; this closes it.
 */
import { useEffect, useState } from "react";
import { fetchJson } from "./api/client";
import type { SessionDto } from "./api/types";
import Connect from "./screens/Connect";
import Dashboard from "./screens/Dashboard";

type SessionState =
  | { kind: "loading" }
  | { kind: "unauthenticated" }
  | { kind: "authenticated"; session: SessionDto };

function App() {
  const [state, setState] = useState<SessionState>({ kind: "loading" });

  useEffect(() => {
    let cancelled = false;

    fetchJson<SessionDto>("/api/v1/session").then((result) => {
      if (cancelled) return;
      if (result.kind === "ok") {
        setState({ kind: "authenticated", session: result.value });
      } else {
        // Any non-ok result -- unauthenticated, notFound, or a transient error -- lands on
        // Connect. Zero-friction onboarding (CLAUDE.md rule 4) means there is nothing to lose
        // by defaulting to the screen that just offers to connect again.
        setState({ kind: "unauthenticated" });
      }
    });

    return () => {
      cancelled = true;
    };
  }, []);

  if (state.kind === "loading") return null;
  if (state.kind === "unauthenticated") return <Connect />;
  return <Dashboard sessionCurrency={state.session.currency} />;
}

export default App;
