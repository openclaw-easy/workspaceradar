/**
 * Data transfer spec (2026-11-21) §7.2: a suspended leaver's file transfer on the checklist. Where the newest one stands, in
 * Google's terms (only Google's own "completed" reads as done), and the one button that opens the transfer dialog while a
 * transfer can be approved. A transfer that is only waiting can be withdrawn; once it has started there is no undo.
 * Rendered only when the server sent `dataTransfer` (the feature is on for the tenant and the leaver is suspended).
 */
import { Alert, Box, Button, Chip, Typography } from "@mui/material";
import { useState } from "react";
import type { LeaverTransferDto, TransferDto } from "../api/types";
import { withdrawApproval } from "../lib/actions";
import { featureGrantUrl } from "../lib/actions";
import { TRANSFER_BUTTON, transferStatusLabel, transferStatusText, transferStatusTone } from "../lib/transferCopy";
import TransferDialog from "./TransferDialog";

export interface LeaverTransferProps {
  seatId: string;
  email: string;
  transfer: LeaverTransferDto;
}

export default function LeaverTransfer({ seatId, email, transfer }: LeaverTransferProps) {
  // What this page learnt since it loaded: an approval or a withdrawal here, before the next reload says so itself.
  const [latest, setLatest] = useState<TransferDto | undefined>(transfer.latest);
  const [offer, setOffer] = useState(transfer.offer);
  const [open, setOpen] = useState(false);
  const [note, setNote] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  async function withdraw(t: TransferDto) {
    setBusy(true);
    const r = await withdrawApproval(t.proposalId);
    setBusy(false);
    if (r.kind === "withdrawn") {
      setLatest({ ...t, status: "NOT_SENT", withdrawable: false });
      setOffer(true);
      setNote("Withdrawn. Nothing was asked of Google.");
    } else if (r.kind === "failed") setNote(r.text);
    else setNote("Too late to withdraw: Radar has started it.");
  }

  return (
    <Box sx={{ mt: 1.5 }} data-testid={`leaver-transfer-${seatId}`}>
      {latest && (
        <Typography component="p" variant="body2" sx={{ mb: 1 }}>
          <Chip size="small" variant="outlined" color={transferStatusTone(latest.status)} label={transferStatusLabel(latest.status)} sx={{ mr: 1 }} />
          {transferStatusText(latest)}
        </Typography>
      )}
      {latest?.status === "WAITING" && latest.holdReason === "SCOPE_REQUIRED" && (
        <Button size="small" href={featureGrantUrl("DATA_TRANSFER", `/people#leaver-${seatId}`)} sx={{ mr: 1 }}>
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
          onApproved={(t) => {
            setLatest(t);
            setOffer(false);
            setOpen(false);
            setNote(null);
          }}
        />
      )}
    </Box>
  );
}
