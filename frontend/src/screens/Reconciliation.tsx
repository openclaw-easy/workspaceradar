/**
 * Reconciliation -- the dashboard's hero, and the one bold thing in this design system (plan:
 * "The reconciliation -- the one bold thing"). Not a big number on a card: a short accounting
 * statement, label column left, figures right-aligned in tabular serif numerals, hairline rules
 * between the three movements.
 *
 * Two props carry the two-stage paint directly in the data shape, rather than in a separate
 * "stage" flag: `committedMonthly` is available from `ROSTER_READY` (Task 20's
 * `ScanStatusDto.committedMonthly`); `savings` is `null` until dormancy completes and stays
 * `null` through `QUEUED`/`ROSTER_READY` -- while it is `null`, only the committed-spend row
 * renders. `Dashboard` supplies both and flips `savings` from `null` to a real `SavingsDto` when
 * `COMPLETE`/`PARTIAL` arrives; that transition is what "writes in" the dormant movement.
 *
 * Three guards this component exists to hold (Task 22 brief):
 *  1. A `null` money value is NEVER rendered as "0.00" -- always `formatMoneyOrDash`, never
 *     arithmetic that could paper over a null with a computed zero.
 *  2. A `PARTIAL` scan is marked as under-evidenced in visible text, not by colour alone, and
 *     carries `status`/`snapshotDate`/`degradedVerdictCount` as data on the money surface itself
 *     (the caption's `data-*` attributes) so no screen holding this component can lose track of
 *     them.
 *  3. `planType` gates which of "releasable this month" / "releasable at renewal" render AT
 *     ALL -- an `ANNUAL_COMMITMENT` tenant never sees the "this month" label, not even dashed.
 *     `UNKNOWN` shows both, at EQUAL visual weight (fix round finding 4 -- the layout must not
 *     pick a plan for an admin whose plan we explicitly do not know, CLAUDE.md risk 1), plus a
 *     plain invitation -- never a gate. That invitation is a BUTTON calling `onDeclarePlan`,
 *     not a link: this application has no router, so there is no URL for it to point at
 *     (final whole-branch review, critical 1).
 *
 * Provenance is carried by weight and a dotted underline, never by colour (plan: "certainty is
 * not sentiment"). A `LIST_PRICE_ESTIMATE` figure gets `data-provenance="estimated"` (which the
 * theme styles as a dotted underline) plus both an `aria-description` AND a `title` naming the source --
 * `aria-description` is ARIA 1.3 and not reliably announced by every screen reader (fix round
 * finding 5), so `title` (also a mouse tooltip) and the visible legend below the table are not
 * redundant, they are the fallback. Assert on `aria-description`/`title` directly rather than
 * `body.textContent`, which cannot see either (Task 21's review left this blind spot as a
 * warning for this task).
 *
 * Every figure states its currency exactly once, as a column header, rather than repeating a
 * symbol on every row -- fix round finding 1: the DTOs carry `currency` deliberately and it was
 * previously dropped at the render boundary. `savings.currency` wins once dormancy has run;
 * `sessionCurrency` (the tenant's own currency, from `SessionDto`) is the stage-one fallback
 * while `savings` is still `null`, so the unit is never a hardcoded assumption.
 */
import { keyframes } from "@emotion/react";
import { Box, Button, Card, Table, TableBody, TableCell, TableHead, TableRow, Typography } from "@mui/material";
import type { SxProps, Theme } from "@mui/material/styles";
import type { SystemStyleObject } from "@mui/system";
import type { ReactNode } from "react";
import type { Currency, Money, PlanType, SavingsDto } from "../api/types";
import { formatShortDate, formatShortDateTime } from "../format/date";
import { formatMoney, formatMoneyOrDash } from "../format/money";
import {
  ESTIMATE_SOURCE,
  MEETINGS_ONLY_NOTE,
  atRenewalQualifier,
  degradedEvidenceNote,
  lastLoginMisleadingNote,
  listPriceNote,
} from "../lib/copy";

export interface ReconciliationProps {
  /** Null before the roster lands, and also when no licence on it could be priced -- never a 0.00. */
  committedMonthly: Money | null;
  /** Seats holding a licence we could not price (`ScanStatusDto.unpricedSeatCount`), which the
   *  spend figure therefore leaves out. Said under it, so a partial total never reads as whole. */
  unpricedSeatCount?: number | null;
  savings: SavingsDto | null;
  /** The tenant's own currency (`SessionDto.currency`) -- the stage-one fallback for the
   *  currency header while `savings` is still `null` and has not yet said what it priced in. */
  sessionCurrency: Currency;
  /** Whether the dormant movement should carry the one-time write-in animation class. Defaults
   *  to `true`; `Dashboard` passes `false` under `prefers-reduced-motion: reduce`. */
  animateDormant?: boolean;
  /**
   * Opens the Settings screen so an `UNKNOWN`-plan admin can declare their plan. There is no
   * router in this application -- `App` owns a local `view` switch -- so this is a callback,
   * not a URL. It was an `<a href="/settings/plan">` until the final whole-branch review: that
   * path is mapped by nothing at all, on either side, so the only call to action on a fresh
   * install's first screen was a full-page navigation to a 404.
   *
   * Optional, and when it is absent the invitation is not rendered at all rather than rendered
   * inert: an invitation with nowhere to send the admin is the bug this prop exists to fix.
   */
  onDeclarePlan?: () => void;
  /** Opens the seat list filtered to exactly the seats the last-login sentence counts. Same
   *  pattern as `onDeclarePlan`: `App` binds it to its own view switch, and it is optional so a
   *  caller rendering this on its own gets a plain sentence rather than a dead button. */
  onShowMissedSeats?: () => void;
}

/** Sums money already known to share `currency` (the envelope's, e.g. `savings.currency`) --
 *  fix round finding 7: this must not infer the currency from whichever input happens to be
 *  first, which would silently disagree with the envelope if an individual entry's currency
 *  were ever wrong. */
function sumMoney(currency: Currency, values: Money[]): Money | null {
  if (values.length === 0) return null;
  const minorUnits = values.reduce((total, value) => total + value.minorUnits, 0);
  return { minorUnits, currency };
}

function showsThisMonth(planType: PlanType): boolean {
  return planType !== "ANNUAL_COMMITMENT";
}

function showsAtRenewal(planType: PlanType): boolean {
  return planType !== "FLEXIBLE";
}

function Reconciliation({
  committedMonthly,
  unpricedSeatCount = null,
  savings,
  sessionCurrency,
  animateDormant = true,
  onDeclarePlan,
  onShowMissedSeats,
}: ReconciliationProps) {
  const writeIn = animateDormant;
  const currency = savings?.currency ?? sessionCurrency;

  const totalSeats = savings
    ? savings.dormantSeatCount + savings.activeSeatCount + savings.unknownSeatCount
    : null;
  const declared = savings?.byProvenance.ADMIN_DECLARED ?? null;
  const listPrice = savings?.byProvenance.LIST_PRICE_ESTIMATE ?? null;
  const dormantTotal = savings
    ? sumMoney(savings.currency, [declared, listPrice].filter((money): money is Money => money !== null))
    : null;

  // Every total below is a sum the list-price amount feeds into, so each is an estimate whenever
  // that amount is -- not only the "from list prices" sub-row (Rule 3). A dash is never marked:
  // there is no figure there to qualify.
  const totalsEstimated = listPrice !== null && listPrice.minorUnits > 0;

  const thisMonth = savings !== null && showsThisMonth(savings.planType);
  const atRenewal = savings !== null && showsAtRenewal(savings.planType);
  // Both branches true only for an UNKNOWN plan -- that is the one case the two rows must read
  // as equally weighted, neither one demoted to a "sub" row under the other.
  const equalWeight = thisMonth && atRenewal;

  return (
    <Card sx={{ overflow: "hidden" }}>
      {/* The brand accent: this card is the dashboard's hero, and the strip says so without a
          single extra word competing with the figures. */}
      <Box aria-hidden sx={{ height: 4, background: (t) => t.palette.brand.accent }} />
      <Box sx={{ px: { xs: 2.5, md: 4 }, pt: { xs: 2, md: 3 }, pb: { xs: 2.5, md: 3.5 } }}>
        <Table aria-label="Savings reconciliation" sx={TABLE_SX}>
          <TableHead>
            <TableRow>
              <TableCell component="th" scope="col" />
              <TableCell component="th" scope="col" align="right" sx={{ color: "text.secondary", fontWeight: 600 }}>
                {currency}
              </TableCell>
            </TableRow>
          </TableHead>
          <TableBody>
            <Row kind="base" label="Monthly licence spend">
              {formatMoneyOrDash(committedMonthly)}
            </Row>

            {unpricedSeatCount !== null && unpricedSeatCount > 0 && (
              // Same words as the PDF report (ReportHtml.unpricedSpendNote).
              <Row
                kind="sub"
                label={`not including ${unpricedSeatCount} seat${
                  unpricedSeatCount === 1 ? "" : "s"
                } with a licence we could not price`}
              >
                —
              </Row>
            )}

            {savings && (
              <>
                <Row
                  kind="base"
                  ruleTop
                  writeIn={writeIn}
                  estimated={totalsEstimated && dormantTotal !== null}
                  label={`Dormant seats (${savings.dormantSeatCount} of ${totalSeats})`}
                >
                  {formatMoneyOrDash(dormantTotal)}
                </Row>

                {/* Where the count is read, not only in one seat's evidence drawer: the drawer's
                    own coverage note says the same thing, from the same clause. */}
                <Row kind="sub" writeIn={writeIn} label={MEETINGS_ONLY_NOTE}>
                  —
                </Row>

                {declared !== null && (
                  <Row kind="sub" writeIn={writeIn} label="from rates you declared">
                    {formatMoney(declared)}
                  </Row>
                )}

                {listPrice !== null && (
                  <Row kind="sub" writeIn={writeIn} label="from list prices" estimated>
                    {formatMoney(listPrice)}
                  </Row>
                )}

                {savings.suspendedDormantSeatCount > 0 && (
                  <Row
                    kind="sub"
                    writeIn={writeIn}
                    label={`${savings.suspendedDormantSeatCount} of these ${
                      savings.suspendedDormantSeatCount === 1 ? "is a suspended seat" : "are suspended seats"
                    }, which can still hold a licence`}
                  >
                    —
                  </Row>
                )}

                {savings.unknownSeatCount > 0 && (
                  <Row
                    kind="sub"
                    writeIn={writeIn}
                    label={`${savings.unknownSeatCount} seat${
                      savings.unknownSeatCount === 1 ? "" : "s"
                    } we could not judge, counted as neither dormant nor active`}
                  >
                    —
                  </Row>
                )}

                {savings.unpricedDormantSeatCount > 0 && (
                  <Row
                    kind="sub"
                    writeIn={writeIn}
                    label={`${savings.unpricedDormantSeatCount} seat${
                      savings.unpricedDormantSeatCount === 1 ? "" : "s"
                    } we could not fully price`}
                  >
                    —
                  </Row>
                )}

                {thisMonth && (
                  <Row
                    kind="total"
                    ruleTop
                    writeIn={writeIn}
                    estimated={totalsEstimated && savings.realisableNow !== null}
                    // D1 (2026-09-27): unqualified only once the admin has told us they can act on it.
                    label={
                      savings.planType === "UNKNOWN"
                        ? "Releasable this month, if you're on the Flexible plan"
                        : "Releasable this month"
                    }
                  >
                    {formatMoneyOrDash(savings.realisableNow)}
                  </Row>
                )}

                {atRenewal && (
                  <Row
                    kind="total"
                    ruleTop={!equalWeight}
                    writeIn={writeIn}
                    estimated={totalsEstimated && savings.realisableAtRenewal !== null}
                    label={atRenewalQualifier(savings.renewalDate)}
                  >
                    {formatMoneyOrDash(savings.realisableAtRenewal)}
                  </Row>
                )}
              </>
            )}
          </TableBody>
        </Table>

        <Box sx={{ display: "grid", gap: 1.5, mt: 2.5 }}>
          {savings && savings.planType === "UNKNOWN" && onDeclarePlan && (
            <Typography component="p" variant="body2" sx={{ color: "text.secondary" }}>
              Not sure which of these you can act on?{" "}
              <Button type="button" size="small" onClick={onDeclarePlan} sx={INLINE_ACTION_SX}>
                Tell us your plan
              </Button>{" "}
              and we will show one figure.
            </Typography>
          )}

          {savings && savings.lastLoginMisleadingCount > 0 && (
            // A fact about the domain, not a warning: a neutral hairline rule, never alert styling,
            // which would make the product look like it is flagging a problem with itself.
            <Typography
              component="p"
              variant="body2"
              data-testid="last-login-note"
              sx={{ borderLeft: 3, borderColor: "divider", pl: 1.5, maxWidth: "62ch" }}
            >
              {lastLoginMisleadingNote(savings.lastLoginMisleadingCount)}
              {onShowMissedSeats && (
                <>
                  {" "}
                  {/* The claim is only worth making if it can be checked. This opens the seat list
                      on exactly the seats counted -- same backend predicate, same number of rows --
                      so an admin can verify it one seat at a time instead of taking it on trust. */}
                  <Button type="button" size="small" onClick={onShowMissedSeats} sx={INLINE_ACTION_SX}>
                    {savings.lastLoginMisleadingCount === 1 ? "Show this seat" : "Show these seats"}
                  </Button>
                </>
              )}
            </Typography>
          )}

          {savings && savings.status === "PARTIAL" && (
            <Typography
              component="p"
              variant="body2"
              sx={{ borderLeft: 3, borderColor: "warning.main", pl: 1.5, maxWidth: "62ch" }}
            >
              {degradedEvidenceNote(savings.degradedVerdictCount)}
            </Typography>
          )}

          {listPrice !== null && (
            <Typography component="p" variant="caption" sx={{ color: "text.secondary" }}>
              Figures with a dotted underline are estimated, in whole or in part, from Google's
              published list price, not a rate you declared. {savings && listPriceNote(savings.planType)}
            </Typography>
          )}

          {savings && (
            <Typography
              component="p"
              variant="caption"
              sx={{ color: "text.secondary" }}
              data-scan-status={savings.status}
              data-snapshot-date={savings.snapshotDate ?? ""}
              data-degraded-verdict-count={savings.degradedVerdictCount}
              data-priced-at={savings.pricedAt ?? ""}
            >
              {savings.snapshotDate ? `Measured ${formatShortDate(savings.snapshotDate)}` : "Not yet measured"}
              {savings.pricedAt ? ` · priced ${formatShortDateTime(savings.pricedAt)}` : ""}
            </Typography>
          )}
        </Box>
      </Box>
    </Card>
  );
}

/**
 * One line of the statement. Its visual weight comes from `kind`, and that state is exposed as
 * `data-row` rather than a class: it is what the tests assert on ("both totals carry equal
 * weight"), so it is named for what it means rather than for how it happens to be styled.
 */
function Row({
  kind,
  label,
  children,
  ruleTop = false,
  writeIn = false,
  estimated = false,
}: {
  kind: "base" | "sub" | "total";
  label: string;
  children: ReactNode;
  ruleTop?: boolean;
  writeIn?: boolean;
  estimated?: boolean;
}) {
  return (
    <TableRow
      data-row={kind}
      data-rule-top={ruleTop || undefined}
      data-write-in={writeIn || undefined}
      sx={writeIn ? { animation: `${writeInKeyframes} 420ms ease-out both` } : undefined}
    >
      <TableCell component="th" scope="row" sx={LABEL_SX[kind]}>
        {label}
      </TableCell>
      <TableCell
        align="right"
        data-cell="value"
        data-provenance={estimated ? "estimated" : undefined}
        aria-description={estimated ? ESTIMATE_SOURCE : undefined}
        title={estimated ? ESTIMATE_SOURCE : undefined}
        sx={[VALUE_SX[kind], estimated && ESTIMATED_SX]}
      >
        {/* The gradient lives on an inner span, not the cell: `background` on the cell would
            override the total row's tinted band, which is exactly what happened first time. */}
        {kind === "total" ? (
          <Box component="span" sx={GRADIENT_TEXT_SX}>
            {children}
          </Box>
        ) : (
          children
        )}
      </TableCell>
    </TableRow>
  );
}

/** The dormant movement "writes in" once when the second stage lands. `Dashboard` passes
 *  `animateDormant={false}` under `prefers-reduced-motion`, so no row carries this then. */
const writeInKeyframes = keyframes`
  from { opacity: 0; transform: translateY(4px); }
  to { opacity: 1; transform: none; }
`;

const TABLE_SX: SxProps<Theme> = {
  // Separate borders with no spacing: in the collapsed model the rule above a tinted row drew a
  // visible seam and notch between the two tinted cells.
  borderCollapse: "separate",
  borderSpacing: 0,
  "& .MuiTableCell-root": { borderBottom: 0, px: 0, py: 1 },
  // A statement, not a data grid: the header row holds only the currency, so it must not carry
  // the theme's shaded table-header band.
  "& .MuiTableCell-head": { bgcolor: "transparent", pb: 0.5 },
  "& [data-rule-top] .MuiTableCell-root": { borderTop: 1, borderColor: "divider", pt: 1.75 },
  // The headline total sits on a soft brand band -- the one focal point of the dashboard. The
  // band is painted once on the ROW and rounded with clip-path, not per cell: two separately
  // tinted cells left an anti-aliased seam where they met. It also separates the total from what
  // is above it, so the row needs no rule of its own.
  "& [data-row='total']": { bgcolor: "brand.soft", clipPath: "inset(0 round 10px)" },
  "& [data-row='total'] .MuiTableCell-root": { py: 1.75, borderTop: 0 },
  "& [data-row='total'] .MuiTableCell-root:first-of-type": { pl: 2 },
  "& [data-row='total'] .MuiTableCell-root:last-of-type": { pr: 2 },
};

const LABEL_SX: Record<"base" | "sub" | "total", SxProps<Theme>> = {
  base: { fontWeight: 500, color: "text.primary" },
  sub: { pl: 2.5, color: "text.secondary", fontSize: "0.875rem" },
  total: { fontWeight: 600, color: "text.primary", fontSize: "1.0625rem" },
};

const VALUE_SX: Record<"base" | "sub" | "total", SystemStyleObject<Theme>> = {
  base: { typography: "figure", fontSize: "1.125rem", color: "text.primary" },
  sub: { typography: "figure", fontSize: "0.9375rem", color: "text.secondary" },
  total: { typography: "figureLarge", fontSize: { xs: "1.75rem", md: "2.25rem" } },
};

/** Gradient text: the one place the brand colour touches a figure, and only on the totals. Soft tints in the dark. */
const GRADIENT_TEXT_SX: SystemStyleObject<Theme> = {
  background: (t) => t.palette.brand.figure,
  WebkitBackgroundClip: "text",
  backgroundClip: "text",
  color: "transparent",
};

const ESTIMATED_SX: SystemStyleObject<Theme> = {
  textDecorationLine: "underline",
  textDecorationStyle: "dotted",
  textUnderlineOffset: "0.2em",
  textDecorationThickness: "1px",
};

const INLINE_ACTION_SX: SxProps<Theme> = { px: 0.75, py: 0, minWidth: 0, verticalAlign: "baseline" };

export default Reconciliation;
