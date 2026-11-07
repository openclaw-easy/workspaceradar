/**
 * "Saved with WorkspaceRadar": the licences released since the first scan, as money saved
 * (docs/FEATURES.md, Batch 4 feature 2, "savings banked"). Loads `GET /api/v1/history` on its own,
 * like `BriefCard`, so the dashboard never waits for it, and hides itself if that fails: it is
 * good news, never something the admin needs in order to act.
 *
 * The wording follows the declared plan (CLAUDE.md §6 risk 1): on a flexible plan the release is
 * money saved; on an annual plan it only lowers the bill from the renewal; with no plan declared
 * we say so and claim nothing banked. Every figure comes from the backend's
 * `BankedSavingsCalculator`; this component does no arithmetic (Rule 9).
 */
import SavingsOutlinedIcon from "@mui/icons-material/SavingsOutlined";
import { Box, Button, Card, Skeleton, Stack, Typography } from "@mui/material";
import { alpha } from "@mui/material/styles";
import { useEffect, useState } from "react";
import { fetchJson } from "../api/client";
import type { HistoryDto, ReleasedSummaryDto } from "../api/types";
import { bankedCopy } from "../lib/banked";
import { PRODUCT_NAME } from "../lib/copy";
import { toneText } from "../theme";

export interface BankedSavingsCardProps {
  /** Opens the History screen, where each released licence is listed. */
  onOpenHistory?: () => void;
  /** Opens Settings to declare the plan, when that is what's missing. */
  onDeclarePlan?: () => void;
}

export default function BankedSavingsCard({ onOpenHistory, onDeclarePlan }: BankedSavingsCardProps) {
  const [released, setReleased] = useState<ReleasedSummaryDto | null>(null);
  const [state, setState] = useState<"loading" | "ready" | "hidden">("loading");

  useEffect(() => {
    let cancelled = false;
    fetchJson<HistoryDto>("/api/v1/history").then((result) => {
      if (cancelled) return;
      // A server without the banked figure (or a failed read) simply shows no card.
      if (result.kind === "ok" && result.value.released?.banked) {
        setReleased(result.value.released);
        setState("ready");
      } else {
        setState("hidden");
      }
    });
    return () => {
      cancelled = true;
    };
  }, []);

  if (state === "hidden") return null;
  if (state === "loading" || released === null) {
    return <Skeleton variant="rounded" height={88} sx={{ mb: 2.5 }} aria-label={`Loading savings with ${PRODUCT_NAME}`} />;
  }

  const empty = released.count === 0;
  const copy = empty ? null : bankedCopy(released);

  return (
    <Card
      variant="outlined"
      component="section"
      aria-labelledby="banked-heading"
      sx={(t) => ({
        p: { xs: 2, md: 2.5 },
        mb: 2.5,
        borderLeft: `4px solid ${empty ? t.palette.divider : t.palette.success.main}`,
        backgroundColor: empty ? undefined : alpha(t.palette.success.main, 0.03),
      })}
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
            color: empty ? t.palette.text.secondary : t.palette.success.main,
            backgroundColor: empty ? t.palette.action.hover : alpha(t.palette.success.main, 0.1),
          })}
        >
          <SavingsOutlinedIcon />
        </Box>
        <Box sx={{ minWidth: 0, flexGrow: 1 }}>
          <Typography id="banked-heading" variant="overline" component="h2" sx={{ color: empty ? "text.secondary" : toneText("success"), lineHeight: 1.6 }}>
            Saved with {PRODUCT_NAME}
          </Typography>
          {empty || copy === null ? (
            <Typography component="p" variant="body2" sx={{ color: "text.secondary" }}>
              No licences released yet. When you remove an idle licence in the Google Admin console, the next scan
              counts it here as money saved.
            </Typography>
          ) : (
            <>
              <Typography variant="figure" component="p" sx={{ fontSize: "1.75rem", lineHeight: 1.2 }}>
                {copy.headline}
              </Typography>
              <Typography component="p" variant="body2" sx={{ color: "text.secondary", mt: 0.5 }}>
                {copy.detail}
              </Typography>
              <Stack direction="row" spacing={1} useFlexGap sx={{ mt: 1, ml: -1, flexWrap: "wrap" }}>
                {onOpenHistory && (
                  <Button size="small" onClick={onOpenHistory}>
                    See what was released
                  </Button>
                )}
                {copy.needsPlan && onDeclarePlan && (
                  <Button size="small" onClick={onDeclarePlan}>
                    Declare your plan
                  </Button>
                )}
              </Stack>
            </>
          )}
        </Box>
      </Stack>
    </Card>
  );
}
