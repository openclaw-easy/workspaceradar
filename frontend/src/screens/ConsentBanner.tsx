import { Button, Link, Paper, Stack, Typography } from "@mui/material";
import { useEffect, useState, type ReactNode } from "react";
import {
  analyticsAllowedHere,
  loadAnalytics,
  readConsent,
  stopAnalytics,
  writeConsent,
  type Consent,
} from "../lib/analytics";

type Props = {
  /** Whether this page may load GA at all; defaults to "only on the real site". */
  enabled?: boolean;
  /** Bumped by "Cookie settings" to show the banner again after a choice. */
  reopen?: number;
};

/**
 * The cookie consent for Google Analytics on the start page. A bar at the bottom that never
 * covers or delays Connect (CLAUDE.md Rule 4): ignoring it is a valid answer, and means no.
 * Accept and Decline are the same size and weight, so neither is the nudged choice.
 */
function ConsentBanner({ enabled = analyticsAllowedHere(), reopen = 0 }: Props): ReactNode {
  const [consent, setConsent] = useState<Consent | null>(() => (enabled ? readConsent() : null));
  // The `reopen` value at the last answer: the banner shows until there is an answer, and again
  // whenever "Cookie settings" bumps `reopen` past it. null = never answered.
  const [answeredAt, setAnsweredAt] = useState<number | null>(() => (consent === null ? null : reopen));

  // A choice made on an earlier visit is applied on load.
  useEffect(() => {
    if (enabled && consent === "granted") loadAnalytics();
  }, [enabled, consent]);

  const open = enabled && (answeredAt === null || reopen > answeredAt);
  if (!open) return null;

  const choose = (choice: Consent) => {
    writeConsent(choice);
    if (choice === "denied") stopAnalytics();
    setConsent(choice);
    setAnsweredAt(reopen);
  };

  return (
    <Paper
      role="region"
      aria-label="Cookie consent"
      elevation={8}
      sx={{
        position: "fixed",
        left: { xs: 12, sm: 24 },
        right: { xs: 12, sm: "auto" },
        bottom: { xs: 12, sm: 24 },
        maxWidth: 520,
        p: 2.5,
        zIndex: (t) => t.zIndex.snackbar,
      }}
    >
      <Typography variant="body2" component="p" sx={{ mb: 1.5 }}>
        May we use Google Analytics cookies to see how visitors find this page? Only if you agree, and
        only on this start page, never inside the app.{" "}
        <Link href="/privacy" underline="always">
          Privacy policy
        </Link>
      </Typography>
      <Stack direction="row" spacing={1.5}>
        <Button variant="outlined" onClick={() => choose("granted")}>
          Accept
        </Button>
        <Button variant="outlined" onClick={() => choose("denied")}>
          Decline
        </Button>
      </Stack>
    </Paper>
  );
}

export default ConsentBanner;
