/**
 * Copy for "Saved with WorkspaceRadar" (screens/BankedSavingsCard.tsx). The wording follows the
 * declared plan (CLAUDE.md §6 risk 1); every number comes from the backend (Rule 9).
 */
import type { Money, ReleasedSummaryDto } from "../api/types";
import { formatLongDate } from "../format/date";
import { formatMoney } from "../format/money";

const money = (m: Money) => `${formatMoney(m)} ${m.currency}`;
const licences = (n: number) => `${n} ${n === 1 ? "licence" : "licences"}`;

/** The banked-savings card's headline and the line under it, from the backend's figures only. */
export function bankedCopy(released: ReleasedSummaryDto): { headline: string; detail: string; needsPlan: boolean } {
  const b = released.banked;
  const unpriced = released.unpricedCount > 0 ? ` (${licences(released.unpricedCount)} not priced)` : "";
  const since = released.since ? ` since ${formatLongDate(released.since.slice(0, 10))}` : "";

  if (b.monthlyValue === null) {
    return {
      headline: `${licences(released.count)} released`,
      detail: `Released${since}. We couldn't price ${released.count === 1 ? "it" : "them"}, so there's no figure to show.`,
      needsPlan: false,
    };
  }

  const monthly = `${money(b.monthlyValue)} a month`;
  const soFar = b.accruedToDate && b.accruedToDate.minorUnits > 0
    ? ` About ${money(b.accruedToDate)} saved so far (estimated by day).`
    : "";
  switch (b.realisation) {
    case "NOW":
      return {
        headline: monthly,
        detail: `${licences(released.count)} released${since}${unpriced}.${soFar}`,
        needsPlan: false,
      };
    case "AT_RENEWAL":
      return {
        headline: monthly,
        detail: `${licences(released.count)} released${since}${unpriced}. On your annual plan this comes off the bill ${
          b.nextEffectiveOn ? `from your renewal on ${formatLongDate(b.nextEffectiveOn)}` : "from your next renewal"
        }, if you renew for fewer licences.${soFar}`,
        needsPlan: false,
      };
    case "DEPENDS_ON_PLAN":
      return {
        headline: monthly,
        detail: `${licences(released.count)} released${since}${unpriced}. When this comes off your bill depends on your plan: on Flexible it already has, on an annual plan from your renewal, if you renew for fewer licences.`,
        needsPlan: true,
      };
  }
}
