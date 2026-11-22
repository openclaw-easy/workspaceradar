/**
 * Data transfer spec (2026-11-21) §7.2: a suspended leaver's file transfer on the checklist. Where the newest one stands, in
 * Google's terms (only Google's own "completed" reads as done), and the one button that opens the transfer dialog while a
 * transfer can be approved. A transfer that is only waiting can be withdrawn; once it has started there is no undo.
 * Rendered only when the server sent `dataTransfer` (the feature is on for the tenant and the leaver is suspended).
 *
 * Review M-10: the run is asynchronous, so after an approval, and on coming back from Google's permission screen to this leaver
 * with the permission given, the row is read again every few seconds for a short while, until it leaves "Waiting to start". A new
 * answer from the page (a reload) replaces what this row learnt.
 *
 * Final review M-1 (ruling 1105): every return from Google's screen to this leaver says what happened, in the row, and takes its
 * parameters out of the address. Only `granted=1` starts the reads: after a refused or closed screen "Allow in Google" stays.
 */
import { Alert, Box, Button, Chip, Typography } from "@mui/material";
import { useEffect, useState } from "react";
import { useGrantNotice } from "../hooks/useGrantNotice";
import { leaverTransfer } from "../api/client";
import type { LeaverTransferDto, TransferDto } from "../api/types";
import { featureGrantUrl, GRANT_MARK, withdrawApproval } from "../lib/actions";
import { TRANSFER_BUTTON, transferStatusLabel, transferStatusText, transferStatusTone } from "../lib/transferCopy";
import TransferDialog from "./TransferDialog";

export interface LeaverTransferProps {
  seatId: string;
  email: string;
  transfer: LeaverTransferDto;
  /** How often to read the row again while it waits, in ms. */
  pollMs?: number;
  /** How many reads at most, after an approval or a return from Google. */
  pollTimes?: number;
}

export default function LeaverTransfer({ seatId, email, transfer, pollMs = 3000, pollTimes = 20 }: LeaverTransferProps) {
  const [latest, setLatest] = useState<TransferDto | undefined>(transfer.latest);
  const [offer, setOffer] = useState(transfer.offer);
  const [open, setOpen] = useState(false);
  const [note, setNote] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  // The return trip from Google's screen to this leaver (`/people?grant=DATA_TRANSFER&granted=1#leaver-{seat}`), read once.
  const grantNotice = useGrantNotice("DATA_TRANSFER", `#leaver-${seatId}`);
  const [polls, setPolls] = useState(0);
  const granted = grantNotice?.severity === "success";
  useEffect(() => {
    if (granted) setPolls(pollTimes);
  }, [granted, pollTimes]);

  // A newer answer from the page wins over what this row learnt (M-10).
  const serverKey = `${transfer.offer}|${transfer.latest?.proposalId ?? ""}|${transfer.latest?.status ?? ""}|${transfer.latest?.holdReason ?? ""}`;
  useEffect(() => {
    setLatest(transfer.latest);
    setOffer(transfer.offer);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [serverKey]);

  useEffect(() => {
    if (polls <= 0) return;
    const timer = setTimeout(() => {
      void leaverTransfer(seatId).then((r) => {
        if (r.kind === "ok" && r.value) {
          setLatest(r.value.latest);
          setOffer(r.value.offer);
          // Done waiting once it is no longer waiting to start, or is waiting for something only the admin gives.
          const waiting = r.value.latest?.status === "WAITING";
          setPolls((n) => (waiting ? n - 1 : 0));
        } else setPolls(0);
      });
    }, pollMs);
    return () => clearTimeout(timer);
  }, [polls, pollMs, seatId]);

  async function withdraw(t: TransferDto) {
    setBusy(true);
    const r = await withdrawApproval(t.proposalId);
    setBusy(false);
    if (r.kind === "withdrawn") {
      setLatest({ ...t, status: "NOT_SENT", withdrawable: false, holdReason: null, expiresAt: null });
      setOffer(true);
      setNote("Withdrawn. Nothing was asked of Google.");
    } else if (r.kind === "failed") setNote(r.text);
    else setNote("Too late to withdraw: Radar has started it.");
  }

  return (
    <Box sx={{ mt: 1.5 }} data-testid={`leaver-transfer-${seatId}`}>
      {grantNotice && (
        <Alert severity={grantNotice.severity} variant="outlined" sx={{ mb: 1 }} role={grantNotice.severity === "error" ? "alert" : "status"}>
          {grantNotice.text}
        </Alert>
      )}
      {latest && (
        <Typography component="p" variant="body2" sx={{ mb: 1 }}>
          <Chip size="small" variant="outlined" color={transferStatusTone(latest.status)} label={transferStatusLabel(latest.status)} sx={{ mr: 1 }} />
          {transferStatusText(latest)}
        </Typography>
      )}
      {/* Ruling 1102 (R-1): a transfer whose status cannot be read for want of the permission offers it too, not only a waiting one. */}
      {((latest?.status === "WAITING" && latest.holdReason === "SCOPE_REQUIRED") || latest?.needsGrant === true) && polls === 0 && (
        <Button size="small" href={featureGrantUrl("DATA_TRANSFER", `/people?${GRANT_MARK}=DATA_TRANSFER#leaver-${seatId}`)} sx={{ mr: 1 }}>
          Allow in Google
        </Button>
      )}
      {latest?.withdrawable && (
        <Button size="small" disabled={busy} onClick={() => void withdraw(latest)} sx={{ mr: 1 }}>
          Withdraw
        </Button>
      )}
      {offer && (
        <Button size="small" variant="outlined" onClick={() => setOpen(true)}>
          {TRANSFER_BUTTON}
        </Button>
      )}
      {note && (
        <Alert severity="info" variant="outlined" sx={{ mt: 1 }} role="status">
          {note}
        </Alert>
      )}
      {open && (
        <TransferDialog
          seatId={seatId}
          email={email}
          onClose={() => setOpen(false)}
          onApproved={(t, toGoogle) => {
            setLatest(t);
            setOffer(false);
            setOpen(false);
            setNote(null);
            // Back from Google's screen by the browser's Back button (M-2): nothing to wait for, "Allow in Google" stays.
            if (!toGoogle) setPolls(pollTimes);
          }}
        />
      )}
    </Box>
  );
}
