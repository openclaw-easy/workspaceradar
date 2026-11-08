/**
 * The one-time notice that the weekly briefing came on with the subscription (agent step 3 spec
 * §1.1). Shown only while the routine was switched on by the upgrade, within 14 days of it, and
 * until the admin closes it; the close is remembered in this browser only. Storage can be
 * unavailable (private window, blocked site data): the notice then simply shows, and closes for
 * this visit.
 */
import CloseRoundedIcon from "@mui/icons-material/CloseRounded";
import { Alert, IconButton, Link } from "@mui/material";
import { useState } from "react";
import { Link as RouterLink } from "react-router";
import type { RoutineDto } from "../api/types";

const FOURTEEN_DAYS_MS = 14 * 24 * 60 * 60 * 1000;
const key = (tenantId: string) => `wr.upgradeNotice.${tenantId}`;

function wasClosed(tenantId: string): boolean {
  try {
    return window.localStorage.getItem(key(tenantId)) !== null;
  } catch {
    return false;
  }
}

function remember(tenantId: string) {
  try {
    window.localStorage.setItem(key(tenantId), "1");
  } catch {
    /* closes for this visit only */
  }
}

export default function UpgradeNotice({ tenantId, routines }: { tenantId: string; routines: RoutineDto[] }) {
  const [closed, setClosed] = useState(() => wasClosed(tenantId));
  // Read once, when the notice mounts: an impure clock does not belong in render.
  const [now] = useState(() => Date.now());
  const routine = routines.find((r) => r.kind === "WEEKLY_BRIEFING");
  if (closed || !routine || !routine.enabled || routine.enabledVia !== "UPGRADE" || routine.enabledAt === null) return null;
  const age = now - Date.parse(routine.enabledAt);
  if (Number.isNaN(age) || age > FOURTEEN_DAYS_MS) return null;

  return (
    <Alert
      severity="info"
      variant="outlined"
      sx={{ mb: 2.5 }}
      action={
        <IconButton
          size="small"
          color="inherit"
          aria-label="Close this notice"
          onClick={() => {
            remember(tenantId);
            setClosed(true);
          }}
        >
          <CloseRoundedIcon fontSize="small" />
        </IconButton>
      }
    >
      Your weekly briefing is on: Mondays from 07:00 to {routine.recipient ?? "you"}. Turn it off in{" "}
      <Link component={RouterLink} to="/settings">
        Settings
      </Link>
      .
    </Alert>
  );
}
