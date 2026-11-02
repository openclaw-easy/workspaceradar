/**
 * The 30 days' notice the terms promise before charging (docs/superpowers/specs/2026-10-10-billing-design.md
 * §7.2): a dismissible banner on the dashboard from the day the new terms are published until charges
 * start. The server sends `chargesFrom` only during that period. Dismissal is a per-viewer convenience
 * in localStorage, keyed by the date, so a changed date is announced again.
 */
import { Alert, Button, Link } from "@mui/material";
import { useState } from "react";
import { formatLongDate } from "../format/date";
import { useBilling } from "../hooks/useBilling";
import { LIST_PRICES_SENTENCE } from "../lib/billing";
import { PRODUCT_NAME } from "../lib/copy";

export const NOTICE_STORAGE_PREFIX = "wr-billing-notice-dismissed-";

function wasDismissed(chargesFrom: string): boolean {
  try {
    return window.localStorage.getItem(`${NOTICE_STORAGE_PREFIX}${chargesFrom}`) === "1";
  } catch {
    return false;
  }
}

function rememberDismissed(chargesFrom: string) {
  try {
    window.localStorage.setItem(`${NOTICE_STORAGE_PREFIX}${chargesFrom}`, "1");
  } catch {
    // Private mode or blocked storage: the banner simply shows again next time.
  }
}

export default function BillingNoticeBanner() {
  const { billing } = useBilling();
  const chargesFrom = billing?.chargesFrom ?? null;
  const [dismissedFor, setDismissedFor] = useState<string | null>(null);

  if (chargesFrom === null || dismissedFor === chargesFrom || wasDismissed(chargesFrom)) return null;

  return (
    <Alert
      severity="info"
      variant="outlined"
      sx={{ mb: 2.5 }}
      action={
        <Button
          color="inherit"
          size="small"
          onClick={() => {
            rememberDismissed(chargesFrom);
            setDismissedFor(chargesFrom);
          }}
        >
          Got it
        </Button>
      }
    >
      From {formatLongDate(chargesFrom)}, {PRODUCT_NAME} has a paid plan, {LIST_PRICES_SENTENCE}, for scans any time,
      weekly rescans with the weekly briefing, approved actions, history, AI seats and exports. Finding your savings number stays free: one full scan every 30
      days. <Link href="/terms">Read the updated terms</Link>.
    </Alert>
  );
}
