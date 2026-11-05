/**
 * Copy for the edition check (screens/EditionFitCard.tsx). Every number comes from the backend's
 * EditionFitEngine; this only words it, honest about the plan and about what can't be measured.
 */
import type { BusinessEdition, EditionCaveat, EditionFitDto, Money } from "../api/types";
import { formatLongDate } from "../format/date";
import { formatMoney } from "../format/money";
import { LOCALE } from "./locale";

export const EDITION_NAME: Record<BusinessEdition, string> = {
  STARTER: "Business Starter",
  STANDARD: "Business Standard",
  PLUS: "Business Plus",
};

export const CAVEAT_TEXT: Record<EditionCaveat, string> = {
  NO_MEET_RECORDING: "Nobody needs to record Meet calls (Starter can't).",
  MEETINGS_OVER_100: "No meeting has more than 100 people (Starter's limit).",
  MEETINGS_OVER_150: "No meeting has more than 150 people (Standard's limit).",
  NO_NOISE_CANCELLATION: "You can do without Meet's noise cancellation.",
};

const storageFormatter = new Intl.NumberFormat(LOCALE, { maximumFractionDigits: 1 });

/** "160 GB", "2.5 TB" -- binary units, as Google states its pools (30 GB, 2 TB per user). */
export function formatStorage(mb: number): string {
  if (mb >= 1024 * 1024) return `${storageFormatter.format(mb / (1024 * 1024))} TB`;
  if (mb >= 1024) return `${storageFormatter.format(mb / 1024)} GB`;
  return `${storageFormatter.format(mb)} MB`;
}

const money = (m: Money) => `${formatMoney(m)} ${m.currency}`;

export function editionCopy(f: EditionFitDto): { headline: string; detail: string; when: string } {
  const current = f.current ? EDITION_NAME[f.current] : "your edition";
  const target = f.target ? EDITION_NAME[f.target] : "a smaller edition";
  const headline = f.monthlySaving ? `${money(f.monthlySaving)} a month` : `${target} may be enough`;
  const storage =
    f.usedMb !== null && f.targetPoolMb !== null
      ? ` Your domain uses ${formatStorage(f.usedMb)} of storage; ${target} includes ${formatStorage(f.targetPoolMb)} for ${f.seats} users.`
      : "";
  const vault = f.current === "PLUS" && f.vaultUsed === false ? " Nobody used Vault in the last six months." : "";
  const counted = f.seats - f.keptSeats;
  const overlap =
    f.monthlySaving && counted > 0
      ? ` The saving counts the ${f.keptSeats} seats left once the ${counted} already counted as idle or as shared mailboxes are removed, so it adds to those figures.`
      : "";
  const detail = `All ${f.seats} seats are on ${current}.${storage}${vault}${overlap}`;
  const when =
    f.realisation === "NOW"
      ? `Moving the whole domain to ${target} would save this from your next bill.`
      : f.realisation === "AT_RENEWAL"
        ? `On your annual plan you can move to ${target} at renewal${f.renewalDate ? ` on ${formatLongDate(f.renewalDate)}` : ""}, if you choose it when you renew.`
        : `On Flexible you could move to ${target} now; on an annual plan, at renewal, if you choose it when you renew.`;
  return { headline, detail, when };
}
