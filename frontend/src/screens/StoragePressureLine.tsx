/**
 * Spec 2026-11-20 §6: one line on Home, where the edition-fit card sits (above it when the card shows). Shown when Google's
 * own count says someone has used 80 % or more of their storage quota, or the domain's pool is at least 80 % used. Google's
 * band counts only: nobody's own figure is read. An unread count says nothing at all, never "no one is near full". Not a
 * finding, no proposal, not in email.
 */
import StorageRoundedIcon from "@mui/icons-material/StorageRounded";
import { Stack, Typography } from "@mui/material";
import type { StoragePressureDto } from "../api/types";
import { storageLine } from "../lib/hygieneCopy";

export default function StoragePressureLine({ storage }: { storage: StoragePressureDto | null | undefined }) {
  const text = storageLine(storage);
  if (text === null) return null;
  return (
    <Stack direction="row" spacing={1} component="p" data-testid="storage-pressure" sx={{ alignItems: "flex-start", m: 0, mb: 2 }}>
      <StorageRoundedIcon fontSize="small" aria-hidden sx={{ color: "text.secondary", mt: "2px" }} />
      <Typography component="span" variant="body2">
        {text}
      </Typography>
    </Stack>
  );
}
