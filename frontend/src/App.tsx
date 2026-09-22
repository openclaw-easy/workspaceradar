/**
 * Root component. A small state machine on the session response -- no router library, per the
 * Task 22 brief: unauthenticated -> Connect; authenticated -> a two-screen switch between
 * Dashboard and Seats. Task 21 flagged the session routing as unwired; Task 22 closed that. Task
 * 23's ruling closes a second gap the same review flagged: `Seats` was built with no way to
 * reach it, so this file now also owns a minimal `view` switch -- two buttons, local state, no
 * router library, per the same "no router" constraint the session switch already follows. Task
 * 25 (Settings) extends this same switch rather than introducing a second mechanism.
 *
 * Job creation moves here from `Dashboard` (Task 23's ruling). Both screens the nav can reach
 * need to look at the *same* scan, and `Dashboard` previously created its own job in local state
 * with no way for a sibling screen to see the id. `Dashboard`'s own self-creating fallback
 * (`jobId?: string`, and a POST of its own when the prop is absent) is untouched -- it still
 * exists for any caller that renders `Dashboard` on its own, tested directly in
 * `Dashboard.test.tsx`. Here, `App` always has a real `jobId` by the time it renders the nav, so
 * it passes it down as a prop and neither screen's own creation path ever fires.
 */
import { useEffect, useState } from "react";
import { fetchJson } from "./api/client";
import type { ScanCreatedDto, SessionDto } from "./api/types";
import Connect from "./screens/Connect";
import Dashboard from "./screens/Dashboard";
import Seats from "./screens/Seats";
import Settings from "./screens/Settings";
import "./App.css";

type SessionState =
  | { kind: "loading" }
  | { kind: "unauthenticated" }
  | { kind: "authenticated"; session: SessionDto };

type View = "dashboard" | "seats" | "settings";

function App() {
  const [state, setState] = useState<SessionState>({ kind: "loading" });
  const [jobId, setJobId] = useState<string | null>(null);
  const [jobCreationFailed, setJobCreationFailed] = useState(false);
  const [view, setView] = useState<View>("dashboard");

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

  useEffect(() => {
    if (state.kind !== "authenticated") return;
    let cancelled = false;

    fetchJson<ScanCreatedDto>("/api/v1/scans", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({}),
    }).then((result) => {
      if (cancelled) return;
      if (result.kind === "ok" && result.value?.jobId) {
        setJobId(result.value.jobId);
      } else {
        setJobCreationFailed(true);
      }
    });

    return () => {
      cancelled = true;
    };
  }, [state.kind]);

  if (state.kind === "loading") return null;
  if (state.kind === "unauthenticated") return <Connect />;

  if (jobCreationFailed) {
    return (
      <main className="app__notice-page">
        <p role="alert">We could not start a scan. Reload the page to try again.</p>
      </main>
    );
  }

  if (jobId === null) {
    return (
      <main className="app__notice-page">
        <p>Reading your directory…</p>
      </main>
    );
  }

  return (
    <>
      <nav className="app__nav" aria-label="Main">
        <button
          type="button"
          onClick={() => setView("dashboard")}
          aria-current={view === "dashboard" ? "page" : undefined}
        >
          Dashboard
        </button>
        <button
          type="button"
          onClick={() => setView("seats")}
          aria-current={view === "seats" ? "page" : undefined}
        >
          Seats
        </button>
        <button
          type="button"
          onClick={() => setView("settings")}
          aria-current={view === "settings" ? "page" : undefined}
        >
          Settings
        </button>
      </nav>
      {view === "dashboard" && <Dashboard jobId={jobId} sessionCurrency={state.session.currency} />}
      {view === "seats" && <Seats jobId={jobId} sessionCurrency={state.session.currency} />}
      {view === "settings" && <Settings session={state.session} jobId={jobId} />}
    </>
  );
}

export default App;
