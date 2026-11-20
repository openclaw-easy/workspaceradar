/**
 * The pieces every Settings card is built from: the titled card, its hint paragraph, and how a
 * save's outcome reads (`SaveNotice`). Shared by `Settings` and `AgentSettings`, so the agent's
 * cards save and fail in the same words as the plan and price cards beside them.
 */
import CheckCircleRoundedIcon from "@mui/icons-material/CheckCircleRounded";
import { Alert, Card, CardContent, Stack, Typography } from "@mui/material";
import type { ReactNode } from "react";
import type { SaveState } from "../lib/saveState";
import { SignInAgainAlert } from "./SignInAgain";
import { toneText } from "../theme";

export function SaveNotice({ state }: { state: SaveState }) {
  if (state === "saved") {
    return (
      <Stack direction="row" spacing={0.75} sx={{ alignItems: "center", color: toneText("success") }}>
        <CheckCircleRoundedIcon fontSize="small" aria-hidden />
        <Typography component="p" variant="body2" sx={{ fontWeight: 500 }}>
          Saved.
        </Typography>
      </Stack>
    );
  }
  if (state === "error") {
    return (
      <Alert severity="error" variant="outlined">
        We couldn't save that. Try again.
      </Alert>
    );
  }
  if (state === "unknownSku") {
    return (
      <Alert severity="error" variant="outlined">
        That SKU id isn't one of your domain's licences. Copy it from the licence list above or your CSV export.
      </Alert>
    );
  }
  if (state === "signedOut") {
    return (
      <Alert severity="warning" variant="outlined">
        Your session has ended, so nothing was saved. Reload the page to sign in again.
      </Alert>
    );
  }
  if (state === "replaced") return <SignInAgainAlert />;
  if (state === "scanRunning") {
    return (
      <Alert severity="info" variant="outlined">
        A scan is running. Change this once it has finished.
      </Alert>
    );
  }
  return null;
}

/** One settings area: a titled card. `aria-labelledby` ties the section to its heading. */
export function SettingsCard({ id, title, children, anchor }: { id: string; title: string; children: ReactNode; anchor?: string }) {
  return (
    <Card component="section" aria-labelledby={id} id={anchor}>
      <CardContent sx={{ p: { xs: 2.5, md: 3.5 }, "&:last-child": { pb: { xs: 2.5, md: 3.5 } } }}>
        <Typography id={id} variant="h3" component="h2" sx={{ mb: 1 }}>
          {title}
        </Typography>
        {children}
      </CardContent>
    </Card>
  );
}

export function Hint({ children }: { children: ReactNode }) {
  return (
    <Typography component="p" variant="body2" sx={{ color: "text.secondary", mb: 2.5, maxWidth: "70ch" }}>
      {children}
    </Typography>
  );
}
