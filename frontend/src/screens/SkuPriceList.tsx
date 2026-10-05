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
  Box,
  Button,
  Chip,
  Skeleton,
  Table,
  TableBody,
  TableCell,
  TableContainer,
  TableHead,
  TableRow,
  Typography,
} from "@mui/material";
import { useEffect, useState } from "react";
import { fetchJson } from "../api/client";
import type { Money, TenantPricesDto, TenantSkuPriceDto } from "../api/types";
import { formatMoney } from "../format/money";
import { shortLicenceName } from "../lib/licence";

export interface SkuPriceListProps {
  /** Fills the price form with this SKU. */
  onPick: (sku: TenantSkuPriceDto) => void;
  /** Bumped by the caller after a save, so the list shows what is now in effect. */
  refreshKey?: number;
}

const money = (m: Money) => `${formatMoney(m)} ${m.currency}`;

export default function SkuPriceList({ onPick, refreshKey = 0 }: SkuPriceListProps) {
  const [data, setData] = useState<TenantPricesDto | null>(null);
  const [state, setState] = useState<"loading" | "ready" | "hidden">("loading");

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
  }, [refreshKey]);

  if (state === "hidden") return null;
  if (state === "loading" || data === null) {
    return <Skeleton variant="rounded" height={120} sx={{ mb: 2.5 }} aria-label="Loading your licences" />;
  }
  if (data.skus.length === 0) {
    return (
      <Typography component="p" variant="body2" sx={{ color: "text.secondary", mb: 2.5 }}>
        Your licences appear here after your first scan.
      </Typography>
    );
  }

  return (
    <TableContainer sx={{ mb: 3, border: 1, borderColor: "divider", borderRadius: 2 }}>
      <Table size="small" aria-label="Your licences">
        <TableHead>
          <TableRow>
            <TableCell>Licence</TableCell>
            <TableCell align="right">Seats</TableCell>
            <TableCell align="right">List price</TableCell>
            <TableCell align="right">Costed at</TableCell>
            <TableCell />
          </TableRow>
        </TableHead>
        <TableBody>
          {data.skus.map((sku) => (
            <TableRow key={sku.skuId} data-sku-id={sku.skuId}>
              <TableCell component="th" scope="row">
                <Box sx={{ fontWeight: 500 }}>{shortLicenceName(sku.skuName) ?? sku.skuId}</Box>
                <Box sx={{ color: "text.secondary", fontFamily: "monospace", fontSize: "0.75rem" }}>{sku.skuId}</Box>
              </TableCell>
              <TableCell align="right" sx={{ typography: "figure" }}>
                {sku.seatCount}
              </TableCell>
              <TableCell align="right" sx={{ typography: "figure", color: "text.secondary" }}>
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
              <TableCell align="right">
                <Button
                  size="small"
                  startIcon={<EditRoundedIcon />}
                  onClick={() => onPick(sku)}
                  aria-label={`Set your rate for ${shortLicenceName(sku.skuName) ?? sku.skuId}`}
                >
                  Set rate
                </Button>
              </TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
    </TableContainer>
  );
}
