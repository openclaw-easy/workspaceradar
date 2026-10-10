/**
 * What a free domain sees instead of a paid feature (docs/superpowers/specs/2026-10-10-billing-design.md
 * §2): a short card with one Upgrade button, never a modal and never on Connect. A locked export keeps
 * its label and opens the plan instead of downloading. Both open Settings → Plan, where the monthly or
 * yearly choice is made.
 */
import LockOutlinedIcon from "@mui/icons-material/LockOutlined";
import { Button, type ButtonProps, Card, CardContent, Stack, Typography } from "@mui/material";
import { useBilling } from "../hooks/useBilling";
import { PAID_PLAN_NAME, paidFeatureLine } from "../lib/billing";

export function LockedFeatureCard({ title }: { title: string }) {
  const { billing, openPlan } = useBilling();
  return (
    <Card component="section" variant="outlined" aria-labelledby="locked-feature-heading">
      <CardContent sx={{ p: { xs: 2.5, md: 3.5 }, "&:last-child": { pb: { xs: 2.5, md: 3.5 } } }}>
        <Stack direction="row" spacing={1} sx={{ alignItems: "center", mb: 1 }}>
          <LockOutlinedIcon fontSize="small" aria-hidden />
          <Typography id="locked-feature-heading" variant="h4" component="h2">
            {title}
          </Typography>
        </Stack>
        <Typography component="p" sx={{ mb: 2, maxWidth: "70ch" }}>
          {paidFeatureLine(billing)}
        </Typography>
        <Button variant="contained" onClick={openPlan}>
          Upgrade
        </Button>
      </CardContent>
    </Card>
  );
}

export function PaidButton({ label, ...props }: { label: string } & Omit<ButtonProps, "children" | "href" | "onClick">) {
  const { openPlan } = useBilling();
  return (
    <Button {...props} onClick={openPlan} startIcon={<LockOutlinedIcon />} aria-label={`${label}, part of ${PAID_PLAN_NAME}`}>
      {label}
    </Button>
  );
}
