/**
 * The licences the domain holds, by Google's name, with the price each one is costed at
 * (`GET /api/v1/tenant/prices`). Settings shows it above the price form so the admin picks a
 * licence instead of copying a SKU id from the seat list. Read-only: "Set rate" only fills the
 * form below, which does the writing.
 *
 * A declared rate wins over the list price (spec §2.3), so it is the one shown as "Costed at";
 * a licence with neither is "Not priced" -- never zero (Rule 3).
 */
import EditRoundedIcon from "@mui/icons-material/EditRounded";
import {
  Alert,
  Box,
  Button,
  Chip,
  Dialog,
  DialogActions,
  DialogContent,
  DialogContentText,
  DialogTitle,
  Skeleton,
  Table,
  TableBody,
  TableCell,
  TableContainer,
  TableHead,
  TableRow,
  TextField,
  Typography,
} from "@mui/material";
import { useEffect, useState } from "react";
import { fetchJson } from "../api/client";
import { isSignInAgain } from "../lib/agent";
import { SignInAgainAlert } from "./SignInAgain";
import type { Money, PlanType, TenantPricesDto, TenantSkuPriceDto } from "../api/types";
import { formatMoney } from "../format/money";
import { notSeenText, shortLicenceName } from "../lib/licence";

export interface SkuPriceListProps {
  /** Fills the price form with this SKU. */
  onPick: (sku: TenantSkuPriceDto) => void;
  /** Bumped by the caller after a save, so the list shows what is now in effect. */
  refreshKey?: number;
  /** The declared plan: on Flexible, Google bills per user, so the seats-you-pay-for column has
   *  nothing to find and is replaced by a sentence saying so. */
  planType?: PlanType;
}

const money = (m: Money) => `${formatMoney(m)} ${m.currency}`;
const WIDE_ONLY = { display: { xs: "none", sm: "table-cell" } } as const;

export default function SkuPriceList({ onPick, refreshKey = 0, planType = "UNKNOWN" }: SkuPriceListProps) {
  const [data, setData] = useState<TenantPricesDto | null>(null);
  const [state, setState] = useState<"loading" | "ready" | "hidden">("loading");
  const [ownVersion, setOwnVersion] = useState(0);
  const [editing, setEditing] = useState<TenantSkuPriceDto | null>(null);
  const showSeats = planType !== "FLEXIBLE";

  useEffect(() => {
    let cancelled = false;
    fetchJson<TenantPricesDto>("/api/v1/tenant/prices").then((result) => {
      if (cancelled) return;
      // Shape-checked: anything but a list steps aside rather than breaking Settings.
      if (result.kind === "ok" && Array.isArray(result.value?.skus)) {
        setData(result.value);
        setState("ready");
      } else {
        // The form below still works without the list; it just can't offer the shortcut.
        setState("hidden");
      }
    });
    return () => {
      cancelled = true;
    };
  }, [refreshKey, ownVersion]);

  if (state === "hidden") return null;
  if (state === "loading" || data === null) {
    return <Skeleton variant="rounded" height={120} sx={{ mb: 2.5 }} aria-label="Loading your licences" />;
  }
  const main = data.skus.filter((s) => !s.archivedUserOption);
  const archived = data.skus.filter((s) => s.archivedUserOption);
  if (main.length === 0 && archived.length === 0) {
    return (
      <Typography component="p" variant="body2" sx={{ color: "text.secondary", mb: 2.5 }}>
        Your licences appear here after your first scan.
      </Typography>
    );
  }

  return (
    <>
    {!showSeats && (
      <Typography component="p" variant="body2" sx={{ color: "text.secondary", mb: 1.5 }}>
        On the Flexible plan Google bills per user account, so a licence assigned to no one costs nothing.
      </Typography>
    )}
    <TableContainer sx={{ mb: 3, border: 1, borderColor: "divider", borderRadius: 2 }}>
      <Table size="small" aria-label="Your licences">
        <TableHead>
          <TableRow>
            <TableCell>Licence</TableCell>
            <TableCell align="right">Seats</TableCell>
            {/* Redundant on a phone: "Costed at" already says when it is the list price. */}
            <TableCell align="right" sx={WIDE_ONLY}>List price</TableCell>
            <TableCell align="right">Costed at</TableCell>
            {showSeats && <TableCell align="right">Seats you pay for</TableCell>}
            <TableCell />
          </TableRow>
        </TableHead>
        <TableBody>
          {main.map((sku) => (
            <TableRow key={sku.skuId} data-sku-id={sku.skuId}>
              <TableCell component="th" scope="row">
                <Box sx={{ fontWeight: 500 }}>{shortLicenceName(sku.skuName) ?? sku.skuId}</Box>
                <Box sx={{ color: "text.secondary", fontFamily: "monospace", fontSize: "0.75rem" }}>{sku.skuId}</Box>
                {sku.seenOnLatestScan === false && (
                  <Typography component="p" variant="caption" sx={{ color: "text.secondary", mt: 0.25, maxWidth: "40ch" }}>
                    {notSeenText(sku)}
                  </Typography>
                )}
              </TableCell>
              <TableCell align="right" data-cell="seats" sx={{ typography: "figure" }}>
                {sku.seenOnLatestScan === false ? <Box component="span" sx={{ color: "text.secondary" }}>—</Box> : sku.seatCount}
              </TableCell>
              <TableCell align="right" sx={{ typography: "figure", color: "text.secondary", ...WIDE_ONLY }}>
                {sku.listPrice ? money(sku.listPrice) : "—"}
              </TableCell>
              <TableCell align="right">
                {sku.declaredPrice ? (
                  <Box sx={{ display: "inline-flex", alignItems: "center", gap: 0.75 }}>
                    <Box component="span" sx={{ typography: "figure" }}>
                      {money(sku.declaredPrice)}
                    </Box>
                    <Chip size="small" color="primary" variant="outlined" label="your rate" />
                  </Box>
                ) : sku.listPrice ? (
                  <Box component="span" sx={{ typography: "figure" }}>
                    {money(sku.listPrice)}{" "}
                    <Typography component="span" variant="caption" sx={{ color: "text.secondary" }}>
                      (list)
                    </Typography>
                  </Box>
                ) : (
                  <Chip size="small" variant="outlined" label="Not priced" />
                )}
              </TableCell>
              {showSeats && (
                <TableCell align="right" data-cell="committed">
                  {sku.seatsDeclarable === false ? (
                    <Box component="span" sx={{ color: "text.secondary" }}>—</Box>
                  ) : sku.committedSeats === null ? (
                    <Button size="small" onClick={() => setEditing(sku)} aria-label={`Enter the seats you pay for: ${shortLicenceName(sku.skuName) ?? sku.skuId}`}>
                      Add
                    </Button>
                  ) : (
                    <Box sx={{ display: "inline-flex", alignItems: "center", gap: 0.5 }}>
                      <Box component="span" sx={{ typography: "figure" }}>
                        {sku.committedSeats}
                      </Box>
                      {sku.committedSeats > sku.seatCount && (
                        <Chip size="small" color="warning" variant="outlined" label={`${sku.committedSeats - sku.seatCount} unassigned`} />
                      )}
                      <Button size="small" onClick={() => setEditing(sku)} aria-label={`Change the seats you pay for: ${shortLicenceName(sku.skuName) ?? sku.skuId}`}>
                        Edit
                      </Button>
                    </Box>
                  )}
                </TableCell>
              )}
              <TableCell align="right">
                <Button
                  size="small"
                  startIcon={<EditRoundedIcon />}
                  onClick={() => onPick(sku)}
                  aria-label={`Set your rate for ${shortLicenceName(sku.skuName) ?? sku.skuId}`}
                  sx={{ whiteSpace: "nowrap" }}
                >
                  Set rate
                </Button>
              </TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
    </TableContainer>
    {archived.length > 0 && (
      <TableContainer sx={{ mb: 3, border: 1, borderColor: "divider", borderRadius: 2 }}>
        <Table size="small" aria-label="Optional: what an Archived User licence costs you">
          <caption>
            <Typography component="span" variant="body2" sx={{ color: "text.secondary" }}>
              Optional: what an Archived User licence costs you
            </Typography>
          </caption>
          <TableHead>
            <TableRow>
              <TableCell>Licence</TableCell>
              <TableCell align="right">Your rate</TableCell>
              <TableCell />
            </TableRow>
          </TableHead>
          <TableBody>
            {archived.map((sku) => (
              <TableRow key={sku.skuId} data-sku-id={sku.skuId}>
                <TableCell component="th" scope="row">
                  <Box sx={{ fontWeight: 500 }}>{shortLicenceName(sku.skuName) ?? sku.skuId}</Box>
                  <Box sx={{ color: "text.secondary", fontFamily: "monospace", fontSize: "0.75rem" }}>{sku.skuId}</Box>
                  {/* Ruling 367: a kept rate for an edition no longer held sits here (ruling 359), still marked not seen. */}
                  {sku.seenOnLatestScan === false && (
                    <Typography component="p" variant="caption" sx={{ color: "text.secondary", mt: 0.25, maxWidth: "40ch" }}>
                      {notSeenText(sku)}
                    </Typography>
                  )}
                </TableCell>
                <TableCell align="right">
                  {sku.declaredPrice ? (
                    <Box component="span" sx={{ typography: "figure" }}>
                      {money(sku.declaredPrice)}
                    </Box>
                  ) : (
                    <Chip size="small" variant="outlined" label="Not priced" />
                  )}
                </TableCell>
                <TableCell align="right">
                  <Button
                    size="small"
                    startIcon={<EditRoundedIcon />}
                    onClick={() => onPick(sku)}
                    aria-label={`Set your rate for ${shortLicenceName(sku.skuName) ?? sku.skuId}`}
                    sx={{ whiteSpace: "nowrap" }}
                  >
                    Set rate
                  </Button>
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </TableContainer>
    )}
    {editing && (
      <SeatsDialog
        sku={editing}
        onClose={() => setEditing(null)}
        onSaved={() => {
          setEditing(null);
          setOwnVersion((v) => v + 1);
        }}
      />
    )}
    </>
  );
}

/** Seats per licence, as printed on the Google invoice. Max as the server allows (V15). */
const MAX_SEATS = 100_000;

/**
 * Enters or clears how many seats of one licence the admin pays for. Only this app's own setting
 * (`PUT`/`DELETE /api/v1/tenant/commitments/{skuId}`): nothing in the Workspace changes, so none
 * of its controls is worded as a removal (Rule 8).
 */
function SeatsDialog({ sku, onClose, onSaved }: { sku: TenantSkuPriceDto; onClose: () => void; onSaved: () => void }) {
  const [value, setValue] = useState(sku.committedSeats === null ? "" : String(sku.committedSeats));
  const [error, setError] = useState<string | null>(null);
  const [replaced, setReplaced] = useState(false);
  const [busy, setBusy] = useState(false);
  const name = shortLicenceName(sku.skuName) ?? sku.skuId;
  const url = `/api/v1/tenant/commitments/${encodeURIComponent(sku.skuId)}`;

  async function save() {
    const seats = /^\d+$/.test(value.trim()) ? Number(value.trim()) : null;
    if (seats === null || seats > MAX_SEATS) {
      setError("Enter a whole number of seats, up to 100,000.");
      return;
    }
    setBusy(true);
    const result = await fetchJson<null>(url, {
      method: "PUT",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ seats }),
    });
    setBusy(false);
    if (result.kind === "ok") onSaved();
    else if (isSignInAgain(result)) setReplaced(true);
    else setError("We couldn't save that. Try again in a moment.");
  }

  async function clear() {
    setBusy(true);
    const result = await fetchJson<null>(url, { method: "DELETE" });
    setBusy(false);
    if (result.kind === "ok") onSaved();
    else if (isSignInAgain(result)) setReplaced(true);
    else setError("We couldn't save that. Try again in a moment.");
  }

  return (
    <Dialog open onClose={onClose} aria-labelledby="seats-dialog-title" fullWidth maxWidth="xs">
      <DialogTitle id="seats-dialog-title">Seats you pay for: {name}</DialogTitle>
      <DialogContent>
        <DialogContentText sx={{ mb: 2 }}>
          The number of {name} licences on your Google invoice. {sku.seatCount} {sku.seatCount === 1 ? "is" : "are"} assigned
          to someone right now; any more you pay for sit unused.
        </DialogContentText>
        <TextField
          autoFocus
          fullWidth
          label="Seats on your invoice"
          value={value}
          onChange={(e) => {
            setValue(e.target.value);
            setError(null);
          }}
          onKeyDown={(e) => {
            if (e.key === "Enter") void save();
          }}
          slotProps={{ htmlInput: { inputMode: "numeric" } }}
        />
        {replaced && <SignInAgainAlert sx={{ mt: 1.5 }} />}
        {error && (
          <Alert severity="error" variant="outlined" sx={{ mt: 1.5 }}>
            {error}
          </Alert>
        )}
      </DialogContent>
      <DialogActions sx={{ px: 3, pb: 2 }}>
        {sku.committedSeats !== null && (
          <Button onClick={() => void clear()} disabled={busy} sx={{ mr: "auto" }}>
            Forget this number
          </Button>
        )}
        <Button onClick={onClose} disabled={busy}>
          Close
        </Button>
        <Button variant="contained" onClick={() => void save()} disabled={busy}>
          Save seats
        </Button>
      </DialogActions>
    </Dialog>
  );
}
