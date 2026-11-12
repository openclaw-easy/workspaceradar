/**
 * Billing copy (docs/superpowers/specs/2026-10-10-billing-design.md §2, §5). Currency is always
 * stated; no pronoun for people.
 */
import type { BillingDto, BillingInterval, BillingTier, Money } from "../api/types";
import { formatLongDate } from "../format/date";
import { formatMoney } from "../format/money";

export const PAID_PLAN_NAME = "WorkspaceRadar Paid";

export const TIER_NAME: Record<BillingTier, string> = { SMALL: "Small", BUSINESS: "Business" };

/** Spec §3's prices, for copy shown before Stripe's are loaded (the 30 days' notice). */
export const LIST_PRICES_SENTENCE = "€5 a month per domain, or €15 from 26 licensed users (€50 and €150 a year)";

/** Spec §3's monthly price per tier, for copy when Stripe's prices did not load. */
const LIST_MONTHLY: Record<BillingTier, string> = { SMALL: "€5", BUSINESS: "€15" };

/** A paid feature is locked only when billing applies and the domain is not paid. No state: unlocked. */
export function isLocked(billing: BillingDto | null): boolean {
  return billing !== null && billing.enabled && !billing.paid;
}

export function priceOf(billing: BillingDto, tier: BillingTier, interval: BillingInterval): Money | null {
  return billing.prices.find((p) => p.tier === tier && p.interval === interval)?.amount ?? null;
}

/** "€5", "€150", "€5.50"; any other currency as "5.00 USD". */
export function amountText(money: Money): string {
  if (money.currency !== "EUR") return `${formatMoney(money)} ${money.currency}`;
  return money.minorUnits % 100 === 0 ? `€${money.minorUnits / 100}` : `€${formatMoney(money)}`;
}

/**
 * The locked card's one line (spec §2), at the domain's own monthly price: Stripe's when loaded, else
 * the published one for its tier. A domain whose size isn't known yet (no finished scan, or no billing
 * state) is shown both prices, never one amount that may be the wrong tier's.
 */
export function paidFeatureLine(billing: BillingDto | null): string {
  const intro = `Part of ${PAID_PLAN_NAME}: weekly rescans with the weekly briefing, approved actions, history, AI seats and exports.`;
  const tier = billing?.tier ?? null;
  if (billing === null) return `${intro} ${LIST_PRICES_SENTENCE}.`;
  if (tier === null) return `${intro} ${pricesSentence(billing)}.`;
  const monthly = priceOf(billing, tier, "MONTH");
  return `${intro} ${monthly ? amountText(monthly) : LIST_MONTHLY[tier]} a month for your domain.`;
}

/** [LIST_PRICES_SENTENCE] in Stripe's amounts when all four are loaded, else the published one. */
function pricesSentence(billing: BillingDto): string {
  const [sm, bm, sy, by] = (
    [["SMALL", "MONTH"], ["BUSINESS", "MONTH"], ["SMALL", "YEAR"], ["BUSINESS", "YEAR"]] as const
  ).map(([tier, interval]) => priceOf(billing, tier, interval));
  if (!sm || !bm || !sy || !by) return LIST_PRICES_SENTENCE;
  return `${amountText(sm)} a month per domain, or ${amountText(bm)} from 26 licensed users (${amountText(sy)} and ${amountText(by)} a year)`;
}

/** Spec §5: "Your next free scan is on 9 November. Paid scans any time." */
export function nextFreeScanText(nextFreeScanAt: string): string {
  return `Your next free scan is on ${formatLongDate(nextFreeScanAt.slice(0, 10))}. Paid scans any time.`;
}

/** A refused free scan: the date when the server named one, the plain fact when it did not. */
export function freeScanUsedText(nextFreeScanAt: string | null): string {
  return nextFreeScanAt
    ? nextFreeScanText(nextFreeScanAt)
    : "The free scan of the last 30 days is used. Paid scans any time.";
}

/** Spec §5: "18 licensed users, so Small". */
export function tierReason(licensedUsers: number, tier: BillingTier): string {
  return `${licensedUsers} licensed ${licensedUsers === 1 ? "user" : "users"}, so ${TIER_NAME[tier]}`;
}
