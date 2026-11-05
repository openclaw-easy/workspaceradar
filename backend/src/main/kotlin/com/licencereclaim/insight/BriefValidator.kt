package com.licencereclaim.insight

import com.licencereclaim.money.Currency
import com.licencereclaim.insight.TextChecks.matchesAny
import java.math.BigDecimal

/**
 * Checks model output against the facts it was given (AI insights spec §3.2). Any rejection
 * means the template is used instead. Bedrock can't enforce a schema for Opus 5, so this is the
 * whole guarantee.
 */
object BriefValidator {
    const val HEADLINE_MAX = 120
    const val TITLE_MAX = 80
    const val BODY_MAX = 280

    private val MONEY_KINDS = setOf(
        BriefActionKind.SUSPENDED_STILL_LICENSED, BriefActionKind.DORMANT_ENABLED,
        BriefActionKind.UNUSED_AI_ADDONS, BriefActionKind.NEVER_USED_LICENCES,
    )
    /** Kinds whose copy is expected to talk about the renewal date itself, so a written-out
     *  form of that date is allowed in their text (see [dateMentions]). Never
     *  ADMINS_WITHOUT_2SV, PRICE_MISSING or SCAN_INCOMPLETE -- a hallucinated count there must
     *  never be excused just because it happens to equal a date part. */
    private val DATE_AWARE_KINDS = setOf(BriefActionKind.AT_RISK_BEFORE_RENEWAL, BriefActionKind.DECLARE_PLAN)
    /** Kinds checked for a false "now" promise, only when savings are realisable at renewal
     *  only: the money kinds, plus AT_RISK_BEFORE_RENEWAL, whose projected cost is likewise
     *  only releasable at renewal. On a flexible plan none of them is checked. The headline is
     *  checked under the same condition, whatever the actions are. */
    private val NOW_CHECKED_KINDS = MONEY_KINDS + BriefActionKind.AT_RISK_BEFORE_RENEWAL

    fun validate(facts: BriefFacts, text: BriefText): RejectReason? {
        val known = facts.actions.associateBy { it.id }
        val ids = text.actions.map { it.id }
        if (ids.any { it !in known }) return RejectReason.UNKNOWN_ID
        if (ids.size != ids.toSet().size) return RejectReason.DUPLICATE_ID
        if (ids.toSet() != known.keys) return RejectReason.MISSING_ID
        if (text.headline.length > HEADLINE_MAX || text.actions.any { it.title.length > TITLE_MAX || it.body.length > BODY_MAX }) {
            return RejectReason.TOO_LONG
        }
        val all = listOf(text.headline) + text.actions.flatMap { listOf(it.title, it.body) }
        if (all.any { TextChecks.EMAIL.containsMatchIn(it) }) return RejectReason.EMAIL
        if (all.any { TextChecks.NUMBER_WORD.containsMatchIn(TextChecks.IGNORED.replace(it, " ")) }) return RejectReason.UNKNOWN_NUMBER
        if (all.any { TextChecks.promisesRenewalSaving(it) }) return RejectReason.RENEWAL_SAVING_NOT_CONDITIONAL

        // The headline may talk about any action's figures, plus the renewal date, whatever kind
        // of action put the date on the brief.
        val allowedAll = facts.actions.flatMap { figureValues(it) }.toSet()
        val moneyAll = facts.actions.flatMap { moneyValues(it) }.toSet()
        val dateMentions = TextChecks.dateMentions(facts.renewalDate)
        figures(dateMentions.replace(text.headline, " "), allowedAll, moneyAll, facts.currency)?.let { return it }
        if (facts.realisableAtRenewalOnly && TextChecks.NOW.containsMatchIn(text.headline)) return RejectReason.PROMISES_NOW
        for (a in text.actions) {
            val action = known.getValue(a.id)
            val written = a.title + ". " + a.body
            val checked = if (dateRelevant(facts, action)) dateMentions.replace(written, " ") else written
            figures(checked, figureValues(action), moneyValues(action), facts.currency)?.let { return it }
            if (!saysUnpriced(written, action)) return RejectReason.UNPRICED_NOT_SAID
            if (facts.realisableAtRenewalOnly && action.kind in NOW_CHECKED_KINDS && TextChecks.NOW.containsMatchIn(a.title + " " + a.body)) {
                return RejectReason.PROMISES_NOW
            }
        }
        return null
    }

    /**
     * Every number in [s] must be an allowed value, and must also play its part. Any currency but
     * the tenant's is rejected outright. A number written beside a currency marker is money, so it
     * must be one of the money figures -- not a count, not a part of the renewal date. And the
     * money figures are all monthly, so a sentence that holds one may not call it yearly.
     */
    private fun figures(s: String, allowed: Set<BigDecimal>, money: Set<BigDecimal>, currency: Currency): RejectReason? {
        val text = TextChecks.IGNORED.replace(s, " ")
        if (TextChecks.CURRENCY.findAll(text).any { TextChecks.currencyOf(it.value) != currency }) return RejectReason.WRONG_CURRENCY
        for (sentence in text.split(TextChecks.SENTENCE_END)) {
            val numbers = TextChecks.NUMBER.findAll(sentence).toList()
            if (!numbers.all { it.value matchesAny allowed }) return RejectReason.UNKNOWN_NUMBER
            val besideCurrency = numbers.filter {
                TextChecks.MARKER_BEFORE.containsMatchIn(sentence.substring(0, it.range.first)) ||
                    TextChecks.MARKER_AFTER.containsMatchIn(sentence.substring(it.range.last + 1))
            }
            if (!besideCurrency.all { it.value matchesAny money }) return RejectReason.UNKNOWN_NUMBER
            val hasAmount = besideCurrency.isNotEmpty() || numbers.any { it.value matchesAny money }
            if (hasAmount && TextChecks.PER_YEAR.containsMatchIn(sentence)) return RejectReason.NOT_MONTHLY
        }
        return null
    }

    /** A money figure that leaves unpriced seats out is only given with how many it leaves out. */
    private fun saysUnpriced(s: String, action: BriefAction): Boolean {
        if (action.unpricedSeats <= 0) return true
        val numbers = TextChecks.NUMBER.findAll(TextChecks.IGNORED.replace(s, " ")).map { it.value }.toList()
        val money = moneyValues(action)
        if (numbers.none { it matchesAny money }) return true
        return numbers.any { it matchesAny setOf(BigDecimal.valueOf(action.unpricedSeats.toLong())) }
    }

    private fun moneyValues(action: BriefAction): Set<BigDecimal> =
        action.figures.filter { it.unit == FigureUnit.MONEY_MONTHLY }.map { BigDecimal.valueOf(it.value, 2) }.toSet()

    private fun figureValues(action: BriefAction): Set<BigDecimal> = action.figures.map {
        if (it.unit == FigureUnit.MONEY_MONTHLY) BigDecimal.valueOf(it.value, 2) else BigDecimal.valueOf(it.value)
    }.toSet() + listOfNotNull(action.unpricedSeats.takeIf { it > 0 }?.let { BigDecimal.valueOf(it.toLong()) })

    /** Whether the renewal date belongs in this action's text: the kinds that talk about the
     *  date itself (see [DATE_AWARE_KINDS]) and, once savings are gated to renewal, the money
     *  kinds, since only then does the date belong in their story. */
    private fun dateRelevant(facts: BriefFacts, action: BriefAction): Boolean =
        action.kind in DATE_AWARE_KINDS || (action.kind in MONEY_KINDS && facts.realisableAtRenewalOnly)
}
