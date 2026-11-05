/**
 * Copy for "Shared mailboxes on paid seats" (screens/SharedMailboxCard.tsx). Every number comes
 * from the backend's SharedMailboxEngine; a suggestion, never a verdict.
 */
import type { Money, SharedMailboxesDto } from "../api/types";
import { formatLongDate } from "../format/date";
import { formatMoney } from "../format/money";

const money = (m: Money) => `${formatMoney(m)} ${m.currency}`;

/** The shared-mailbox card's headline and the line under it, honest about the plan. */
export function mailboxCopy(m: SharedMailboxesDto): { headline: string; detail: string } {
  const n = m.candidates.length;
  const headline = m.monthlyValue ? `${money(m.monthlyValue)} a month` : `${n} shared ${n === 1 ? "mailbox" : "mailboxes"}`;
  const it = n === 1 ? "it" : "them";
  const when =
    m.realisation === "NOW"
      ? ""
      : m.realisation === "AT_RENEWAL"
        ? ` On your annual plan the licence${n === 1 ? "" : "s"} can go at renewal${m.renewalDate ? ` on ${formatLongDate(m.renewalDate)}` : ""}, if you renew for fewer licences.`
        : " On an annual plan, from renewal, if you renew for fewer licences.";
  return {
    headline,
    detail:
      `${n} paid ${n === 1 ? "seat looks" : "seats look"} like a shared role inbox: ${n === 1 ? "it receives" : "they receive"} mail, but nobody creates files or chats from ${it}. ` +
      `A Google Group with a Collaborative Inbox, or an alias on someone's account, does the same for free. Check who reads ${it} first.${when}`,
  };
}
