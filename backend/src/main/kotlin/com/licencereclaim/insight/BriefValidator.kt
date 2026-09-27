package com.licencereclaim.insight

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

    private val NUMBER = Regex("\\d+(?:[.,\\u00A0 ]\\d+)*")
    private val EMAIL = Regex("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")
    private val NOW = Regex("\\b(now|this month|immediately|today)\\b", RegexOption.IGNORE_CASE)
    /** Phrases whose digits are not figures. */
    private val IGNORED = Regex("2-step|2sv|two-step", RegexOption.IGNORE_CASE)
    private val MONEY_KINDS = setOf(
        BriefActionKind.SUSPENDED_STILL_LICENSED, BriefActionKind.DORMANT_ENABLED,
        BriefActionKind.UNUSED_AI_ADDONS, BriefActionKind.NEVER_USED_LICENCES,
    )
    /** Kinds whose copy is expected to talk about the renewal date itself, so the date's
     *  day/month/year may double as a written-out number for that action. Never
     *  ADMINS_WITHOUT_2SV, PRICE_MISSING or SCAN_INCOMPLETE -- a hallucinated count there must
     *  never be excused just because it happens to equal a date part. */
    private val DATE_AWARE_KINDS = setOf(BriefActionKind.AT_RISK_BEFORE_RENEWAL, BriefActionKind.DECLARE_PLAN)
    /** Kinds checked for a false "now" promise. The money kinds only promise something
     *  realisable at all once savings aren't renewal-gated; AT_RISK_BEFORE_RENEWAL is a
     *  projection that can never be true "now" regardless of plan, so it is checked here too. */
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
        if (all.any { EMAIL.containsMatchIn(it) }) return RejectReason.EMAIL

        // The headline may talk about any action's figures, plus the renewal date, whatever kind
        // of action put the date on the brief.
        val allowedAll = facts.actions.flatMap { figureValues(it) }.toSet() + dateParts(facts)
        if (!numbersIn(text.headline).all { it matchesAny allowedAll }) return RejectReason.UNKNOWN_NUMBER
        for (a in text.actions) {
            val action = known.getValue(a.id)
            val allowed = allowedFor(facts, action)
            if (!numbersIn(a.title + " " + a.body).all { it matchesAny allowed }) return RejectReason.UNKNOWN_NUMBER
            if (facts.realisableAtRenewalOnly && action.kind in NOW_CHECKED_KINDS && NOW.containsMatchIn(a.title + " " + a.body)) {
                return RejectReason.PROMISES_NOW
            }
        }
        return null
    }

    private fun figureValues(action: BriefAction): Set<BigDecimal> = action.figures.map {
        if (it.unit == FigureUnit.MONEY_MONTHLY) BigDecimal.valueOf(it.value, 2) else BigDecimal.valueOf(it.value)
    }.toSet()

    private fun dateParts(facts: BriefFacts): Set<BigDecimal> = listOfNotNull(facts.renewalDate).flatMap {
        listOf(it.dayOfMonth, it.monthValue, it.year).map { n -> BigDecimal.valueOf(n.toLong()) }
    }.toSet()

    /** A single action's allowed numbers: its own figures, plus the renewal date only for the
     *  kinds where that date is relevant to what the copy says (see [DATE_AWARE_KINDS]) -- and,
     *  for a money kind, only once savings are gated to renewal, since only then does the date
     *  belong in that action's story. */
    private fun allowedFor(facts: BriefFacts, action: BriefAction): Set<BigDecimal> {
        val dateRelevant = action.kind in DATE_AWARE_KINDS ||
            (action.kind in MONEY_KINDS && facts.realisableAtRenewalOnly)
        return figureValues(action) + if (dateRelevant) dateParts(facts) else emptySet()
    }

    private fun numbersIn(s: String): List<String> = NUMBER.findAll(IGNORED.replace(s, " ")).map { it.value }.toList()

    /** A token matches if any reasonable reading of its separators gives an allowed value. */
    private infix fun String.matchesAny(allowed: Set<BigDecimal>): Boolean {
        val compact = replace(" ", "").replace(" ", "")
        val readings = listOfNotNull(
            compact.replace(",", "").toBigDecimalOrNull(),                  // 1,200.00
            compact.replace(".", "").replace(",", ".").toBigDecimalOrNull(), // 1.200,00
        )
        return readings.any { r -> allowed.any { it.compareTo(r) == 0 } }
    }
}
