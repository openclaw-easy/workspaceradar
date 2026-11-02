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
 *
 * **Afterwards the app is no longer signed in.** `onDisconnected` tells `App`, which drops the
 * nav and every signed-in screen -- they were still live over a tenant whose data had just been
 * deleted. The outcome is not dropped with them: `App` shows the same `DisconnectedNotice`, since
 * when Google did not confirm the revoke it is the only place the admin is told to finish the
 * job in the Admin console.
 */
import LinkOffRoundedIcon from "@mui/icons-material/LinkOffRounded";
import { Alert, Box, Button, Card, CardContent, Link, Stack, Typography } from "@mui/material";
import { alpha } from "@mui/material/styles";
import { useEffect, useRef, useState } from "react";
import { fetchJson } from "../api/client";
import { isSignInAgain } from "../lib/agent";
import { SignInAgainAlert } from "./SignInAgain";
import type { DisconnectResultDto } from "../api/types";
import { formatLongDate } from "../format/date";
import { useBilling } from "../hooks/useBilling";

export const DELETE_CONTROL_LABEL = "Disconnect and delete this app's copy of your data";

type Phase =
  | { kind: "idle" }
  | { kind: "confirming" }
  | { kind: "pending" }
  | { kind: "done"; revokedAtGoogle: boolean }
  | { kind: "expired" }
  | { kind: "replaced" }
  | { kind: "error" };

export interface DisconnectOutcome {
  revokedAtGoogle: boolean;
}

export interface DisconnectSectionProps {
  primaryDomain: string;
  /** Called once the server confirms the disconnect -- never on a failure or an expired session.
   *  Optional: rendered on its own, the section shows the outcome in place. */
  onDisconnected?: (outcome: DisconnectOutcome) => void;
}

function DisconnectSection({ primaryDomain, onDisconnected }: DisconnectSectionProps) {
  const { billing } = useBilling();
  // Billing spec §4.7: disconnecting sets a running subscription to end with the period paid, and
  // cancels an overdue one at once, since that period was never paid.
  const overdue = billing?.status === "past_due";
  const paidPlanEnd =
    billing?.enabled && billing.paid && !billing.complimentary && billing.currentPeriodEnd
      ? formatLongDate(billing.currentPeriodEnd.slice(0, 10))
      : null;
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
      onDisconnected?.({ revokedAtGoogle: result.value.revokedAtGoogle });
    } else if (result.kind === "unauthenticated") {
      setPhase({ kind: "expired" });
    } else if (isSignInAgain(result)) {
      setPhase({ kind: "replaced" });
    } else {
      setPhase({ kind: "error" });
    }
  }

  return (
    <Card
      component="section"
      aria-labelledby="settings-disconnect-heading"
      // Set apart as the one irreversible action on the screen, without shouting: a tinted edge,
      // not a red card. It deletes OUR copy of the data, and must not look like an alarm about
      // the customer's Workspace.
      sx={{ borderColor: (t) => alpha(t.palette.error.main, 0.3) }}
    >
      <CardContent sx={{ p: { xs: 2.5, md: 3.5 }, "&:last-child": { pb: { xs: 2.5, md: 3.5 } } }}>
        <Typography id="settings-disconnect-heading" variant="h3" component="h2" sx={{ mb: 1 }}>
          Disconnect
        </Typography>

        {phase.kind === "idle" && (
          <>
            <Typography component="p" variant="body2" sx={{ color: "text.secondary", mb: 2.5 }}>
              Stop this app reading your domain, and remove everything it has stored about it.
            </Typography>
            <Button
              type="button"
              variant="outlined"
              color="error"
              startIcon={<LinkOffRoundedIcon />}
              onClick={() => setPhase({ kind: "confirming" })}
            >
              Disconnect this domain…
            </Button>
          </>
        )}

        {(phase.kind === "confirming" || phase.kind === "pending") && (
          <Box
            role="group"
            aria-labelledby="settings-disconnect-confirm-heading"
            sx={{ mt: 1, p: { xs: 2, md: 2.5 }, borderRadius: 1, bgcolor: (t) => alpha(t.palette.error.main, 0.04), border: 1, borderColor: (t) => alpha(t.palette.error.main, 0.2) }}
          >
            <Typography id="settings-disconnect-confirm-heading" variant="h4" component="h3" sx={{ mb: 1 }}>
              Disconnect {primaryDomain}?
            </Typography>
            <Typography component="p" variant="body2">
              This will:
            </Typography>
            <Box component="ul" sx={{ typography: "body2", pl: 2.5, my: 1 }}>
              <li>withdraw this app&apos;s access to your Google Workspace, and</li>
              <li>
                delete everything it has stored about your domain: every user&apos;s email address and
                org unit, their activity record, each scan&apos;s results and the raw Google responses
                behind them, and any prices you declared.
              </li>
            </Box>
            <Typography component="p" variant="body2" sx={{ fontWeight: 600, mb: 1 }}>
              Nothing in your Google Workspace changes. No user, licence or file is removed or altered.
            </Typography>
            {paidPlanEnd && (
              <Typography component="p" variant="body2" sx={{ fontWeight: 600, mb: 1 }}>
                {overdue ? "Your paid plan ends now" : `Your paid plan ends on ${paidPlanEnd}`}; you won&apos;t be charged again.
              </Typography>
            )}
            <Typography component="p" variant="body2" sx={{ color: "text.secondary", mb: 2 }}>
              This can&apos;t be undone. To use the app again you would connect afresh.
            </Typography>
            <Stack direction={{ xs: "column", sm: "row" }} spacing={1.5}>
              <Button
                type="button"
                variant="outlined"
                ref={keepRef}
                onClick={() => setPhase({ kind: "idle" })}
                disabled={phase.kind === "pending"}
              >
                Keep connected
              </Button>
              <Button
                type="button"
                variant="contained"
                color="error"
                onClick={disconnect}
                disabled={phase.kind === "pending"}
              >
                {DELETE_CONTROL_LABEL}
              </Button>
            </Stack>
          </Box>
        )}

        {phase.kind === "done" && (
          <DisconnectedNotice primaryDomain={primaryDomain} revokedAtGoogle={phase.revokedAtGoogle} />
        )}

        {phase.kind === "replaced" && <SignInAgainAlert />}

        {phase.kind === "expired" && (
          <Alert severity="warning" variant="outlined">
            Your session has expired. Sign in again to disconnect.
          </Alert>
        )}

        {phase.kind === "error" && (
          // Deliberately not "nothing was deleted": a failure can come after the delete, and this
          // screen cannot tell which. It says only what it knows.
          <Alert severity="error" variant="outlined">
            Disconnecting didn&apos;t complete. Reload the page to check whether you are still
            connected, then try again.
          </Alert>
        )}
      </CardContent>
    </Card>
  );
}

export interface DisconnectedNoticeProps extends DisconnectOutcome {
  primaryDomain: string;
  /** Handles "Return to the start" in place. Without it the link reloads `/`, which re-checks
   *  the session and lands on Connect the long way round. */
  onReturn?: () => void;
}

/** What a confirmed disconnect did -- and, when Google did not confirm the revoke, what is left
 *  for the admin to do. Shared with `App`, which shows it after leaving the signed-in screens. */
export function DisconnectedNotice({ primaryDomain, revokedAtGoogle, onReturn }: DisconnectedNoticeProps) {
  return (
    <Alert severity={revokedAtGoogle ? "success" : "warning"} variant="outlined" role="status">
      {revokedAtGoogle ? (
        <>
          Disconnected. This app no longer has access to {primaryDomain}, and everything it stored
          about it has been deleted.
        </>
      ) : (
        <>
          Everything this app stored about {primaryDomain} has been deleted, but Google did not
          confirm that its access was withdrawn. To be certain, remove this app&apos;s access in your
          Google Admin console.
        </>
      )}{" "}
      <Link
        href="/"
        onClick={
          onReturn
            ? (event) => {
                event.preventDefault();
                onReturn();
              }
            : undefined
        }
      >
        Return to the start
      </Link>
    </Alert>
  );
}

export default DisconnectSection;
