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

        val allowedAll = facts.actions.flatMap { allowed(facts, it) }.toSet()
        if (!numbersIn(text.headline).all { it matchesAny allowedAll }) return RejectReason.UNKNOWN_NUMBER
        for (a in text.actions) {
            val action = known.getValue(a.id)
            val allowed = allowed(facts, action)
            if (!numbersIn(a.title + " " + a.body).all { it matchesAny allowed }) return RejectReason.UNKNOWN_NUMBER
            if (facts.realisableAtRenewalOnly && action.kind in MONEY_KINDS && NOW.containsMatchIn(a.title + " " + a.body)) {
                return RejectReason.PROMISES_NOW
            }
        }
        return null
    }

    private fun allowed(facts: BriefFacts, action: BriefAction): Set<BigDecimal> {
        val values = action.figures.map {
            if (it.unit == FigureUnit.MONEY_MONTHLY) BigDecimal.valueOf(it.value, 2) else BigDecimal.valueOf(it.value)
        }
        val dates = listOfNotNull(facts.renewalDate).flatMap {
            listOf(it.dayOfMonth, it.monthValue, it.year).map { n -> BigDecimal.valueOf(n.toLong()) }
        }
        return (values + dates).toSet()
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
