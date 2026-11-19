package com.licencereclaim.agent

import com.licencereclaim.insight.RejectReason
import com.licencereclaim.insight.TextChecks
import com.licencereclaim.insight.TextChecks.matchesAny
import java.math.BigDecimal

/**
 * Checks model-written briefing text against its facts (spec §3.1, §7). Any rejection means the
 * template goes out. Pure. Amounts are compared in major units, built from the facts' integer
 * amounts with [BigDecimal.valueOf] and a scale of two, never through floating point.
 */
object BriefingValidator {
    const val HEADLINE_MAX = 120
    const val LEAD_MAX = 320

    /**
     * Judges [t] against [facts]' stable subset ([BriefingFacts.stable]), the only facts the model
     * sees: its leads are NUMBER, CHANGES and WATCH only, and a PROPOSE lead is rejected.
     */
    fun validate(facts: BriefingFacts, t: BriefingText): RejectReason? {
        val f = facts.stable()
        if (BriefingPart.PROPOSE in t.leads) return RejectReason.UNKNOWN_ID
        val parts = f.parts().toSet()
        if (t.leads.keys != parts) return if (t.leads.keys.any { it !in parts }) RejectReason.UNKNOWN_ID else RejectReason.MISSING_ID
        if (t.headline.length > HEADLINE_MAX || t.leads.values.any { it.length > LEAD_MAX }) return RejectReason.TOO_LONG
        val raw = listOf(t.headline) + t.leads.values
        if (raw.any { it.isBlank() || TextChecks.hasLineBreak(it) }) return RejectReason.BLANK_OR_BROKEN
        if (raw.any { TextChecks.hasEmail(it) }) return RejectReason.EMAIL
        if (f.partlyJudged && raw.any { TextChecks.saysAllClear(it) }) return RejectReason.CLAIMS_ALL_CLEAR
        // The domain is the admin's own name for their account, not a figure: "acme24.com" or "ten.example" must pass.
        val domain = Regex(Regex.escape(f.primaryDomain), RegexOption.IGNORE_CASE)
        val all = raw.map { domain.replace(it, " ") }
        if (all.any { TextChecks.hasNumberWord(it) }) return RejectReason.UNKNOWN_NUMBER
        if (all.any { TextChecks.foreignCurrency(it, f.currency) }) return RejectReason.WRONG_CURRENCY
        val (counts, amounts) = allowedNumbers(f)
        val allowed = counts + amounts
        // The dates the briefing may speak of: the renewal, and the scans it compares.
        // One pass, so a full date is blanked whole before a bare year inside it can be taken alone.
        val dates = Regex(listOf(f.renewalDate, f.scanOn, f.previousScanOn).joinToString("|") { TextChecks.dateMentions(it).pattern }, RegexOption.IGNORE_CASE)
        for (s in all) {
            val checked = dates.replace(s, " ")
            if (!TextChecks.NUMBER.findAll(TextChecks.stripIgnored(checked)).all { it.value matchesAny allowed }) return RejectReason.UNKNOWN_NUMBER
            if (!besideCurrencyAreAmounts(TextChecks.stripIgnored(checked), amounts)) return RejectReason.UNKNOWN_NUMBER
            if (TextChecks.saysPerYear(s) || TextChecks.saysOtherPeriod(s)) return RejectReason.NOT_MONTHLY
            if (f.realisableAtRenewalOnly && TextChecks.promisesNow(s)) return RejectReason.PROMISES_NOW
            if (TextChecks.promisesRenewalSaving(s)) return RejectReason.RENEWAL_SAVING_NOT_CONDITIONAL
        }
        if (f.idle.unpricedCount > 0) {
            val lead = t.leads[BriefingPart.NUMBER] ?: return RejectReason.UNPRICED_NOT_SAID
            val unpriced = setOf(BigDecimal.valueOf(f.idle.unpricedCount.toLong()))
            val checked = dates.replace(domain.replace(lead, " "), " ")
            if (TextChecks.NUMBER.findAll(TextChecks.stripIgnored(checked)).none { it.value matchesAny unpriced }) return RejectReason.UNPRICED_NOT_SAID
        }
        return null
    }

    /** Every count, amount, day count and threshold the facts hold: nothing else may be written as a figure. */
    private fun allowedNumbers(f: BriefingFacts): Pair<Set<BigDecimal>, Set<BigDecimal>> {
        val counts = mutableListOf<Long>()
        val amounts = mutableListOf<Long?>()
        fun add(a: BriefingAmount) { counts += a.count.toLong(); counts += a.unpricedCount.toLong(); amounts += a.monthlyMinor }
        add(f.idle)
        add(f.changes.becameDormant); add(f.changes.released); add(f.watch.atRiskBeforeRenewal)
        counts += listOf(
            f.idleIgnored, f.thresholdDays, f.proposals.size, f.openProposalCount, f.changes.returnedToActivity, f.changes.newUsers,
            f.changes.usersGone, f.changes.newAdminRoles, f.changes.newOutsideForwarding, f.changes.nowCountedActive,
            f.watch.neverUsedInGrace, f.watch.neverUsedNeverSignedIn, f.watch.withoutTwoSv, f.watch.adminRoles,
            f.unknownSeats, f.degradedSeats, f.idleSuspended, f.idle.count - f.idleSuspended,
        ).map { it.toLong() }
        f.watch.daysToRenewal?.let { counts += it }
        f.proposals.forEach { p -> amounts += p.monthlyMinor; p.daysInactive?.let { counts += it.toLong() } }
        amounts += f.realisableNowMinor
        amounts += f.realisableAtRenewalMinor
        return counts.map { BigDecimal.valueOf(it) }.toSet() to amounts.filterNotNull().map { BigDecimal.valueOf(it, 2) }.toSet()
    }

    /** A number written beside a currency marker is an amount: a count such as the threshold may not pass as "90 EUR". */
    private fun besideCurrencyAreAmounts(s: String, amounts: Set<BigDecimal>): Boolean {
        for (sentence in s.split(TextChecks.SENTENCE_END)) {
            for (n in TextChecks.NUMBER.findAll(sentence)) {
                val beside = TextChecks.MARKER_BEFORE.containsMatchIn(sentence.substring(0, n.range.first)) ||
                    TextChecks.MARKER_AFTER.containsMatchIn(sentence.substring(n.range.last + 1))
                if (beside && !(n.value matchesAny amounts)) return false
            }
        }
        return true
    }
}
