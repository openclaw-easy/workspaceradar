/**
 * The weekly briefing, on or off, inline on Home. Switching on is paid; switching off never is,
 * so a domain whose plan lapsed can always stop the emails. Whenever the switch is off-limits or
 * a switch is refused, the admin is told why and what to do next; the switch is never disabled
 * without a reason beside it. Its next run is stated in the tenant's zone, which is when the
 * email actually goes.
 */
import { Alert, Box, Card, FormControlLabel, Link, Stack, Switch, Typography } from "@mui/material";
import { useState } from "react";
import { Link as RouterLink } from "react-router";
import { fetchJson } from "../api/client";
import type { RoutineDto } from "../api/types";
import { useBilling } from "../hooks/useBilling";
import { nextRunText, SIGN_IN_AGAIN_HREF, SIGN_IN_AGAIN_LABEL, SIGN_IN_AGAIN_TEXT } from "../lib/agent";
import { isLocked, PAID_PLAN_NAME } from "../lib/billing";
import { PaidButton } from "./PaidFeature";
import { toneText } from "../theme";

/** Why the switch can't be used, or was refused, and where the admin goes about it. */
interface SwitchNotice {
  text: string;
  severity: "info" | "warning" | "error";
  /** Settings, when the fix is a renewal date declared there. */
  settings: boolean;
  /** The way to sign in, when another admin has connected the domain since this session began. */
  signIn?: boolean;
}

const UNSAVED: SwitchNotice = { text: "That didn't save. Try again in a minute.", severity: "error", settings: false };

/** A `RoutineDto.unavailableReason`, or a refusal's `RoutineRefusal`, as a notice; null for none. */
function routineNotice(reason: string | null | undefined): SwitchNotice | null {
  switch (reason) {
    case "NO_RENEWAL_DATE":
      return { text: "Add your renewal date in Settings to get the countdown.", severity: "info", settings: true };
    case "RENEWAL_DATE_PASSED":
      return { text: "Your renewal date has passed. Update it in Settings.", severity: "warning", settings: true };
    case "PAID_FEATURE":
      return { text: `The weekly briefing is part of ${PAID_PLAN_NAME}.`, severity: "info", settings: false };
    case "SIGN_IN_AGAIN":
      return { text: "Sign in again to turn this on: we need to know where to send it.", severity: "warning", settings: false };
    default:
      return null;
  }
}

/** Why switching failed: the 402's paid line, a 409's reason, or the generic line. */
function switchFailureText(status: number, reason: string | undefined): SwitchNotice {
  if (status === 402) return routineNotice("PAID_FEATURE")!;
  // The guard refuses every write by a replaced admin, switching off too (ruling 37), so not "to turn this on".
  if (reason === "SIGN_IN_AGAIN") return { text: SIGN_IN_AGAIN_TEXT, severity: "warning", settings: false, signIn: true };
  return routineNotice(reason) ?? UNSAVED;
}

function NoticeText({ notice }: { notice: SwitchNotice }) {
  return (
    <>
      {notice.text}
      {notice.signIn && (
        <>
          {" "}
          <Link href={SIGN_IN_AGAIN_HREF}>{SIGN_IN_AGAIN_LABEL}</Link>
        </>
      )}
      {notice.settings && (
        <>
          {" "}
          <Link component={RouterLink} to="/settings">
            Open Settings
          </Link>
        </>
      )}
    </>
  );
}

export default function BriefingSwitch({ routine: initial, timeZone }: { routine: RoutineDto | null; timeZone: string }) {
  const { billing, refresh } = useBilling();
  const locked = isLocked(billing);
  const [routine, setRoutine] = useState(initial);
  const [saving, setSaving] = useState(false);
  const [failure, setFailure] = useState<SwitchNotice | null>(null);
  if (!routine) return null;

  async function toggle(enabled: boolean) {
    setSaving(true);
    setFailure(null);
    const result = await fetchJson<RoutineDto>(`/api/v1/agent/routines/${routine!.kind}`, {
      method: "PUT",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ enabled }),
    });
    setSaving(false);
    if (result.kind === "ok" && result.value) {
      setRoutine(result.value);
      return;
    }
    if (result.kind === "error" && result.status === 402) void refresh();
    setFailure(result.kind === "error" ? switchFailureText(result.status, result.reason) : UNSAVED);
  }

  const paidGate = locked && !routine.enabled;
  const notAvailable = routine.available ? null : (routineNotice(routine.unavailableReason) ?? { ...UNSAVED, text: "Not available right now." });
  // Off and not available: the switch is disabled, so the reason is said beside it. Switching
  // off is always allowed, whatever the reason.
  const blocked = routine.enabled ? null : notAvailable;
  // On and not available: nothing goes until it is, so nothing here may read as if it will.
  const paused: SwitchNotice | null =
    routine.enabled && notAvailable
      ? routine.unavailableReason === "PAID_FEATURE"
        ? { ...notAvailable, text: `Nothing is being sent: the weekly briefing is part of ${PAID_PLAN_NAME}. It picks up again when you subscribe.` }
        : notAvailable
      : null;
  const when = routine.enabled && !paused ? nextRunText(routine, timeZone) : null;
  const to = routine.recipient ? `, to ${routine.recipient}` : "";

  return (
    <Card variant="outlined" component="section" aria-label="Weekly briefing" sx={{ p: { xs: 1.5, md: 2 }, mb: 1 }}>
      <Stack direction={{ xs: "column", sm: "row" }} spacing={1} sx={{ alignItems: { sm: "center" }, justifyContent: "space-between" }}>
        <Box>
          {paidGate ? (
            <Typography component="p" sx={{ fontWeight: 600 }}>
              Weekly briefing
            </Typography>
          ) : (
            <FormControlLabel
              sx={{ m: 0 }}
              control={
                <Switch
                  checked={routine.enabled}
                  disabled={saving || blocked !== null}
                  onChange={(e) => void toggle(e.target.checked)}
                  slotProps={{ input: { role: "switch" } }}
                />
              }
              label={<Typography sx={{ fontWeight: 600 }}>Weekly briefing</Typography>}
            />
          )}
          <Typography component="p" variant="body2" sx={{ color: "text.secondary" }}>
            {when ? `${when}${to}` : "One email a week: the number, what changed and what I propose."}
          </Typography>
          {(blocked ?? paused) && !paidGate && (
            <Typography component="p" variant="body2" sx={{ mt: 0.5, color: (blocked ?? paused)!.severity === "warning" ? toneText("warning") : "text.primary" }}>
              <NoticeText notice={(blocked ?? paused)!} />
            </Typography>
          )}
        </Box>
        {locked && <PaidButton label={routine.enabled ? "Subscribe" : "Turn on"} variant="outlined" size="small" />}
      </Stack>
      {failure && (
        <Alert severity={failure.severity} variant="outlined" sx={{ mt: 1 }} role="alert">
          <NoticeText notice={failure} />
        </Alert>
      )}
    </Card>
  );
}
