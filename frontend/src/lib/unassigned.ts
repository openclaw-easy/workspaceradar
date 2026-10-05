/**
 * Copy for "Paid but unassigned" (screens/UnassignedSeatsCard.tsx), honest about the plan: on an
 * annual plan the seats can be dropped at renewal; on Flexible Google bills per user, so they cost
 * nothing; with no plan declared we say which applies when. Every number comes from the backend.
 */
import type { Money, UnassignedSeatsDto } from "../api/types";
import { formatLongDate } from "../format/date";
import { formatMoney } from "../format/money";
import { shortLicenceName } from "./licence";

const money = (m: Money) => `${formatMoney(m)} ${m.currency}`;
const seats = (n: number) => `${n} ${n === 1 ? "seat" : "seats"}`;

export function unassignedCopy(u: UnassignedSeatsDto): { headline: string; detail: string; needsPlan: boolean } {
  const parts = u.lines
    .filter((l) => l.unassigned > 0)
    .map((l) => `${l.unassigned} ${shortLicenceName(l.skuName) ?? l.skuId}`);
  const which = parts.length > 0 ? ` (${parts.join(", ")})` : "";
  const isAre = u.unassignedSeats === 1 ? "is" : "are";

  if (u.realisation === "NOT_BILLED") {
    return {
      headline: `${seats(u.unassignedSeats)} unassigned`,
      detail: `On the Flexible plan Google bills per user, so ${u.unassignedSeats === 1 ? "it costs" : "they cost"} nothing.`,
      needsPlan: false,
    };
  }
  const headline = u.monthlyValue ? `${money(u.monthlyValue)} a month` : `${seats(u.unassignedSeats)} unassigned`;
  const base = `${seats(u.unassignedSeats)} you pay for ${isAre} assigned to no one${which}.`;
  const unpriced = u.monthlyValue === null ? " We couldn't price them." : "";
  if (u.realisation === "AT_RENEWAL") {
    const when = u.renewalDate ? `when you renew on ${formatLongDate(u.renewalDate)}` : "when you renew";
    return { headline, detail: `${base}${unpriced} Lower your licence count ${when}.`, needsPlan: false };
  }
  return {
    headline,
    detail: `${base}${unpriced} On an annual plan you can drop them at renewal; on Flexible they already cost nothing.`,
    needsPlan: true,
  };
}
