package com.licencereclaim.insight

import com.licencereclaim.money.Currency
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
    /** Any wording that puts a saving before the renewal: "now", "right away", "on your next bill" ... */
    private val NOW = Regex(
        "\\b(now|today|tonight|tomorrow|this (week|month)|next (week|month)|immediate(ly)?|instant(ly)?|" +
            "right away|straight ?away|at once|asap|next (invoice|bill|billing (cycle|period)))\\b",
        RegexOption.IGNORE_CASE,
    )
    /** A per-year period. Every money figure in the facts is monthly, so none may be put beside one. */
    private val PER_YEAR = Regex(
        "\\b(a|per|each|every) (year|yr)\\b|/ ?(year|yr)\\b|\\b(annually|yearly|per annum)\\b|" +
            "\\bannual(ised|ized)? (saving|cost|spend|total|amount)s?\\b",
        RegexOption.IGNORE_CASE,
    )
    /** A currency symbol, ISO code or name. Only the tenant's own may appear: we never convert. */
    private const val MARKER =
        "(?:€|\\$|£|¥|₹|\\b(?:EUR|USD|GBP|CHF|JPY|AUD|CAD|NZD|SEK|NOK|DKK|PLN|CZK|HUF|INR|CNY|euros?|dollars?|pounds?)\\b)"
    private val CURRENCY = Regex(MARKER, RegexOption.IGNORE_CASE)
    private val MARKER_BEFORE = Regex("$MARKER[ \\u00A0]?$", RegexOption.IGNORE_CASE)
    private val MARKER_AFTER = Regex("^[ \\u00A0]?$MARKER", RegexOption.IGNORE_CASE)
    /** A sentence end: the punctuation must be followed by a space, so "1,200.00" is not split. */
    private val SENTENCE_END = Regex("(?<=[.!?;])\\s+")
    /** Phrases whose digits are not figures. */
    private val IGNORED = Regex("2-step|2sv|two-step", RegexOption.IGNORE_CASE)
    /** A figure written as a word can't be checked against the facts, so any number word is
     *  rejected outright (after [IGNORED] is stripped, so "two-step verification" still passes).
     *  A rejection only means the template is used instead. */
    private val NUMBER_WORD = Regex(
        "\\b(zero|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|" +
            "sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety|" +
            "hundreds?|thousands?|millions?|dozens?|half|double|twice|triple|percent)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val MONEY_KINDS = setOf(
        BriefActionKind.SUSPENDED_STILL_LICENSED, BriefActionKind.DORMANT_ENABLED,
        BriefActionKind.UNUSED_AI_ADDONS, BriefActionKind.NEVER_USED_LICENCES,
    )
    /** Kinds whose copy is expected to talk about the renewal date itself, so a written-out
     *  form of that date is allowed in their text (see [dateMentions]). Never
     *  ADMINS_WITHOUT_2SV, PRICE_MISSING or SCAN_INCOMPLETE -- a hallucinated count there must
     *  never be excused just because it happens to equal a date part. */
    private val DATE_AWARE_KINDS = setOf(BriefActionKind.AT_RISK_BEFORE_RENEWAL, BriefActionKind.DECLARE_PLAN)
    private val MONTH_NAMES = listOf(
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December",
    )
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
        if (all.any { EMAIL.containsMatchIn(it) }) return RejectReason.EMAIL
        if (all.any { NUMBER_WORD.containsMatchIn(IGNORED.replace(it, " ")) }) return RejectReason.UNKNOWN_NUMBER

        // The headline may talk about any action's figures, plus the renewal date, whatever kind
        // of action put the date on the brief.
        val allowedAll = facts.actions.flatMap { figureValues(it) }.toSet()
        val moneyAll = facts.actions.flatMap { moneyValues(it) }.toSet()
        val dateMentions = dateMentions(facts)
        figures(dateMentions.replace(text.headline, " "), allowedAll, moneyAll, facts.currency)?.let { return it }
        if (facts.realisableAtRenewalOnly && NOW.containsMatchIn(text.headline)) return RejectReason.PROMISES_NOW
        for (a in text.actions) {
            val action = known.getValue(a.id)
            val written = a.title + ". " + a.body
            val checked = if (dateRelevant(facts, action)) dateMentions.replace(written, " ") else written
            figures(checked, figureValues(action), moneyValues(action), facts.currency)?.let { return it }
            if (!saysUnpriced(written, action)) return RejectReason.UNPRICED_NOT_SAID
            if (facts.realisableAtRenewalOnly && action.kind in NOW_CHECKED_KINDS && NOW.containsMatchIn(a.title + " " + a.body)) {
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
        val text = IGNORED.replace(s, " ")
        if (CURRENCY.findAll(text).any { currencyOf(it.value) != currency }) return RejectReason.WRONG_CURRENCY
        for (sentence in text.split(SENTENCE_END)) {
            val numbers = NUMBER.findAll(sentence).toList()
            if (!numbers.all { it.value matchesAny allowed }) return RejectReason.UNKNOWN_NUMBER
            val besideCurrency = numbers.filter {
                MARKER_BEFORE.containsMatchIn(sentence.substring(0, it.range.first)) ||
                    MARKER_AFTER.containsMatchIn(sentence.substring(it.range.last + 1))
            }
            if (!besideCurrency.all { it.value matchesAny money }) return RejectReason.UNKNOWN_NUMBER
            val hasAmount = besideCurrency.isNotEmpty() || numbers.any { it.value matchesAny money }
            if (hasAmount && PER_YEAR.containsMatchIn(sentence)) return RejectReason.NOT_MONTHLY
        }
        return null
    }

    /** A money figure that leaves unpriced seats out is only given with how many it leaves out. */
    private fun saysUnpriced(s: String, action: BriefAction): Boolean {
        if (action.unpricedSeats <= 0) return true
        val numbers = NUMBER.findAll(IGNORED.replace(s, " ")).map { it.value }.toList()
        val money = moneyValues(action)
        if (numbers.none { it matchesAny money }) return true
        return numbers.any { it matchesAny setOf(BigDecimal.valueOf(action.unpricedSeats.toLong())) }
    }

    private fun currencyOf(marker: String): Currency? = when (marker.lowercase()) {
        "€", "eur", "euro", "euros" -> Currency.EUR
        "$", "usd", "dollar", "dollars" -> Currency.USD
        "£", "gbp", "pound", "pounds" -> Currency.GBP
        else -> null
    }

    private fun moneyValues(action: BriefAction): Set<BigDecimal> =
        action.figures.filter { it.unit == FigureUnit.MONEY_MONTHLY }.map { BigDecimal.valueOf(it.value, 2) }.toSet()

    private fun figureValues(action: BriefAction): Set<BigDecimal> = action.figures.map {
        if (it.unit == FigureUnit.MONEY_MONTHLY) BigDecimal.valueOf(it.value, 2) else BigDecimal.valueOf(it.value)
    }.toSet() + listOfNotNull(action.unpricedSeats.takeIf { it > 0 }?.let { BigDecimal.valueOf(it.toLong()) })

    /**
     * The renewal date as a model would write it -- `2026-10-15`, `15 October 2026`,
     * `October 15, 2026`, `15th October`, `October 2026`, `the 15th`, or the bare year -- so
     * those mentions can be blanked before the digits are checked. Only a recognisable date
     * form is excused: a bare day or month number is not, because "3 seats" on an action whose
     * count is 5 is a hallucination even when the renewal is on the 3rd (2026-10-25 audit;
     * the parts used to be whitelisted as numbers). Matches nothing when there is no date.
     */
    private fun dateMentions(facts: BriefFacts): Regex {
        val date = facts.renewalDate ?: return Regex("(?!)")
        val day = date.dayOfMonth
        val ordinal = "$day(?:st|nd|rd|th)?"
        val month = MONTH_NAMES[date.monthValue - 1]
        val year = date.year
        val forms = listOf(
            "$year-%02d-%02d".format(date.monthValue, day),
            "$ordinal(?: of)? $month,? $year",
            "$month $ordinal,? $year",
            "$ordinal(?: of)? $month",
            "$month $ordinal",
            "$month,? $year",
            "the $day(?:st|nd|rd|th)",
            "$day(?:st|nd|rd|th)",
            "$year",
        )
        return Regex("\\b(?:" + forms.joinToString("|") + ")\\b", RegexOption.IGNORE_CASE)
    }

    /** Whether the renewal date belongs in this action's text: the kinds that talk about the
     *  date itself (see [DATE_AWARE_KINDS]) and, once savings are gated to renewal, the money
     *  kinds, since only then does the date belong in their story. */
    private fun dateRelevant(facts: BriefFacts, action: BriefAction): Boolean =
        action.kind in DATE_AWARE_KINDS || (action.kind in MONEY_KINDS && facts.realisableAtRenewalOnly)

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
