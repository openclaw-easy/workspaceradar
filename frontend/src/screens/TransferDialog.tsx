/**
 * Data transfer spec (2026-11-21) §3, §7.1: the one place a leaver's files are given to a colleague. The admin chooses the
 * recipient (Radar suggests no one, ruling 1051), may add the calendar, and must tick that it cannot be undone before the
 * button works (ruling 1060). Nothing reaches Google from here: the approval is stored and Radar runs it after its own checks.
 * Without the permission yet, the admin is sent to Google's screen and comes back to this leaver.
 */
import {
  Alert,
  Autocomplete,
  Button,
  Checkbox,
  CircularProgress,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  FormControlLabel,
  FormHelperText,
  TextField,
  Typography,
} from "@mui/material";
import { useEffect, useId, useRef, useState } from "react";
import { requestTransfer, transferOptions } from "../api/client";
import type { TransferDto, TransferOptionsDto } from "../api/types";
import {
  TRANSFER_ACKNOWLEDGE,
  TRANSFER_BEFORE_RELEASE,
  TRANSFER_CALENDAR_HELP,
  TRANSFER_CALENDAR_LABEL,
  TRANSFER_CONFIRM,
  TRANSFER_LOAD_FAILED,
  TRANSFER_NO_RECIPIENTS,
  TRANSFER_NOT_PAID,
  TRANSFER_NOT_UNDONE,
  TRANSFER_RECIPIENT_HELP,
  TRANSFER_RECIPIENT_LABEL,
  TRANSFER_SCOPE_NOTE,
  TRANSFER_WHAT_MOVES,
  transferRefusalText,
  transferTitle,
} from "../lib/transferCopy";

export interface TransferDialogProps {
  seatId: string;
  email: string;
  /**
   * The approval was stored: the transfer as it now stands. [toGoogle]: the admin was sent to Google's permission screen and the
   * browser brought this page back from its back/forward cache (final review M-2), so the transfer waits for the permission.
   */
  onApproved: (t: TransferDto, toGoogle?: boolean) => void;
  onClose: () => void;
  /** Where the browser goes for Google's permission screen; a test replaces it. */
  navigate?: (url: string) => void;
}

type Load = { kind: "loading" } | { kind: "error" } | { kind: "ok"; options: TransferOptionsDto };
type Recipient = { seatId: string; email: string };

export default function TransferDialog({ seatId, email, onApproved, onClose, navigate = (url) => window.location.assign(url) }: TransferDialogProps) {
  const titleId = useId();
  const [load, setLoad] = useState<Load>({ kind: "loading" });
  const [recipient, setRecipient] = useState<Recipient | null>(null);
  const [calendar, setCalendar] = useState(false);
  const [acknowledged, setAcknowledged] = useState(false);
  const [busy, setBusy] = useState(false);
  const [refusal, setRefusal] = useState<string | null>(null);
  // The stored approval while the browser is on its way to Google's screen (final review M-2, ruling 1106).
  const leftFor = useRef<TransferDto | null>(null);

  // A page brought back from the back/forward cache comes back as it was left: busy, Cancel disabled. Close it instead, telling the
  // row the approval is stored and waits for the permission. A page that is loaded again starts afresh and needs none of this.
  useEffect(() => {
    const onShow = (e: PageTransitionEvent) => {
      if (!e.persisted) return;
      setBusy(false);
      const stored = leftFor.current;
      leftFor.current = null;
      if (stored) onApproved(stored, true);
    };
    window.addEventListener("pageshow", onShow);
    return () => window.removeEventListener("pageshow", onShow);
  }, [onApproved]);

  useEffect(() => {
    let cancelled = false;
    void transferOptions(seatId).then((r) => {
      if (cancelled) return;
      setLoad(r.kind === "ok" && r.value ? { kind: "ok", options: r.value } : { kind: "error" });
    });
    return () => {
      cancelled = true;
    };
  }, [seatId]);

  const options = load.kind === "ok" ? load.options : null;
  const blocked = options?.unavailable ?? null;
  const canApprove = options !== null && blocked === null && options.paid && recipient !== null && acknowledged && !busy;

  async function confirm() {
    if (!recipient) return;
    setBusy(true);
    setRefusal(null);
    const r = await requestTransfer(seatId, recipient.seatId, calendar);
    if (r.kind === "ok" && r.value) {
      if (r.value.grantUrl) {
        leftFor.current = r.value.transfer;
        navigate(r.value.grantUrl);
        return;
      }
      onApproved(r.value.transfer);
      return;
    }
    setBusy(false);
    if (r.kind === "error" && r.status === 402) setRefusal(TRANSFER_NOT_PAID);
    else setRefusal(transferRefusalText(r.kind === "error" ? (r.reason ?? r.error) : r.kind === "notFound" ? "NOT_FOUND" : null));
  }

  return (
    <Dialog open onClose={busy ? undefined : onClose} aria-labelledby={titleId} fullWidth maxWidth="sm">
      <DialogTitle id={titleId} sx={{ overflowWrap: "anywhere" }}>
        {transferTitle(email)}
      </DialogTitle>
      <DialogContent>
        <Typography component="p" sx={{ mb: 1 }}>
          {TRANSFER_WHAT_MOVES}
        </Typography>
        <Typography component="p" sx={{ fontWeight: 600, mb: 2 }}>
          {TRANSFER_NOT_UNDONE}
        </Typography>
        {load.kind === "loading" && <CircularProgress size={22} aria-label="Loading the transfer options" />}
        {load.kind === "error" && (
          <Alert severity="error" variant="outlined">
            {TRANSFER_LOAD_FAILED}
          </Alert>
        )}
        {options && blocked !== null && (
          <Alert severity="info" variant="outlined">
            {transferRefusalText(blocked)}
          </Alert>
        )}
        {options && blocked === null && (
          <>
            {!options.paid && (
              <Alert severity="info" variant="outlined" sx={{ mb: 2 }}>
                {TRANSFER_NOT_PAID}
              </Alert>
            )}
            {options.recipients.length === 0 ? (
              <Typography component="p" sx={{ color: "text.secondary" }}>
                {TRANSFER_NO_RECIPIENTS}
              </Typography>
            ) : (
              <Autocomplete
                options={options.recipients}
                value={recipient}
                onChange={(_, v) => setRecipient(v)}
                getOptionLabel={(o) => o.email}
                isOptionEqualToValue={(a, b) => a.seatId === b.seatId}
                disabled={busy}
                renderInput={(params) => <TextField {...params} label={TRANSFER_RECIPIENT_LABEL} helperText={TRANSFER_RECIPIENT_HELP} />}
              />
            )}
            <FormControlLabel
              sx={{ mt: 1.5, alignItems: "flex-start" }}
              control={<Checkbox checked={calendar} onChange={(e) => setCalendar(e.target.checked)} disabled={busy} sx={{ pt: 0.25 }} />}
              label={TRANSFER_CALENDAR_LABEL}
            />
            <FormHelperText sx={{ ml: 4, mt: -0.5 }}>{TRANSFER_CALENDAR_HELP}</FormHelperText>
            <FormControlLabel
              sx={{ mt: 1.5, alignItems: "flex-start" }}
              control={<Checkbox checked={acknowledged} onChange={(e) => setAcknowledged(e.target.checked)} disabled={busy} sx={{ pt: 0.25 }} />}
              label={TRANSFER_ACKNOWLEDGE}
            />
            <Typography component="p" variant="body2" sx={{ color: "text.secondary", mt: 1.5 }}>
              {TRANSFER_BEFORE_RELEASE}
            </Typography>
            {options.needsGrant && (
              <Typography component="p" variant="body2" sx={{ color: "text.secondary", mt: 1 }}>
                {TRANSFER_SCOPE_NOTE}
              </Typography>
            )}
          </>
        )}
        {refusal && (
          <Alert severity="error" variant="outlined" role="alert" sx={{ mt: 2 }}>
            {refusal}
          </Alert>
        )}
      </DialogContent>
      <DialogActions sx={{ px: 3, pb: 2 }}>
        <Button onClick={onClose} disabled={busy}>
          Cancel
        </Button>
        <Button variant="contained" color="warning" onClick={() => void confirm()} disabled={!canApprove}>
          {TRANSFER_CONFIRM}
        </Button>
      </DialogActions>
    </Dialog>
  );
}
