/**
 * SeatTable -- the seat-by-seat ledger behind the Dashboard's reconciliation (Task 23, batch-3
 * plan). `Reconciliation` shows the sum; this shows the rows that sum was built from. Every seat
 * the scan judged gets a row here, including the ones `Reconciliation` never prices: an
 * `UNKNOWN` verdict or a partly-priced seat is *incomplete* evidence, not a bad result, and
 * hiding those rows would be the same "silent zero" failure mode `formatMoneyOrDash` exists to
 * prevent one screen up (see `src/format/money.ts`'s own doc comment).
 *
 * CLAUDE.md rule 2 pins the header text on the money column: a "licence cost", never a "saving".
 * `SeatDto.monthlyLicenceCost`'s own KDoc says the same thing (Batch 2's rename) -- it is a real,
 * useful number on its own, but whether it can actually be released this month depends on the
 * envelope's `planType` (`SeatPageDto.planType`), not on this row. Calling it a saving here would
 * turn a true number back into a promise this table has no way to keep.
 *
 * CLAUDE.md rule 3: `UNKNOWN` and an unpriced seat are rendered in muted ink with an em dash
 * where there is no figure -- never the `--alert` token, which this file reserves for nothing at
 * all. An unpriced or unjudged seat is not a failure, just an incomplete one; `--alert` is for
 * `PARTIAL`/`FAILED` scan-level qualifiers, not for a row's own missing figure.
 *
 * `currency` is threaded in as a prop rather than read off any row, because `SeatPageDto` carries
 * no currency field of its own (only the tenant's session and `SavingsDto` do) -- the licence-
 * cost column header states the unit once, exactly the convention `Reconciliation` uses for its
 * own currency column, rather than repeating a symbol on every row.
 *
 * A `LIST_PRICE_ESTIMATE` cost figure gets `Reconciliation`'s own `ESTIMATE_SOURCE` string as
 * both `title` and `aria-description` (imported, not retyped, so the two screens' copy cannot
 * drift apart) -- `Reconciliation.tsx`'s own doc comment explains why both are needed: the
 * dotted underline is a sighted-only cue, and `aria-description` alone is not reliably announced
 * by every screen reader (fix round finding 5 there), so `title` is not decoration, it is the
 * fallback. Dropped in this file's first pass; restored in the Task 23 fix round (Important 1).
 *
 * The envelope's own qualifiers (final whole-branch review, important 1). `SeatPageDto` carries
 * `planType`, `renewalDate` and `degradedVerdictCount` specifically so this screen can qualify
 * its money column the way `Reconciliation` qualifies its own totals -- its KDoc says in as many
 * words that "an `ANNUAL_COMMITMENT` tenant's seat list must not be rendered as a table of money
 * the admin can release this month" -- and all three were consumed by nothing here until the
 * final review. Now: under `ANNUAL_COMMITMENT` the money column header itself carries the
 * at-renewal qualifier (with the renewal date when known), and a `PARTIAL` page carries the
 * incomplete-evidence note. Both strings come from `../lib/copy`, the same module
 * `Reconciliation` reads them from, so the two screens cannot drift into two vocabularies for
 * one fact.
 *
 * `page.status` is rendered through `SCAN_STATUS_LABEL`, never as the bare enum: `PARTIAL` and
 * `COMPLETE` are wire values, and they were reaching the caption as user-facing text.
 *
 * `skuIds` is a real column (same review, important 4). `Settings` tells the admin to take "the
 * SKU id from your seat list" to declare a price override -- the only route to `ADMIN_DECLARED`
 * provenance, and the documented workaround for the empty `sku_price` table -- and that
 * instruction was false while this table rendered no SKU id anywhere.
 *
 * Rows carry `data-seat-id` and a `tabIndex` so they are keyboard-reachable and individually
 * identifiable. `onSelectSeat` (Task 24) is the click/Enter/Space activation hook `EvidenceDrawer`
 * opens from -- optional, so any caller/test that only exercises the ledger view, with no drawer
 * wiring at all, keeps working unchanged.
 */
import type { Currency, DormancyState, SeatDto, SeatPageDto } from "../api/types";
import { formatShortDate, formatShortDateTime } from "../format/date";
import { formatMoneyOrDash } from "../format/money";
import {
  atRenewalQualifier,
  degradedEvidenceNote,
  ESTIMATE_SOURCE,
  SCAN_STATUS_LABEL,
} from "../lib/copy";

export interface SeatTableProps {
  page: SeatPageDto;
  currency: Currency;
  /** Called with a seat's id when its row is activated -- click, Enter, or Space -- to open
   *  Task 24's evidence drawer. Optional so callers/tests that only exercise the ledger view
   *  (no drawer wiring at all) keep working unchanged. */
  onSelectSeat?: (seatId: string) => void;
}

const STATE_LABEL: Record<DormancyState, string> = {
  DORMANT: "Dormant",
  ACTIVE: "Active",
  UNKNOWN: "Unknown",
};

function stateCellClassName(state: DormancyState): string {
  const base = "seat-table__state";
  // UNKNOWN reads as incomplete, not bad -- muted ink only, never the alert token (CLAUDE.md
  // rule 3). DORMANT/ACTIVE stay plain ink; the money column, not the state column, is where a
  // seat's cost genuinely differs.
  return state === "UNKNOWN" ? `${base} ${base}--unknown` : base;
}

function costCellClassName(seat: SeatDto): string {
  const parts = ["seat-table__cost-figure", "figure"];
  if (seat.monthlyLicenceCost === null) parts.push("seat-table__cost-figure--incomplete");
  // Provenance is carried by weight and a dotted underline, never colour -- the same convention
  // `Reconciliation`/`base.css`'s `.figure--estimated` already establishes.
  if (seat.provenance === "LIST_PRICE_ESTIMATE") parts.push("figure--estimated");
  return parts.join(" ");
}

function SeatRow({ seat, onSelectSeat }: { seat: SeatDto; onSelectSeat?: (seatId: string) => void }) {
  const unpriced = seat.unpricedSkuCount > 0;

  return (
    <tr
      className="seat-table__row"
      tabIndex={0}
      data-seat-id={seat.seatId}
      onClick={onSelectSeat ? () => onSelectSeat(seat.seatId) : undefined}
      onKeyDown={
        onSelectSeat
          ? (event) => {
              // Enter and Space are the two keys that "activate" a focused, non-native-button
              // element -- the same convention a real <button> gets for free.
              if (event.key !== "Enter" && event.key !== " ") return;
              event.preventDefault();
              onSelectSeat(seat.seatId);
            }
          : undefined
      }
    >
      <th scope="row" className="seat-table__cell seat-table__seat">
        {seat.primaryEmail}
      </th>
      <td className="seat-table__cell seat-table__org-unit">{seat.orgUnitPath}</td>
      <td className={`seat-table__cell ${stateCellClassName(seat.state)}`}>
        {STATE_LABEL[seat.state]}
        {seat.lastLoginMisleading && (
          // A qualifier on ACTIVE, not a separate state: the seat IS active. What this adds is
          // the reason an admin should care -- a last-sign-in tool would have called it dormant.
          // Plain text rather than an icon so it reads the same to a screen reader as it does on
          // screen, and so the claim is stated rather than implied.
          <span className="seat-table__state-note"> · not signed in recently</span>
        )}
        {seat.suspended ? " (suspended)" : ""}
      </td>
      <td className="seat-table__cell seat-table__days figure">
        {seat.daysInactive === null ? (
          <span className="seat-table__dash">—</span>
        ) : (
          seat.daysInactive
        )}
      </td>
      <td className="seat-table__cell seat-table__last-activity">
        {seat.lastActivityAt ? (
          formatShortDateTime(seat.lastActivityAt)
        ) : (
          <span className="seat-table__dash">—</span>
        )}
      </td>
      <td className="seat-table__cell seat-table__skus">
        {seat.skuIds.length === 0 ? (
          <span className="seat-table__dash">—</span>
        ) : (
          seat.skuIds.join(", ")
        )}
      </td>
      <td className="seat-table__cell seat-table__cost">
        <span
          className={costCellClassName(seat)}
          // The dotted underline (`.figure--estimated`) is a sighted-only cue. `title` and
          // `aria-description` carry the same explanation for a mouse tooltip and a screen
          // reader respectively -- `aria-description` is ARIA 1.3 and not reliably announced by
          // every screen reader (VoiceOver/Safari in particular), so `title` is not decoration,
          // it is the fallback. Same convention `Reconciliation` uses for its own estimated
          // figure (fix round finding 5 there; dropped here in the first pass -- Task 23 fix
          // round, Important 1).
          {...(seat.provenance === "LIST_PRICE_ESTIMATE"
            ? { "aria-description": ESTIMATE_SOURCE, title: ESTIMATE_SOURCE }
            : {})}
        >
          {formatMoneyOrDash(seat.monthlyLicenceCost)}
        </span>
        {unpriced && (
          <span className="seat-table__unpriced-note">
            {seat.unpricedSkuCount} SKU{seat.unpricedSkuCount === 1 ? "" : "s"} unpriced
          </span>
        )}
      </td>
    </tr>
  );
}

function SeatTable({ page, currency, onSelectSeat }: SeatTableProps) {
  return (
    <div className="seat-table-wrap">
      {/*
       * The envelope's own qualifiers -- same convention as `Reconciliation`'s caption
       * (`data-scan-status`/`data-snapshot-date`) -- sit above the table itself, in visible
       * text, so a PARTIAL page never reads as confidently as a COMPLETE one (CLAUDE.md rule 3,
       * this DTO's own KDoc on `SeatPageDto`).
       */}
      <p
        className="seat-table__caption"
        data-scan-status={page.status}
        data-snapshot-date={page.snapshotDate ?? ""}
        data-degraded-verdict-count={page.degradedVerdictCount}
        data-plan-type={page.planType}
        data-renewal-date={page.renewalDate ?? ""}
      >
        {SCAN_STATUS_LABEL[page.status]}
        {page.snapshotDate ? ` · Measured ${formatShortDate(page.snapshotDate)}` : " · Not yet measured"}
      </p>

      {page.status === "PARTIAL" && (
        <p className="seat-table__partial-note">{degradedEvidenceNote(page.degradedVerdictCount)}</p>
      )}

      {page.seats.length === 0 ? (
        <p className="seat-table__empty">No seats on this page.</p>
      ) : (
        <table className="seat-table" aria-label="Seats">
          <thead>
            <tr>
              <th scope="col" className="seat-table__cell seat-table__seat">
                Seat
              </th>
              <th scope="col" className="seat-table__cell seat-table__org-unit">
                Org unit
              </th>
              <th scope="col" className="seat-table__cell seat-table__state">
                State
              </th>
              <th scope="col" className="seat-table__cell seat-table__days">
                Days inactive
              </th>
              <th scope="col" className="seat-table__cell seat-table__last-activity">
                Last activity
              </th>
              <th scope="col" className="seat-table__cell seat-table__skus">
                SKU id
              </th>
              <th scope="col" className="seat-table__cell seat-table__cost">
                Licence cost ({currency})
                {page.planType === "ANNUAL_COMMITMENT" && (
                  <span className="seat-table__cost-qualifier">
                    {atRenewalQualifier(page.renewalDate)}
                  </span>
                )}
              </th>
            </tr>
          </thead>
          <tbody>
            {page.seats.map((seat) => (
              <SeatRow key={seat.seatId} seat={seat} onSelectSeat={onSelectSeat} />
            ))}
          </tbody>
        </table>
      )}
    </div>
  );
}

export default SeatTable;
