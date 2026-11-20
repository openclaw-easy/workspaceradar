/**
 * "Your plan may be bigger than you need" (docs/FEATURES.md, feature 15): the whole domain could
 * move to a cheaper Business edition, judged from its real pooled storage and Vault use. Shows only
 * for a recommendation. What the product can't measure -- Meet recording, meeting size -- is a
 * checklist to confirm, never assumed. Advice only: changing the edition is the admin's own step in
 * the Google Admin console (Rule 8), so there is no button that does it.
 *
 * Spec 2026-11-20 §6: the same answer carries Google's storage band counts and the pool, so Home's storage line is drawn
 * here, above the card when the card shows and on its own when it does not; and the card warns when users are already
 * near their quota before a move to a smaller pool.
 */
import CheckBoxOutlineBlankRoundedIcon from "@mui/icons-material/CheckBoxOutlineBlankRounded";
import TrendingDownRoundedIcon from "@mui/icons-material/TrendingDownRounded";
import { Box, Card, List, ListItem, ListItemIcon, ListItemText, Stack, Typography } from "@mui/material";
import { alpha } from "@mui/material/styles";
import { useEffect, useState } from "react";
import { fetchJson } from "../api/client";
import type { EditionFitDto } from "../api/types";
import { useHashScroll } from "../hooks/useHashScroll";
import { CAVEAT_TEXT, editionCopy } from "../lib/edition";
import { editionStorageCaveat } from "../lib/hygieneCopy";
import ProvenanceFigure from "./ProvenanceFigure";
import StoragePressureLine from "./StoragePressureLine";

export default function EditionFitCard({ jobId }: { jobId: string }) {
  const [fit, setFit] = useState<EditionFitDto | null>(null);

  useEffect(() => {
    let cancelled = false;
    fetchJson<EditionFitDto>(`/api/v1/scans/${jobId}/edition-fit`).then((result) => {
      if (!cancelled && result.kind === "ok" && result.value?.state) setFit(result.value);
    });
    return () => {
      cancelled = true;
    };
  }, [jobId]);
  // Spec 2026-11-20 §2.4: Ask Radar's CHEAPER_EDITION answer links to `/home#edition-fit`.
  useHashScroll(["edition-fit"], fit !== null && fit.state === "RECOMMENDED");

  if (fit === null) return null;
  const line = <StoragePressureLine storage={fit.storagePressure} />;
  if (fit.state !== "RECOMMENDED") return line;
  const copy = editionCopy(fit);
  const storageCaveat = editionStorageCaveat(fit.storagePressure);

  return (
    <>
      {line}
      <Card
        variant="outlined"
        component="section"
        id="edition-fit"
        aria-labelledby="edition-heading"
        sx={(t) => ({ p: { xs: 2, md: 2.5 }, mb: 2.5, borderLeft: `4px solid ${t.palette.primary.main}` })}
      >
        <Stack direction="row" spacing={2} sx={{ alignItems: "flex-start" }}>
          <Box
            aria-hidden
            sx={(t) => ({
              display: { xs: "none", sm: "flex" },
              flexShrink: 0,
              width: 44,
              height: 44,
              borderRadius: "50%",
              alignItems: "center",
              justifyContent: "center",
              color: t.palette.primary.main,
              backgroundColor: alpha(t.palette.primary.main, 0.1),
            })}
          >
            <TrendingDownRoundedIcon />
          </Box>
          <Box sx={{ minWidth: 0, flexGrow: 1 }}>
            <Typography id="edition-heading" variant="overline" component="h2" sx={{ color: "primary.main", lineHeight: 1.6 }}>
              Your plan may be bigger than you need
            </Typography>
            <Typography variant="figure" component="p" sx={{ fontSize: "1.75rem", lineHeight: 1.2 }}>
              <ProvenanceFigure estimated={fit.provenance === "LIST_PRICE_ESTIMATE"}>{copy.headline}</ProvenanceFigure>
            </Typography>
            <Typography component="p" variant="body2" sx={{ color: "text.secondary", mt: 0.5 }}>
              {copy.detail} {copy.when}
            </Typography>
            {fit.caveats.length > 0 && (
              <>
                <Typography component="p" variant="body2" sx={{ fontWeight: 600, mt: 1.5 }}>
                  Before you switch, check:
                </Typography>
                <List dense disablePadding aria-label="Check before you switch">
                  {fit.caveats.map((c) => (
                    <ListItem key={c} disableGutters sx={{ py: 0 }}>
                      <ListItemIcon sx={{ minWidth: 30 }}>
                        <CheckBoxOutlineBlankRoundedIcon fontSize="small" />
                      </ListItemIcon>
                      <ListItemText primary={CAVEAT_TEXT[c]} slotProps={{ primary: { variant: "body2" } }} />
                    </ListItem>
                  ))}
                </List>
              </>
            )}
            {storageCaveat && (
              <Typography component="p" variant="body2" sx={{ fontWeight: 600, mt: 1.5 }}>
                {storageCaveat}
              </Typography>
            )}
            <Typography component="p" variant="caption" sx={{ color: "text.secondary", display: "block", mt: 1 }}>
              The edition is changed in the Google Admin console, under Billing. This app never changes it.
            </Typography>
          </Box>
        </Stack>
      </Card>
    </>
  );
}
