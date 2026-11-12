/**
 * The dashboard's first screenful: the one figure the product exists to show (CLAUDE.md §4,
 * "install → see the euro savings number immediately"), stated the way the admin's plan lets them
 * act on it (§6 risk 1), with the three numbers that put it in context and the next step.
 *
 * It restates `Reconciliation`'s total, never a new one: the same field for the same plan
 * (`realisableNow` on Flexible or an undeclared plan, `realisableAtRenewal` on an annual plan),
 * the same qualifier wording, and the same estimate marker when list prices feed it (Rule 3). A
 * figure that is null is never shown as zero; the hero says why there is no figure instead.
 */
import ArrowForwardRoundedIcon from "@mui/icons-material/ArrowForwardRounded";
import PictureAsPdfOutlinedIcon from "@mui/icons-material/PictureAsPdfOutlined";
import { Box, Button, Card, Stack, Typography } from "@mui/material";
import { alpha } from "@mui/material/styles";
import type { Money, SavingsDto } from "../api/types";
import { formatMoney } from "../format/money";
import { atRenewalQualifier } from "../lib/copy";
import { PaidButton } from "./PaidFeature";
import ProvenanceFigure from "./ProvenanceFigure";

export interface SavingsHeroProps {
  savings: SavingsDto;
  /** The roster's committed monthly spend (`ScanStatusDto.committedMonthly`). */
  committedMonthly: Money | null;
  /** The scan's dormancy threshold in days (`ScanStatusDto.thresholdDays`); null while unknown. */
  thresholdDays?: number | null;
  /** Opens the seat list on the dormant seats. */
  onReviewSeats?: () => void;
  /** The PDF report for this scan; omitted when there is none to link. */
  reportHref?: string;
  /** The PDF report is part of the paid plan and this domain is free: show it locked. */
  reportLocked?: boolean;
}

const money = (m: Money) => `${formatMoney(m)} ${m.currency}`;

/** The figure the plan lets the admin act on, and the words that qualify it. */
function headline(s: SavingsDto): { label: string; figure: Money | null } {
  if (s.planType === "ANNUAL_COMMITMENT") {
    return { label: atRenewalQualifier(s.renewalDate), figure: s.realisableAtRenewal };
  }
  return {
    label: s.planType === "UNKNOWN" ? "Releasable this month, if you're on the Flexible plan" : "Releasable this month",
    figure: s.realisableNow,
  };
}

export default function SavingsHero({ savings, committedMonthly, thresholdDays = null, onReviewSeats, reportHref, reportLocked = false }: SavingsHeroProps) {
  const { label, figure } = headline(savings);
  const listPrice = savings.byProvenance.LIST_PRICE_ESTIMATE ?? null;
  const estimated = listPrice !== null && listPrice.minorUnits > 0 && figure !== null;
  const totalSeats = savings.dormantSeatCount + savings.activeSeatCount + savings.unknownSeatCount;
  const noneDormant = savings.dormantSeatCount === 0;
  // What the idle seats cost, whatever the plan lets the admin release when: the same sum as
  // Reconciliation's "Dormant seats" row, as a share of the roster's priced spend.
  const idleMinor = (savings.byProvenance.ADMIN_DECLARED?.minorUnits ?? 0) + (listPrice?.minorUnits ?? 0);
  const idleShare =
    committedMonthly !== null && committedMonthly.minorUnits > 0 && committedMonthly.currency === savings.currency && idleMinor > 0
      ? Math.max(1, Math.round((idleMinor / committedMonthly.minorUnits) * 100))
      : null;

  return (
    <Card
      component="section"
      aria-labelledby="hero-label"
      sx={(t) => ({
        mb: 2.5,
        color: "#fff",
        background: t.palette.brand.hero,
        // On the dark ground the ink needs an edge, as the landing's ink surfaces have; the light
        // scheme's bright gradient stands out on its own.
        border: t.palette.mode === "dark" ? `1px solid ${t.palette.brand.inkLine}` : "none",
        position: "relative",
        overflow: "hidden",
      })}
    >
      {/* A soft highlight, decoration only. */}
      <Box
        aria-hidden
        sx={{
          position: "absolute",
          inset: "-40% -10% auto auto",
          width: 360,
          height: 360,
          borderRadius: "50%",
          background: "radial-gradient(circle, rgba(255,255,255,0.18), transparent 70%)",
        }}
      />
      <Box sx={{ position: "relative", px: { xs: 2.5, md: 4 }, py: { xs: 2.5, md: 3.5 } }}>
        <Typography id="hero-label" variant="overline" component="h2" sx={{ color: alpha("#fff", 0.85), lineHeight: 1.6 }}>
          {label}
        </Typography>

        {noneDormant ? (
          <>
            <Typography variant="figureLarge" component="p">
              No idle licences
            </Typography>
            <Typography component="p" sx={{ color: alpha("#fff", 0.85), mt: 0.75, maxWidth: "60ch" }}>
              {/* Not "was used": a seat too new to judge is in this count without having been used (live scan, 2026-10-13). */}
              No seat we could judge has been idle {thresholdDays === null ? "for long" : `for ${thresholdDays} days`}.
              Nothing to release right now.
            </Typography>
          </>
        ) : figure === null ? (
          <>
            <Typography variant="figureLarge" component="p">
              {savings.dormantSeatCount} idle {savings.dormantSeatCount === 1 ? "seat" : "seats"}
            </Typography>
            <Typography component="p" sx={{ color: alpha("#fff", 0.85), mt: 0.75, maxWidth: "60ch" }}>
              We couldn't price {savings.dormantSeatCount === 1 ? "its licence" : "their licences"}, so there's no
              figure to show. Add the rate you pay in Settings to see one.
            </Typography>
          </>
        ) : (
          <>
            <Typography variant="figureLarge" component="p" data-testid="hero-figure">
              <ProvenanceFigure estimated={estimated}>{money(figure)}</ProvenanceFigure>
              <Box component="span" sx={{ typography: "h3", fontWeight: 500, ml: 1, color: alpha("#fff", 0.85) }}>
                a month
              </Box>
            </Typography>
            <Typography component="p" sx={{ color: alpha("#fff", 0.85), mt: 0.75 }}>
              About{" "}
              <ProvenanceFigure estimated={estimated} component="strong">
                {money({ minorUnits: figure.minorUnits * 12, currency: figure.currency })}
              </ProvenanceFigure>{" "}
              a year at this rate.
            </Typography>
          </>
        )}

        <Box
          sx={{
            display: "grid",
            gridTemplateColumns: "repeat(3, 1fr)",
            gap: { xs: 1, sm: 1.5 },
            mt: { xs: 2.5, md: 3 },
          }}
        >
          <Stat label="Idle seats" value={`${savings.dormantSeatCount} of ${totalSeats}`} />
          <Stat label="Monthly licence spend" value={committedMonthly ? money(committedMonthly) : "—"} />
          <Stat label="Of your spend sits idle" value={idleShare === null ? "—" : `${idleShare}%`} />
        </Box>

        {((onReviewSeats && !noneDormant) || reportHref || reportLocked) && (
          <Stack direction={{ xs: "column", sm: "row" }} spacing={1.25} sx={{ mt: { xs: 2.5, md: 3 } }}>
            {onReviewSeats && !noneDormant && (
              <Button
                variant="contained"
                size="large"
                endIcon={<ArrowForwardRoundedIcon />}
                onClick={onReviewSeats}
                sx={{ bgcolor: "#fff", color: "primary.dark", "&:hover": { bgcolor: alpha("#fff", 0.9) } }}
              >
                Review idle seats
              </Button>
            )}
            {reportLocked ? (
              <PaidButton
                label="Download report (PDF)"
                size="large"
                variant="outlined"
                sx={{ color: "#fff", borderColor: alpha("#fff", 0.5), "&:hover": { borderColor: "#fff", bgcolor: alpha("#fff", 0.08) } }}
              />
            ) : (
              reportHref && (
                <Button
                  href={reportHref}
                  size="large"
                  variant="outlined"
                  startIcon={<PictureAsPdfOutlinedIcon />}
                  sx={{ color: "#fff", borderColor: alpha("#fff", 0.5), "&:hover": { borderColor: "#fff", bgcolor: alpha("#fff", 0.08) } }}
                >
                  Download report (PDF)
                </Button>
              )
            )}
          </Stack>
        )}
      </Box>
    </Card>
  );
}

function Stat({ label, value }: { label: string; value: string }) {
  return (
    // Three across even on a phone: compact type there, so the key numbers stay one glance.
    <Box sx={{ borderRadius: 2, px: { xs: 1.25, sm: 2 }, py: { xs: 1, sm: 1.5 }, minWidth: 0, bgcolor: alpha("#fff", 0.12), border: `1px solid ${alpha("#fff", 0.18)}` }}>
      <Typography variant="figure" component="p" sx={{ fontSize: { xs: "1rem", sm: "1.375rem" }, lineHeight: 1.2, overflowWrap: "anywhere" }}>
        {value}
      </Typography>
      <Typography component="p" variant="body2" sx={{ color: alpha("#fff", 0.8), fontSize: { xs: "0.75rem", sm: "0.875rem" }, lineHeight: 1.3 }}>
        {label}
      </Typography>
    </Box>
  );
}
