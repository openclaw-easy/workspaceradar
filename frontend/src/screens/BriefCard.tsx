/**
 * The dashboard action brief (AI insights spec §2.4). Loads on its own so the dashboard never
 * waits for it. Figures come from `figures[]`, computed by the backend, never from the text,
 * which may have been written by AI (Rule 9).
 */
import { Box, Button, Card, Chip, Skeleton, Stack, Typography } from "@mui/material";
import { useEffect, useState } from "react";
import { fetchJson } from "../api/client";
import type { BriefDto, BriefFigure } from "../api/types";
import { formatMoney } from "../format/money";

export interface BriefCardProps {
  jobId: string;
  onOpenLink?: (view: string, seatsFilter: string | null) => void;
}

const PROVENANCE_NOTE: Record<BriefFigure["provenance"], string | null> = {
  MEASURED: null,
  ADMIN_DECLARED: "your price",
  LIST_PRICE_ESTIMATE: "list-price estimate",
  PROJECTION: "projected",
};

function figureLabel(f: BriefFigure): string {
  const base = f.unit === "COUNT"
    ? `${f.value} ${f.value === 1 ? "seat" : "seats"}`
    // The currency is stated: every other money figure in the app carries it, and a bare
    // "1,234.56 a month" reads as whatever currency the reader assumes (pre-launch audit).
    : `${formatMoney({ minorUnits: f.value, currency: f.currency! })} ${f.currency} a month`;
  const note = PROVENANCE_NOTE[f.provenance];
  return note ? `${base} (${note})` : base;
}

export default function BriefCard({ jobId, onOpenLink }: BriefCardProps) {
  // Keyed by the job it was loaded for, so a new jobId reads as loading during render instead
  // of an effect resetting state (which renders twice).
  const [loaded, setLoaded] = useState<{ jobId: string; brief: BriefDto | null } | null>(null);

  useEffect(() => {
    let cancelled = false;
    fetchJson<BriefDto>(`/api/v1/scans/${jobId}/brief`).then((result) => {
      if (cancelled) return;
      setLoaded({ jobId, brief: result.kind === "ok" ? result.value : null });
    });
    return () => {
      cancelled = true;
    };
  }, [jobId]);

  if (!loaded || loaded.jobId !== jobId) {
    return <Skeleton variant="rounded" height={96} sx={{ mb: 2.5 }} aria-label="Loading this week's actions" />;
  }
  const brief = loaded.brief;
  if (!brief) return null;

  return (
    <Card variant="outlined" component="section" aria-labelledby="brief-heading" sx={{ p: { xs: 2, md: 2.5 }, mb: 2.5 }}>
      <Typography id="brief-heading" variant="h3" component="h2" sx={{ mb: 1.5 }}>
        {brief.headline}
      </Typography>
      <Stack spacing={1.75}>
        {brief.actions.map((a) => (
          <Box key={a.id}>
            <Typography component="h3" variant="subtitle1" sx={{ fontWeight: 600 }}>{a.title}</Typography>
            <Typography component="p" variant="body2" sx={{ color: "text.secondary" }}>{a.body}</Typography>
            <Stack direction="row" spacing={1} useFlexGap sx={{ mt: 0.75, flexWrap: "wrap", alignItems: "center" }}>
              {a.figures.map((f) => (
                <Chip key={`${a.id}-${f.unit}`} size="small" variant="outlined" label={figureLabel(f)} />
              ))}
              {a.link && onOpenLink && (
                <Button size="small" onClick={() => onOpenLink(a.link!.view, a.link!.seatsFilter)}>
                  Review
                </Button>
              )}
            </Stack>
          </Box>
        ))}
      </Stack>
      <Typography component="p" variant="caption" sx={{ color: "text.secondary", mt: 1.5 }}>
        {brief.writtenBy === "AI"
          ? "Written by AI from your scan results. Figures are computed, not generated."
          : "Summary of your scan results."}
      </Typography>
    </Card>
  );
}
