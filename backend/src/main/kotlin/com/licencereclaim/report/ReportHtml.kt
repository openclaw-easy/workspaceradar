package com.licencereclaim.report

import com.licencereclaim.history.BankedRealisation
import com.licencereclaim.money.Money
import com.licencereclaim.money.MoneyText
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.PlanType
import com.licencereclaim.savings.SavingsLabels
import com.licencereclaim.savings.UnassignedRealisation
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The savings report as XHTML, for [PdfRenderer]. A pure function of [ReportFacts].
 *
 * The wording is the dashboard's own (`Reconciliation.tsx`, `lib/copy.ts`): a forwarded
 * document must say exactly what the screen says, with every qualifier the screen shows. It
 * is read by someone who never saw the screen, so a figure that loses its qualifier here
 * overstates the saving to the person deciding on it (CLAUDE.md Risk 1, Rules 3 and 9).
 *
 * The CSS deliberately contains no `*`: that character is the estimate mark, and the tests
 * check that it appears only where a list price feeds a figure.
 */
object ReportHtml {

    private val longDate = SavingsLabels.longDate
    private val dateTime = DateTimeFormatter.ofPattern("d MMMM yyyy, HH:mm 'UTC'", Locale.UK)

    /** The same limit the dashboard states (`ACTIVITY_COVERAGE_NOTE` in `lib/copy.ts`). */
    private const val ACTIVITY_COVERAGE_NOTE =
        "Activity is read from sign-ins, Gmail, mail apps such as Outlook (IMAP/POP), Drive and Chat. Google's usage report has no Calendar or Meet " +
            "activity, so someone who only joins meetings can look inactive — check before removing their licence."

    /** The WorkspaceRadar mark, inlined so the PDF needs nothing outside itself (resources/report/logo.png). */
    private val LOGO_DATA_URI: String by lazy {
        val bytes = ReportHtml::class.java.getResourceAsStream("/report/logo.png")!!.use { it.readBytes() }
        "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(bytes)
    }

    fun render(facts: ReportFacts): String {
        val s = facts.summary
        val declared = s.byProvenance[PriceProvenance.ADMIN_DECLARED]
        val listPrice = s.byProvenance[PriceProvenance.LIST_PRICE_ESTIMATE]
        val estimated = listPrice != null && listPrice.minorUnits > 0
        val dormantTotal = listOfNotNull(declared, listPrice).reduceOrNull(Money::plus)
        val totalSeats = s.dormantSeatCount + s.activeSeatCount + s.unknownSeatCount

        val rows = buildString {
            row("Monthly licence spend", facts.committedMonthly, mark = false, kind = "base")
            if (facts.unpricedSeatCount > 0) note(unpricedSpendNote(facts.unpricedSeatCount))
            row("Dormant seats (${s.dormantSeatCount} of $totalSeats)", dormantTotal, estimated && dormantTotal != null, "base rule")
            if (declared != null) row("from rates you declared", declared, mark = false, kind = "sub")
            if (listPrice != null) row("from list prices", listPrice, mark = true, kind = "sub")
            if (s.suspendedDormantSeatCount > 0) {
                val n = s.suspendedDormantSeatCount
                note("$n of these ${if (n == 1) "is a suspended seat" else "are suspended seats"}, which can still hold a licence")
            }
            if (s.unknownSeatCount > 0) {
                note("${plural(s.unknownSeatCount, "seat")} we could not judge, counted as neither dormant nor active")
            }
            if (s.unpricedDormantSeatCount > 0) note("${plural(s.unpricedDormantSeatCount, "seat")} we could not fully price")
            if (SavingsLabels.showsThisMonth(s.planType)) {
                row(SavingsLabels.thisMonth(s.planType), s.realisableNow, estimated && s.realisableNow != null, "total rule")
            }
            if (SavingsLabels.showsAtRenewal(s.planType)) {
                val kind = if (s.planType == PlanType.UNKNOWN) "total" else "total rule"
                row(SavingsLabels.atRenewal(s.renewalDate, facts.generatedOn), s.realisableAtRenewal, estimated && s.realisableAtRenewal != null, kind)
            }
        }

        val notes = buildString {
            bankedLine(facts)?.let { para("banked", it) }
            unassignedLine(facts)?.let { para("note", it) }
            editionLine(facts)?.let { para("note", it) }
            mailboxLine(facts)?.let { para("note", it) }
            if (facts.lastLoginMisleadingCount > 0) para("note", lastLoginNote(facts.lastLoginMisleadingCount))
            if (facts.status == ScanStatus.PARTIAL) para("note warn", degradedNote(facts.degradedVerdictCount))
            if (estimated) {
                para(
                    "fine",
                    "* Estimated, in whole or in part, from Google's published list price, not a rate you declared. " +
                        SavingsLabels.listPriceNote(s.planType),
                )
            }
        }

        val measured = listOfNotNull(
            facts.snapshotDate?.let { "Measured ${it.format(longDate)}" },
            facts.pricedAt?.let { "priced ${it.atOffset(ZoneOffset.UTC).format(dateTime)}" },
        ).joinToString(", ")

        return """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" lang="en-GB">
<head>
<meta charset="UTF-8" />
<title>Licence savings report — ${esc(facts.primaryDomain)}</title>
<style>
${css(facts)}
</style>
</head>
<body>
<p class="brand"><img src="$LOGO_DATA_URI" width="22" height="22" alt="" /> WorkspaceRadar</p>
<h1>Licence savings report</h1>
<p class="meta">${esc(facts.primaryDomain)} · generated ${facts.generatedOn.format(longDate)}</p>

<table class="recon">
<thead><tr><th></th><th class="num">${s.currency}</th></tr></thead>
<tbody>
$rows</tbody>
</table>
$notes
<h2>How this was measured</h2>
<p>A seat counts as dormant when Google's own per-user usage reports show no activity for ${facts.thresholdDays} days. $ACTIVITY_COVERAGE_NOTE</p>
<p>Each licence is priced by its own product: at the rate you declared where you gave one, otherwise at Google's published list price. ${esc(measured)}.</p>

<h2>What this report does not do</h2>
<p>This report changed nothing. Removing a licence is done by an administrator, in the Google Admin console.</p>

<h2 class="break">Dormant seats</h2>
${seatTable(facts)}
</body>
</html>
"""
    }

    private fun css(facts: ReportFacts): String {
        val footer = "Scan ${facts.jobId} · ${facts.status}" +
            (facts.snapshotDate?.let { " · measured ${it.format(longDate)}" } ?: "")
        return """
@page { size: A4; margin: 18mm 16mm 20mm 16mm;
  @bottom-left { content: "$footer"; font-family: 'IBM Plex Sans'; font-size: 7.5pt; color: #666; }
  @bottom-right { content: "page " counter(page) " of " counter(pages); font-family: 'IBM Plex Sans'; font-size: 7.5pt; color: #666; } }
body { font-family: 'IBM Plex Sans'; font-size: 9.5pt; color: #1a1a1a; line-height: 1.4; }
h1 { font-size: 18pt; font-weight: 600; margin: 0 0 2pt 0; }
p.brand { font-weight: 600; color: #4F46E5; margin: 0 0 8pt 0; }
p.brand img { vertical-align: middle; }
h2 { font-size: 11pt; font-weight: 600; margin: 14pt 0 4pt 0; }
h2.break { page-break-before: always; }
p { margin: 0 0 6pt 0; }
p.meta { color: #555; margin-bottom: 12pt; }
p.note { border-left: 2pt solid #ccc; padding-left: 6pt; }
p.warn { border-left-color: #c77700; }
p.fine { font-size: 8pt; color: #555; }
p.banked { border-left: 2pt solid #2e7d32; padding-left: 6pt; }
table { border-collapse: collapse; width: 100%; }
.recon td, .recon th { padding: 3pt 0; }
.recon th { text-align: left; color: #555; font-weight: 600; }
.num { text-align: right; white-space: nowrap; }
tr.rule td { border-top: 0.6pt solid #999; }
tr.sub td.label, tr.note td.label { padding-left: 14pt; color: #444; }
tr.total td { font-weight: 600; font-size: 11pt; }
.seats { font-size: 8pt; }
.seats th { text-align: left; border-bottom: 0.6pt solid #999; padding: 3pt 4pt 3pt 0; font-weight: 600; }
.seats td { border-bottom: 0.3pt solid #ddd; padding: 3pt 4pt 3pt 0; vertical-align: top; }
.seats tr { page-break-inside: avoid; }
thead { display: table-header-group; }
"""
    }

    private fun seatTable(facts: ReportFacts): String {
        if (facts.seats.isEmpty()) return "<p>No seat was dormant in this scan.</p>"
        val body = facts.seats.joinToString("\n") { seat ->
            val email = esc(seat.primaryEmail) + if (seat.suspended) " (suspended)" else ""
            val inactive = when {
                seat.neverUsed -> "never used"
                seat.daysInactive != null -> "${seat.daysInactive} days"
                // The seat table shows a dash here; a reader outside the app needs the words.
                else -> "none recorded"
            }
            "<tr><td>$email</td><td>${esc(seat.orgUnitPath)}</td><td>$inactive</td>" +
                "<td>${esc(seat.licenceNames.joinToString(", "))}</td>" +
                "<td class=\"num\">${seat.monthlyCost?.let(::amount) ?: "—"}</td><td>${basis(seat)}</td></tr>"
        }
        return """<table class="seats">
<thead><tr><th>Account</th><th>Org unit</th><th>Inactive</th><th>Licences</th><th class="num">${facts.summary.currency} / month</th><th>Basis</th></tr></thead>
<tbody>
$body
</tbody>
</table>"""
    }

    private fun basis(seat: ReportSeat): String {
        val priced = when (seat.provenance) {
            PriceProvenance.ADMIN_DECLARED -> "declared"
            PriceProvenance.LIST_PRICE_ESTIMATE -> "list price*"
            PriceProvenance.UNPRICED, null -> return "not priced"
        }
        if (seat.unpricedSkuCount == 0) return priced
        return "$priced, ${seat.unpricedSkuCount} ${if (seat.unpricedSkuCount == 1) "licence" else "licences"} not priced"
    }

    private fun StringBuilder.row(label: String, money: Money?, mark: Boolean, kind: String) {
        val value = money?.let { amount(it) + if (mark) "*" else "" } ?: "—"
        append("<tr class=\"$kind\"><td class=\"label\">${esc(label)}</td><td class=\"num\">$value</td></tr>\n")
    }

    private fun StringBuilder.note(label: String) {
        append("<tr class=\"note\"><td class=\"label\">${esc(label)}</td><td class=\"num\">—</td></tr>\n")
    }

    private fun StringBuilder.para(cls: String, text: String) {
        append("<p class=\"$cls\">${esc(text)}</p>\n")
    }

    /** "4,180.00": the currency is stated once, in the column header. */
    private fun amount(money: Money): String = MoneyText.grouped(money.minorUnits)

    /**
     * "Saved since …", the dashboard's banked-savings card in one sentence. Claims money saved only
     * where the plan lets the release lower the bill (history/BankedSavingsCalculator.kt).
     */
    private fun bankedLine(facts: ReportFacts): String? {
        val b = facts.banked?.takeIf { it.count > 0 } ?: return null
        val cur = facts.summary.currency
        val since = facts.bankedSince?.let { "Saved since ${it.format(longDate)}" } ?: "Saved so far"
        val head = "$since: ${plural(b.count, "licence")} released"
        val monthly = b.monthlyMinor ?: return "$head; we could not price ${if (b.count == 1) "it" else "them"}."
        val worth = "worth ${amount(Money(monthly, cur))} $cur a month"
        val soFar = b.accruedMinor?.takeIf { it > 0 }
            ?.let { "; about ${amount(Money(it, cur))} $cur so far (estimated by day)" } ?: ""
        val tail = when (b.realisation) {
            BankedRealisation.NOW -> worth
            BankedRealisation.AT_RENEWAL -> (b.nextEffectiveOn?.let { "$worth from your renewal on ${it.format(longDate)}" } ?: "$worth from your renewal") + SavingsLabels.IF_FEWER
            BankedRealisation.DEPENDS_ON_PLAN -> "$worth once your plan lets the seats go"
        }
        val unpriced = if (b.unpricedCount > 0) " (${plural(b.unpricedCount, "licence")} not priced)" else ""
        return "$head$unpriced, $tail$soFar."
    }

    /** Shared role inboxes on paid seats in one sentence (feature 16): a suggestion, never a verdict. */
    private fun mailboxLine(facts: ReportFacts): String? {
        val m = facts.sharedMailboxes?.takeIf { it.candidates.isNotEmpty() } ?: return null
        val cur = facts.summary.currency
        val n = m.candidates.size
        val names = m.candidates.take(5).joinToString(", ") { it.primaryEmail } + if (n > 5) " and ${n - 5} more" else ""
        val worth = m.monthlyMinor?.let { " would save ${amount(Money(it, cur))} $cur a month" } ?: " would free their licences"
        val whenText = when (m.realisation) {
            com.licencereclaim.history.BankedRealisation.NOW -> ""
            com.licencereclaim.history.BankedRealisation.AT_RENEWAL -> " from your renewal" + SavingsLabels.IF_FEWER
            com.licencereclaim.history.BankedRealisation.DEPENDS_ON_PLAN -> " (on an annual plan, from renewal" + SavingsLabels.IF_FEWER + ")"
        }
        return "Shared mailboxes: ${plural(n, "active seat")} ${if (n == 1) "looks" else "look"} like a shared role inbox ($names): " +
            "it receives mail but nobody creates files or chats from it. Turning ${if (n == 1) "it" else "them"} into a free Google Group " +
            "with a Collaborative Inbox, or an alias on someone's account,$worth$whenText. Check who reads ${if (n == 1) "it" else "them"} first."
    }

    /** A whole-domain edition change in one sentence, with what to check first (feature 15). */
    private fun editionLine(facts: ReportFacts): String? {
        val f = facts.editionFit?.takeIf { it.state == com.licencereclaim.savings.EditionFitState.RECOMMENDED } ?: return null
        val name = mapOf("STARTER" to "Business Starter", "STANDARD" to "Business Standard", "PLUS" to "Business Plus")
        val current = name[f.current?.name] ?: return null
        val target = name[f.target?.name] ?: return null
        val cur = facts.summary.currency
        val worth = f.monthlySavingMinor?.let { " would save ${amount(Money(it, cur))} $cur a month" } ?: " may be cheaper"
        val whenText = when (f.realisation) {
            com.licencereclaim.history.BankedRealisation.NOW -> ""
            // An edition move keeps every seat, so "fewer licences" would be false: the condition is choosing it.
            com.licencereclaim.history.BankedRealisation.AT_RENEWAL -> " at your renewal" + onRenewalDate(facts) + ", if you choose that edition when you renew"
            com.licencereclaim.history.BankedRealisation.DEPENDS_ON_PLAN -> " (on an annual plan, from renewal, if you choose that edition when you renew)"
        }
        val check = if (f.caveats.any { it.name == "NO_MEET_RECORDING" }) " Check first that nobody records Meet calls or runs meetings of more than 100 people."
            else if (f.caveats.any { it.name == "MEETINGS_OVER_150" }) " Check first that no meeting has more than 150 people."
            else ""
        // The saving leaves out seats the dormant and shared-mailbox lines already count in full.
        val counted = f.seats - f.keptSeats
        val kept = if (f.monthlySavingMinor != null && counted > 0) {
            " That is over the ${plural(f.keptSeats, "seat")} left once the $counted counted above " +
                "${if (counted == 1) "is" else "are"} released, so it adds to those figures without counting a seat twice."
        } else {
            ""
        }
        return "Edition: all ${plural(f.seats, "seat")} are on $current, and the domain's storage fits $target. " +
            "Moving the whole domain$worth$whenText.$kept$check"
    }

    /** Paid-but-unassigned seats in one sentence, honest about the plan (feature 13). */
    private fun unassignedLine(facts: ReportFacts): String? {
        val u = facts.unassigned?.takeIf { it.unassignedSeats > 0 } ?: return null
        val cur = facts.summary.currency
        val seats = plural(u.unassignedSeats, "seat")
        if (u.realisation == UnassignedRealisation.NOT_BILLED) {
            return "Paid but unassigned: $seats ${if (u.unassignedSeats == 1) "is" else "are"} assigned to no one. " +
                "On the Flexible plan Google bills per user, so they cost nothing."
        }
        val head = "Paid but unassigned: $seats you pay for ${if (u.unassignedSeats == 1) "is" else "are"} assigned to no one"
        val monthly = u.monthlyMinor ?: return "$head; we could not price them."
        val worth = "worth ${amount(Money(monthly, cur))} $cur a month"
        return when (u.realisation) {
            UnassignedRealisation.AT_RENEWAL -> "$head, $worth if you drop ${if (u.unassignedSeats == 1) "it" else "them"} at your renewal" + onRenewalDate(facts) + "."
            else -> "$head, $worth if you're on an annual plan."
        }
    }

    /** " on {date}" for a renewal still ahead; a date already passed is called out, as the
     *  savings table's row does ([SavingsLabels.atRenewal]), never printed as upcoming. */
    private fun onRenewalDate(facts: ReportFacts): String {
        val date = facts.summary.renewalDate ?: return ""
        return if (date.isBefore(facts.generatedOn)) {
            " (the date you gave, ${date.format(longDate)}, has passed — add the next one in Settings)"
        } else {
            " on ${date.format(longDate)}"
        }
    }

    private fun plural(n: Int, noun: String) = "$n $noun${if (n == 1) "" else "s"}"

    /** Same words as the dashboard's reconciliation row (`Reconciliation.tsx`). */
    private fun unpricedSpendNote(n: Int) =
        "not including ${plural(n, "seat")} with a licence we could not price"

    /** `lastLoginMisleadingNote` in `lib/copy.ts`. */
    private fun lastLoginNote(count: Int): String {
        val seats = if (count == 1) "1 seat is" else "$count seats are"
        val have = if (count == 1) "has" else "have"
        val them = if (count == 1) "it" else "them"
        return "$seats in use but $have not signed in recently — a tool that judged by last sign-in " +
            "alone would have told you to reclaim $them."
    }

    /** `degradedEvidenceNote` in `lib/copy.ts`. */
    private fun degradedNote(count: Int): String =
        if (count == 0) {
            "Some usage reports were missing or incomplete, but no seat's verdict depended on them."
        } else {
            "Some usage reports were missing or incomplete, so ${plural(count, "seat")} ${if (count == 1) "is" else "are"} judged on incomplete evidence."
        }

    private fun esc(text: String): String = buildString(text.length) {
        text.forEach { c ->
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(c)
            }
        }
    }
}
