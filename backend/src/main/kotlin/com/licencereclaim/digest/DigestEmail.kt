package com.licencereclaim.digest

import com.licencereclaim.mail.OutgoingEmail
import com.licencereclaim.money.MoneyText
import com.licencereclaim.savings.SavingsLabels
import java.time.LocalDate

/**
 * The change digest as an email. A pure function of its inputs.
 *
 * Counts and money only, never a name (spec §1). Every figure carries the qualifier the
 * dashboard gives it: the plan wording on the releasable figures, and `*` wherever a list price
 * fed the number. The email is read with no screen beside it, so it must not overstate what the
 * customer's plan can realise (CLAUDE.md Risk 1, Rule 3).
 */
object DigestEmail {

    data class Links(val history: String, val unsubscribe: String)

    fun render(facts: DigestFacts, recipient: String, optedInOn: LocalDate?, links: Links, today: LocalDate): OutgoingEmail {
        val lines = contentLines(facts, today)
        val why = "You're getting this because you switched on change emails for ${facts.primaryDomain}" +
            (optedInOn?.let { " on ${it.format(SavingsLabels.longDate)}" } ?: "") + "."
        val readOnly = "We read; we never remove a licence ourselves."

        val text = buildString {
            lines.forEach { append(it).append("\n\n") }
            append("See what changed: ${links.history}\n\n")
            append("--\n$why\n$readOnly\nStop these emails: ${links.unsubscribe}\n")
        }

        val html = buildString {
            append("<!DOCTYPE html><html lang=\"en-GB\"><body style=\"font-family:Arial,Helvetica,sans-serif;font-size:15px;color:#1a1a1a;line-height:1.5\">")
            lines.forEach { append("<p>${esc(it)}</p>") }
            append("<p><a href=\"${esc(links.history)}\">See what changed</a></p>")
            append("<hr style=\"border:0;border-top:1px solid #ddd\"/>")
            append("<p style=\"font-size:12px;color:#666\">${esc(why)}<br/>${esc(readOnly)}<br/>")
            append("<a href=\"${esc(links.unsubscribe)}\" style=\"color:#666\">Stop these emails</a></p>")
            append("</body></html>")
        }

        return OutgoingEmail(
            to = recipient,
            subject = subject(facts),
            text = text,
            html = html,
            headers = mapOf(
                "List-Unsubscribe" to "<${links.unsubscribe}>",
                "List-Unsubscribe-Post" to "List-Unsubscribe=One-Click",
            ),
        )
    }

    fun subject(facts: DigestFacts): String {
        val parts = listOfNotNull(
            facts.becameDormant.count.takeIf { it > 0 }?.let { "${plural(it, "seat")} became dormant" },
            facts.released.count.takeIf { it > 0 }?.let { "${plural(it, "licence")} released" },
        )
        return "${parts.joinToString(", ")} on ${facts.primaryDomain}"
    }

    private fun contentLines(f: DigestFacts, today: LocalDate): List<String> = buildList {
        add("Since the scan on ${f.previousScanOn.format(SavingsLabels.longDate)}, the scan on ${f.scanOn.format(SavingsLabels.longDate)} found:")
        if (f.becameDormant.count > 0) {
            val n = f.becameDormant.count
            add("${plural(n, "seat")} became dormant${costPhrase(f.becameDormant, f, "costing", "")}.")
        }
        if (f.released.count > 0) {
            val n = f.released.count
            // History's own framing: what the licences cost while idle, never a claim that it is
            // now saved. On an annual plan it is not, until renewal (CLAUDE.md Risk 1).
            add(
                "${plural(n, "licence")} ${if (n == 1) "was" else "were"} released from dormant seats" +
                    costPhrase(f.released, f, if (n == 1) "it cost" else "they cost", " while idle") + ".",
            )
        }
        // Set apart from the change above: these are the whole current totals, not new money.
        add("In total, as of this scan:")
        if (SavingsLabels.showsThisMonth(f.planType)) {
            add("${SavingsLabels.thisMonth(f.planType)}: ${money(f.realisableNowMinor, f, f.figureEstimated)}.")
        }
        if (SavingsLabels.showsAtRenewal(f.planType)) {
            add("${SavingsLabels.atRenewal(f.renewalDate, today)}: ${money(f.realisableAtRenewalMinor, f, f.figureEstimated)}.")
        }
        if (f.anyEstimated) {
            add(
                "* Estimated, in whole or in part, from Google's published list price, not a rate you declared. " +
                    SavingsLabels.listPriceNote(f.planType),
            )
        }
    }

    /** " — costing 40.80 EUR a month*, 1 licence not priced"; only the unpriced
     *  count when nothing is priced; "" when there is neither. */
    private fun costPhrase(a: DigestAmount, f: DigestFacts, lead: String, tail: String): String {
        val priced = a.monthlyMinor?.let {
            " — $lead ${MoneyText.grouped(it)} ${f.currency} a month${if (a.estimated) "*" else ""}$tail"
        } ?: ""
        val unpriced = if (a.unpricedCount > 0) {
            "${if (priced.isEmpty()) " (" else ", "}${plural(a.unpricedCount, "licence")} not priced${if (priced.isEmpty()) ")" else ""}"
        } else {
            ""
        }
        return priced + unpriced
    }

    /** A dash, never "0.00", when there is no figure (the dashboard's rule). */
    private fun money(minor: Long?, f: DigestFacts, estimated: Boolean): String =
        minor?.let { "${MoneyText.grouped(it)} ${f.currency}${if (estimated) "*" else ""}" } ?: "—"

    private fun plural(n: Int, noun: String) = "$n $noun${if (n == 1) "" else "s"}"

    private fun esc(text: String): String =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
