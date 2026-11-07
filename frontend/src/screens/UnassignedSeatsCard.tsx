/**
 * "Paid but unassigned" (docs/FEATURES.md, feature 13): licences on the invoice that sit on no
 * one. Loads on its own and shows only when there are such seats and they cost money: on a
 * Flexible plan Google bills per user, so there is nothing to recover and no card. Kept apart from
 * the idle-seat figure, which counts licences that sit on someone, so nothing is counted twice.
 */
import EventSeatOutlinedIcon from "@mui/icons-material/EventSeatOutlined";
import { Box, Button, Card, Stack, Typography } from "@mui/material";
import { alpha } from "@mui/material/styles";
import { useEffect, useState } from "react";
import { fetchJson } from "../api/client";
import type { UnassignedSeatsDto } from "../api/types";
import { shortLicenceName } from "../lib/licence";
import { unassignedCopy } from "../lib/unassigned";
import ProvenanceFigure from "./ProvenanceFigure";
import { toneText } from "../theme";

export interface UnassignedSeatsCardProps {
  /** Opens Settings, where the seat counts and the plan are declared. */
  onOpenSettings?: () => void;
}

export default function UnassignedSeatsCard({ onOpenSettings }: UnassignedSeatsCardProps) {
  const [data, setData] = useState<UnassignedSeatsDto | null>(null);

  useEffect(() => {
    let cancelled = false;
    fetchJson<UnassignedSeatsDto>("/api/v1/tenant/unassigned-seats").then((result) => {
      if (!cancelled && result.kind === "ok" && Array.isArray(result.value?.lines)) setData(result.value);
    });
    return () => {
      cancelled = true;
    };
  }, []);

  if (data === null || data.unassignedSeats === 0 || data.realisation === "NOT_BILLED") return null;

  const copy = unassignedCopy(data);
  const estimated = (data.byProvenance.LIST_PRICE_ESTIMATE?.minorUnits ?? 0) > 0;
  const stale = data.lines.filter((l) => l.moreAssignedThanDeclared);

  return (
    <Card
      variant="outlined"
      component="section"
      aria-labelledby="unassigned-heading"
      sx={(t) => ({ p: { xs: 2, md: 2.5 }, mb: 2.5, borderLeft: `4px solid ${t.palette.warning.main}` })}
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
            color: toneText("warning")(t),
            backgroundColor: alpha(t.palette.warning.main, 0.12),
          })}
        >
          <EventSeatOutlinedIcon />
        </Box>
        <Box sx={{ minWidth: 0, flexGrow: 1 }}>
          <Typography id="unassigned-heading" variant="overline" component="h2" sx={{ color: toneText("warning"), lineHeight: 1.6 }}>
            Paid but unassigned
          </Typography>
          <Typography variant="figure" component="p" sx={{ fontSize: "1.75rem", lineHeight: 1.2 }}>
            <ProvenanceFigure estimated={estimated && data.monthlyValue !== null}>{copy.headline}</ProvenanceFigure>
          </Typography>
          <Typography component="p" variant="body2" sx={{ color: "text.secondary", mt: 0.5 }}>
            {copy.detail}
          </Typography>
          {stale.length > 0 && (
            <Typography component="p" variant="body2" sx={{ mt: 0.75 }}>
              More seats are assigned than you entered for {stale.map((l) => shortLicenceName(l.skuName) ?? l.skuId).join(", ")}:
              the count from your invoice may be out of date.
            </Typography>
          )}
          {onOpenSettings && (
            <Stack direction="row" spacing={1} useFlexGap sx={{ mt: 1, ml: -1, flexWrap: "wrap" }}>
              <Button size="small" onClick={onOpenSettings}>
                {copy.needsPlan ? "Declare your plan" : "Check your seat counts"}
              </Button>
            </Stack>
          )}
        </Box>
      </Stack>
    </Card>
  );
}
