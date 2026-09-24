/**
 * Disconnect -- withdraw this app's access to the domain and delete everything it has stored.
 *
 * **Rule 8 and why this does not break it.** Rule 8 ("we read; we do not delete") is about the
 * customer's *Workspace*: no user, licence or file. This deletes *our copy* of their data, which
 * a customer is entitled to ask for, and which no privacy policy could promise before this
 * existed (`docs/DATA-INVENTORY.md` §3). The panel says so in as many words, because in a tool
 * whose whole subject is licences, an unexplained "delete" button is exactly the ambiguity Rule
 * 8 exists to prevent.
 *
 * **Two steps, and the first one carries no removal word.** "Disconnect this domain…" only
 * opens the explanation. The one control that deletes anything appears after the admin has
 * read what it does, and `Settings.test.tsx` pins it as the single, exact removal-worded
 * control on the screen -- a narrow, named exception, rather than a guard loosened for
 * everything.
 *
 * Focus lands on "Keep connected", not on the destructive button, when the panel opens: an
 * admin who opened it by accident and presses Enter should end up where they started.
 *
 * Every claim in the copy is one the inventory backs. It says "email addresses", not "names",
 * because no name is stored.
 */
import { useEffect, useRef, useState } from "react";
import { fetchJson } from "../api/client";
import type { DisconnectResultDto } from "../api/types";

export const DELETE_CONTROL_LABEL = "Disconnect and delete this app's copy of your data";

type Phase =
  | { kind: "idle" }
  | { kind: "confirming" }
  | { kind: "pending" }
  | { kind: "done"; revokedAtGoogle: boolean }
  | { kind: "expired" }
  | { kind: "error" };

export interface DisconnectSectionProps {
  primaryDomain: string;
}

function DisconnectSection({ primaryDomain }: DisconnectSectionProps) {
  const [phase, setPhase] = useState<Phase>({ kind: "idle" });
  const keepRef = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    if (phase.kind === "confirming") keepRef.current?.focus();
  }, [phase.kind]);

  async function disconnect() {
    setPhase({ kind: "pending" });
    const result = await fetchJson<DisconnectResultDto>("/api/v1/tenant", { method: "DELETE" });
    if (result.kind === "ok" && result.value) {
      setPhase({ kind: "done", revokedAtGoogle: result.value.revokedAtGoogle });
    } else if (result.kind === "unauthenticated") {
      setPhase({ kind: "expired" });
    } else {
      setPhase({ kind: "error" });
    }
  }

  return (
    <section className="settings__section" aria-labelledby="settings-disconnect-heading">
      <h2 id="settings-disconnect-heading">Disconnect</h2>

      {phase.kind === "idle" && (
        <>
          <p className="settings__hint">
            Stop this app reading your domain, and remove everything it has stored about it.
          </p>
          <button type="button" className="settings__disconnect" onClick={() => setPhase({ kind: "confirming" })}>
            Disconnect this domain…
          </button>
        </>
      )}

      {(phase.kind === "confirming" || phase.kind === "pending") && (
        <div className="settings__disconnect-confirm" role="group" aria-labelledby="settings-disconnect-confirm-heading">
          <h3 id="settings-disconnect-confirm-heading">Disconnect {primaryDomain}?</h3>
          <p>This will:</p>
          <ul>
            <li>withdraw this app&apos;s access to your Google Workspace, and</li>
            <li>
              delete everything it has stored about your domain: every user&apos;s email address and
              org unit, their activity record, each scan&apos;s results and the raw Google responses
              behind them, and any prices you declared.
            </li>
          </ul>
          <p className="settings__disconnect-safe">
            Nothing in your Google Workspace changes. No user, licence or file is removed or altered.
          </p>
          <p>This can&apos;t be undone. To use the app again you would connect afresh.</p>
          <div className="settings__disconnect-actions">
            <button type="button" ref={keepRef} onClick={() => setPhase({ kind: "idle" })} disabled={phase.kind === "pending"}>
              Keep connected
            </button>
            <button
              type="button"
              className="settings__disconnect-go"
              onClick={disconnect}
              disabled={phase.kind === "pending"}
            >
              {DELETE_CONTROL_LABEL}
            </button>
          </div>
        </div>
      )}

      {phase.kind === "done" && (
        <div role="status">
          {phase.revokedAtGoogle ? (
            <p>
              Disconnected. This app no longer has access to {primaryDomain}, and everything it stored
              about it has been deleted.
            </p>
          ) : (
            <p>
              Everything this app stored about {primaryDomain} has been deleted, but Google did not
              confirm that its access was withdrawn. To be certain, remove this app&apos;s access in your
              Google Admin console.
            </p>
          )}
          <a href="/">Return to the start</a>
        </div>
      )}

      {phase.kind === "expired" && (
        <p role="alert">Your session has expired. Sign in again to disconnect.</p>
      )}

      {phase.kind === "error" && (
        // Deliberately not "nothing was deleted": a failure can come after the delete, and this
        // screen cannot tell which. It says only what it knows.
        <p role="alert">
          Disconnecting didn&apos;t complete. Reload the page to check whether you are still
          connected, then try again.
        </p>
      )}
    </section>
  );
}

export default DisconnectSection;
