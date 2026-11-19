/**
 * Spec 2026-11-19 §3: archived accounts with their Archived User licence, and Vault Former Employee seats. Inventory only:
 * no finding, no proposal. Nothing to list renders nothing, never a claim that there are none.
 */
import { Box, Card, Stack, Typography } from "@mui/material";
import type { InventoryAccountDto } from "../api/types";

function List({ title, rows }: { title: string; rows: InventoryAccountDto[] }) {
  if (rows.length === 0) return null;
  return (
    <Box component="section" aria-label={title}>
      <Typography component="h3" variant="subtitle1" sx={{ fontWeight: 600, mb: 0.5 }}>
        {title}
      </Typography>
      <Stack component="ul" spacing={0.25} sx={{ m: 0, p: 0, listStyle: "none" }}>
        {rows.map((r) => (
          <Typography component="li" key={`${r.seatId}-${r.skuName}`} variant="body2">
            <span>{r.email}</span> · <span>{r.skuName}</span>
          </Typography>
        ))}
      </Stack>
    </Box>
  );
}

export default function ArchivedAccounts({ archived, vaultFormerEmployees }: { archived: InventoryAccountDto[]; vaultFormerEmployees: InventoryAccountDto[] }) {
  if (archived.length === 0 && vaultFormerEmployees.length === 0) return null;
  return (
    <Card component="section" variant="outlined" aria-labelledby="archived-accounts-title" sx={{ p: { xs: 2, md: 3 }, mt: 2.5 }}>
      <Typography id="archived-accounts-title" variant="h3" component="h2" sx={{ mb: 1.5 }}>
        Archived accounts
      </Typography>
      <Stack spacing={1.5}>
        <List title="On an Archived User licence" rows={archived} />
        <List title="On Vault Former Employee" rows={vaultFormerEmployees} />
      </Stack>
    </Card>
  );
}
