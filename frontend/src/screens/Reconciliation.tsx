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
 *     `UNKNOWN` shows both, plus a plain invitation link -- never a gate.
 *
 * Provenance is carried by weight and a dotted underline, never by colour (plan: "certainty is
 * not sentiment"). Only a `LIST_PRICE_ESTIMATE` figure gets `.figure--estimated` (the dotted
 * underline from `base.css`) plus an `aria-description` naming the source -- content a
 * `body.textContent` scan cannot see; assert on the attribute directly (Task 21's review left
 * this exact blind spot as a warning for this task).
 */
import type { Money, PlanType, SavingsDto } from "../api/types";
import { formatLongDate, formatShortDate } from "../format/date";
import { formatMoney, formatMoneyOrDash } from "../format/money";

export interface ReconciliationProps {
  committedMonthly: Money | null;
  savings: SavingsDto | null;
  /** Whether the dormant movement should carry the one-time write-in animation class. Defaults
   *  to `true`; `Dashboard` passes `false` under `prefers-reduced-motion: reduce`. */
  animateDormant?: boolean;
}

function sumMoney(values: Money[]): Money | null {
  if (values.length === 0) return null;
  const minorUnits = values.reduce((total, value) => total + value.minorUnits, 0);
  return { minorUnits, currency: values[0].currency };
}

function showsThisMonth(planType: PlanType): boolean {
  return planType !== "ANNUAL_COMMITMENT";
}

function showsAtRenewal(planType: PlanType): boolean {
  return planType !== "FLEXIBLE";
}

function Reconciliation({ committedMonthly, savings, animateDormant = true }: ReconciliationProps) {
  const rowClass = (...parts: Array<string | false>): string =>
    ["dashboard__reconciliation__row", ...parts].filter(Boolean).join(" ");
  const dormantAnimationClass = animateDormant ? "dashboard__reconciliation__row--write-in" : false;

  const totalSeats = savings
    ? savings.dormantSeatCount + savings.activeSeatCount + savings.unknownSeatCount
    : null;
  const declared = savings?.byProvenance.ADMIN_DECLARED ?? null;
  const listPrice = savings?.byProvenance.LIST_PRICE_ESTIMATE ?? null;
  const dormantTotal = savings
    ? sumMoney([declared, listPrice].filter((money): money is Money => money !== null))
    : null;

  const thisMonth = savings !== null && showsThisMonth(savings.planType);
  const atRenewal = savings !== null && showsAtRenewal(savings.planType);

  return (
    <div className="dashboard__reconciliation-wrap">
      <table className="dashboard__reconciliation" aria-label="Savings reconciliation">
        <tbody>
          <tr className={rowClass()}>
            <th scope="row" className="dashboard__reconciliation__label">
              Monthly licence spend
            </th>
            <td className="dashboard__reconciliation__value figure">
              {formatMoneyOrDash(committedMonthly)}
            </td>
          </tr>

          {savings && (
            <>
              <tr className={rowClass("dashboard__reconciliation__row--rule-top", dormantAnimationClass)}>
                <th scope="row" className="dashboard__reconciliation__label">
                  Dormant seats ({savings.dormantSeatCount} of {totalSeats})
                </th>
                <td className="dashboard__reconciliation__value figure">
                  {formatMoneyOrDash(dormantTotal)}
                </td>
              </tr>

              {declared !== null && (
                <tr className={rowClass("dashboard__reconciliation__row--sub", dormantAnimationClass)}>
                  <th scope="row" className="dashboard__reconciliation__label">
                    from rates you declared
                  </th>
                  <td className="dashboard__reconciliation__value figure">{formatMoney(declared)}</td>
                </tr>
              )}

              {listPrice !== null && (
                <tr className={rowClass("dashboard__reconciliation__row--sub", dormantAnimationClass)}>
                  <th scope="row" className="dashboard__reconciliation__label">
                    from list prices
                  </th>
                  <td
                    className="dashboard__reconciliation__value figure figure--estimated"
                    aria-description="Estimated from Google's published list price for this SKU -- not a rate you told us you pay."
                  >
                    {formatMoney(listPrice)}
                  </td>
                </tr>
              )}

              {savings.unpricedDormantSeatCount > 0 && (
                <tr className={rowClass("dashboard__reconciliation__row--sub", dormantAnimationClass)}>
                  <th scope="row" className="dashboard__reconciliation__label">
                    {savings.unpricedDormantSeatCount}{" "}
                    seat{savings.unpricedDormantSeatCount === 1 ? "" : "s"} we could not price
                  </th>
                  <td className="dashboard__reconciliation__value figure">—</td>
                </tr>
              )}

              {thisMonth && (
                <tr
                  className={rowClass(
                    "dashboard__reconciliation__row--rule-top",
                    "dashboard__reconciliation__row--total",
                    dormantAnimationClass,
                  )}
                >
                  <th scope="row" className="dashboard__reconciliation__label">
                    Releasable this month
                  </th>
                  <td className="dashboard__reconciliation__value figure">
                    {formatMoneyOrDash(savings.realisableNow)}
                  </td>
                </tr>
              )}

              {atRenewal && (
                <tr
                  className={rowClass(
                    thisMonth
                      ? "dashboard__reconciliation__row--sub"
                      : "dashboard__reconciliation__row--rule-top dashboard__reconciliation__row--total",
                    dormantAnimationClass,
                  )}
                >
                  <th scope="row" className="dashboard__reconciliation__label">
                    Releasable at renewal{" "}
                    {savings.renewalDate
                      ? `(${formatLongDate(savings.renewalDate)})`
                      : "(renewal date unknown)"}
                  </th>
                  <td className="dashboard__reconciliation__value figure">
                    {formatMoneyOrDash(savings.realisableAtRenewal)}
                  </td>
                </tr>
              )}
            </>
          )}
        </tbody>
      </table>

      {savings && savings.planType === "UNKNOWN" && (
        <p className="dashboard__reconciliation__invite">
          Not sure which of these you can act on?{" "}
          <a href="/settings/plan">Tell us your plan</a> and we will show one figure.
        </p>
      )}

      {savings && savings.status === "PARTIAL" && (
        <p className="dashboard__reconciliation__partial-note">
          Some usage reports were missing, so <strong>{savings.degradedVerdictCount}</strong>{" "}
          seat{savings.degradedVerdictCount === 1 ? "" : "s"}{" "}
          {savings.degradedVerdictCount === 1 ? "is" : "are"} judged on incomplete evidence.
        </p>
      )}

      {savings && (
        <p
          className="dashboard__reconciliation__caption"
          data-scan-status={savings.status}
          data-snapshot-date={savings.snapshotDate ?? ""}
          data-degraded-verdict-count={savings.degradedVerdictCount}
        >
          {savings.snapshotDate ? `Measured ${formatShortDate(savings.snapshotDate)}` : "Not yet measured"}
        </p>
      )}
    </div>
  );
}

export default Reconciliation;
