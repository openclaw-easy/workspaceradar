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
 * not sentiment"). A `LIST_PRICE_ESTIMATE` figure gets `.figure--estimated` (the dotted
 * underline from `base.css`) plus both an `aria-description` AND a `title` naming the source --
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
import type { Currency, Money, PlanType, SavingsDto } from "../api/types";
import { formatLongDate, formatShortDate, formatShortDateTime } from "../format/date";
import { formatMoney, formatMoneyOrDash } from "../format/money";
import { ESTIMATE_SOURCE, degradedEvidenceNote, lastLoginMisleadingNote } from "../lib/copy";

export interface ReconciliationProps {
  committedMonthly: Money | null;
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
  savings,
  sessionCurrency,
  animateDormant = true,
  onDeclarePlan,
  onShowMissedSeats,
}: ReconciliationProps) {
  const rowClass = (...parts: Array<string | false>): string =>
    ["dashboard__reconciliation__row", ...parts].filter(Boolean).join(" ");
  const dormantAnimationClass = animateDormant ? "dashboard__reconciliation__row--write-in" : false;

  const currency = savings?.currency ?? sessionCurrency;

  const totalSeats = savings
    ? savings.dormantSeatCount + savings.activeSeatCount + savings.unknownSeatCount
    : null;
  const declared = savings?.byProvenance.ADMIN_DECLARED ?? null;
  const listPrice = savings?.byProvenance.LIST_PRICE_ESTIMATE ?? null;
  const dormantTotal = savings
    ? sumMoney(savings.currency, [declared, listPrice].filter((money): money is Money => money !== null))
    : null;

  const thisMonth = savings !== null && showsThisMonth(savings.planType);
  const atRenewal = savings !== null && showsAtRenewal(savings.planType);
  // Both branches true only for an UNKNOWN plan -- that is the one case the two rows must read
  // as equally weighted, neither one demoted to a "sub" row under the other.
  const equalWeight = thisMonth && atRenewal;

  return (
    <div className="dashboard__reconciliation-wrap">
      <table className="dashboard__reconciliation" aria-label="Savings reconciliation">
        <thead>
          <tr>
            <th scope="col" className="dashboard__reconciliation__label" />
            <th scope="col" className="dashboard__reconciliation__currency">
              {currency}
            </th>
          </tr>
        </thead>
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
                    aria-description={ESTIMATE_SOURCE}
                    title={ESTIMATE_SOURCE}
                  >
                    {formatMoney(listPrice)}
                  </td>
                </tr>
              )}

              {savings.suspendedDormantSeatCount > 0 && (
                <tr className={rowClass("dashboard__reconciliation__row--sub", dormantAnimationClass)}>
                  <th scope="row" className="dashboard__reconciliation__label">
                    {savings.suspendedDormantSeatCount}{" "}
                    of these {savings.suspendedDormantSeatCount === 1 ? "is a suspended seat" : "are suspended seats"},
                    which can still hold a licence
                  </th>
                  <td className="dashboard__reconciliation__value figure">—</td>
                </tr>
              )}

              {savings.unknownSeatCount > 0 && (
                <tr className={rowClass("dashboard__reconciliation__row--sub", dormantAnimationClass)}>
                  <th scope="row" className="dashboard__reconciliation__label">
                    {savings.unknownSeatCount}{" "}
                    seat{savings.unknownSeatCount === 1 ? "" : "s"} we could not judge, counted as
                    neither dormant nor active
                  </th>
                  <td className="dashboard__reconciliation__value figure">—</td>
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
                    equalWeight
                      ? "dashboard__reconciliation__row--total"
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

      {savings && savings.planType === "UNKNOWN" && onDeclarePlan && (
        <p className="dashboard__reconciliation__invite">
          Not sure which of these you can act on?{" "}
          <button
            type="button"
            className="dashboard__reconciliation__invite-action"
            onClick={onDeclarePlan}
          >
            Tell us your plan
          </button>{" "}
          and we will show one figure.
        </p>
      )}

      {savings && savings.lastLoginMisleadingCount > 0 && (
        <p className="dashboard__reconciliation__accuracy-note" data-testid="last-login-note">
          {lastLoginMisleadingNote(savings.lastLoginMisleadingCount)}
          {onShowMissedSeats && (
            <>
              {" "}
              {/* The claim is only worth making if it can be checked. This opens the seat list
                  on exactly the seats counted -- same backend predicate, same number of rows --
                  so an admin can verify it one seat at a time instead of taking it on trust. */}
              <button
                type="button"
                className="dashboard__reconciliation__invite-action"
                onClick={onShowMissedSeats}
              >
                {savings.lastLoginMisleadingCount === 1 ? "Show this seat" : "Show these seats"}
              </button>
            </>
          )}
        </p>
      )}

      {savings && savings.status === "PARTIAL" && (
        <p className="dashboard__reconciliation__partial-note">
          {degradedEvidenceNote(savings.degradedVerdictCount)}
        </p>
      )}

      {listPrice !== null && (
        <p className="dashboard__reconciliation__legend">
          Figures with a dotted underline (like the one above) are estimated from Google's
          published list price, not a rate you declared.
        </p>
      )}

      {savings && (
        <p
          className="dashboard__reconciliation__caption"
          data-scan-status={savings.status}
          data-snapshot-date={savings.snapshotDate ?? ""}
          data-degraded-verdict-count={savings.degradedVerdictCount}
          data-priced-at={savings.pricedAt ?? ""}
        >
          {savings.snapshotDate ? `Measured ${formatShortDate(savings.snapshotDate)}` : "Not yet measured"}
          {savings.pricedAt ? ` · priced ${formatShortDateTime(savings.pricedAt)}` : ""}
        </p>
      )}
    </div>
  );
}

export default Reconciliation;
