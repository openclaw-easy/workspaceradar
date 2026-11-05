package com.licencereclaim.insight

import com.licencereclaim.money.Currency
import java.math.BigDecimal
import java.time.LocalDate

/**
 * The text checks shared by every validator that compares model-written words with the facts
 * they were given (the brief's and the agent briefing's). Pure. One definition, so the two
 * cannot drift on what counts as a number, a currency or a promise of an immediate saving.
 */
object TextChecks {
    val NUMBER = Regex("\\d+(?:[.,\\u00A0 ]\\d+)*")
    val EMAIL = Regex("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")
    /** Any wording that puts a saving before the renewal: "now", "right away", "on your next bill" ... */
    val NOW = Regex(
        "\\b(now|today|tonight|tomorrow|this (week|month)|next (week|month)|immediate(ly)?|instant(ly)?|" +
            "right away|straight ?away|at once|asap|next (invoice|bill|billing (cycle|period)))\\b",
        RegexOption.IGNORE_CASE,
    )
    /** A per-year period. Every money figure in the facts is monthly, so none may be put beside one. */
    val PER_YEAR = Regex(
        "\\b(a|per|each|every) (year|yr)\\b|/ ?(year|yr)\\b|\\b(annually|yearly|per annum)\\b|" +
            "\\bannual(ised|ized)? (saving|cost|spend|total|amount)s?\\b",
        RegexOption.IGNORE_CASE,
    )
    /** Any other period: a monthly figure beside one of these reads as that much a week, a quarter or a day. */
    val OTHER_PERIOD = Regex(
        "\\b(a|per|each|every) (week|wk|quarter|qtr|day)\\b|/ ?(week|wk|quarter|qtr|day)\\b|\\b(weekly|quarterly|daily)\\b",
        RegexOption.IGNORE_CASE,
    )
    /** Saying there is nothing to see. A scan that could not judge every seat cannot know that. */
    val ALL_CLEAR = Regex(
        "\\bnothing (needs|requires|to (do|decide|report|worry))\\b|\\ball (clear|good|fine|well)\\b|\\bno action\\b|\\beverything (is|looks|'s)\\b",
        RegexOption.IGNORE_CASE,
    )
    /** A saving placed at a renewal, with up to three words between ("at your annual renewal", "once the contract renews"), or "when you renew". */
    private val AT_RENEWAL = Regex(
        "\\b(at|from|on|upon|after|until|till|when|once)\\s+(?:[\\w'-]+\\s+){0,3}renew\\w*|\\b(when|once|if)\\s+(you|they)\\s+renew\\w*",
        RegexOption.IGNORE_CASE,
    )
    private val MONEY_WORD = Regex(
        "\\b(sav(e|es|ed|ing|ings)|bill|invoice|cheaper|lower|reduc\\w*|cost(s|ing)?|pay(s|ing)?|price(s|d)?|spend(s|ing)?|charge(s|d)?|fees?)\\b",
        RegexOption.IGNORE_CASE,
    )
    /** A figure with no currency beside it still reads as money: two decimals, or a monthly amount. */
    private val MONEY_FIGURE = Regex("\\d[.,]\\d{2}\\b|\\d\\s*(a|per|/)\\s*month\\b", RegexOption.IGNORE_CASE)
    private val RENEWAL = Regex("\\brenew\\w*", RegexOption.IGNORE_CASE)
    /**
     * What a renewal needs before it saves anything: an annual plan renews for the accounts it has unless told otherwise.
     * An edition move keeps every seat and unassigned seats are dropped, so each states the condition its own way (ruling 123).
     */
    private val RENEWAL_CONDITION = Regex(
        "\\bfewer\\s+licen[cs]es\\b|\\bif\\s+you\\s+choose\\s+(it|that\\s+edition)\\s+when\\s+you\\s+renew\\b|\\bif\\s+you\\s+drop\\s+(it|them)\\s+at\\s+your\\s+renewal\\b",
        RegexOption.IGNORE_CASE,
    )
    /** A line break of any kind: the headline becomes the email's subject, which must stay one line. */
    val LINE_BREAK = Regex("[\\r\\n\\u000B\\u000C\\u0085\\u2028\\u2029]")
    /** A currency symbol, ISO code or name. Only the tenant's own may appear: we never convert. */
    const val MARKER =
        "(?:€|\\$|£|¥|₹|\\b(?:EUR|USD|GBP|CHF|JPY|AUD|CAD|NZD|SEK|NOK|DKK|PLN|CZK|HUF|INR|CNY|euros?|dollars?|pounds?)\\b)"
    val CURRENCY = Regex(MARKER, RegexOption.IGNORE_CASE)
    val MARKER_BEFORE = Regex("$MARKER[ \\u00A0]?$", RegexOption.IGNORE_CASE)
    val MARKER_AFTER = Regex("^[ \\u00A0]?$MARKER", RegexOption.IGNORE_CASE)
    /** A sentence end: the punctuation must be followed by a space, so "1,200.00" is not split. */
    val SENTENCE_END = Regex("(?<=[.!?;])\\s+")
    /** Phrases whose digits are not figures. */
    val IGNORED = Regex("2-step|2sv|two-step", RegexOption.IGNORE_CASE)
    /** A figure written as a word can't be checked against the facts, so any number word is
     *  rejected outright (after [IGNORED] is stripped, so "two-step verification" still passes).
     *  A rejection only means the template is used instead. */
    val NUMBER_WORD = Regex(
        "\\b(zero|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|" +
            "sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety|" +
            "hundreds?|thousands?|millions?|dozens?|half|double|twice|triple|percent)\\b",
        RegexOption.IGNORE_CASE,
    )
    val MONTH_NAMES = listOf(
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December",
    )

    fun hasEmail(s: String) = EMAIL.containsMatchIn(s)

    /** Phrases whose digits are not figures ("2-step") are blanked first. */
    fun stripIgnored(s: String) = IGNORED.replace(s, " ")

    fun hasNumberWord(s: String) = NUMBER_WORD.containsMatchIn(stripIgnored(s))

    fun promisesNow(s: String) = NOW.containsMatchIn(s)

    /**
     * Whether a sentence of [s] ties money to renewal without the condition that makes it true: any mention of renewal
     * beside a figure, a currency or a word for money, or a wording that places something at the renewal, on any plan. Not
     * a list of phrasings to chase. Broad on purpose: a rejection only means the template goes out. A plain date ("renews on
     * ...") or a count ("unused by renewal") promises nothing and passes.
     */
    fun promisesRenewalSaving(s: String) = s.split(SENTENCE_END).any { sentence ->
        val tiedToMoney = AT_RENEWAL.containsMatchIn(sentence) || (
            RENEWAL.containsMatchIn(sentence) &&
                (MONEY_WORD.containsMatchIn(sentence) || MONEY_FIGURE.containsMatchIn(sentence) || CURRENCY.containsMatchIn(sentence))
            )
        tiedToMoney && !RENEWAL_CONDITION.containsMatchIn(sentence)
    }

    fun saysPerYear(s: String) = PER_YEAR.containsMatchIn(s)

    fun saysOtherPeriod(s: String) = OTHER_PERIOD.containsMatchIn(s)

    fun saysAllClear(s: String) = ALL_CLEAR.containsMatchIn(s)

    fun hasLineBreak(s: String) = LINE_BREAK.containsMatchIn(s)

    /** Whether [s] names any currency but [own]. */
    fun foreignCurrency(s: String, own: Currency) = CURRENCY.findAll(s).any { currencyOf(it.value) != own }

    fun currencyOf(marker: String): Currency? = when (marker.lowercase()) {
        "\u20ac", "eur", "euro", "euros" -> Currency.EUR
        "$", "usd", "dollar", "dollars" -> Currency.USD
        "\u00a3", "gbp", "pound", "pounds" -> Currency.GBP
        else -> null
    }

    /**
     * [date] as a model would write it (`2026-10-15`, `15 October 2026`, `October 15, 2026`,
     * `15th October`, `October 2026`, `the 15th`, or the bare year), so those mentions can be
     * blanked before the digits are checked. Only a recognisable date form is excused: a bare
     * day or month number is not, because "3 seats" beside a count of 5 is a hallucination even
     * when the date falls on the 3rd. Matches nothing when there is no date.
     */
    fun dateMentions(date: LocalDate?): Regex {
        if (date == null) return Regex("(?!)")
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

    /** A token matches if any reasonable reading of its separators gives an allowed value. */
    infix fun String.matchesAny(allowed: Set<BigDecimal>): Boolean {
        val compact = replace(" ", "").replace("\u00A0", "")
        val readings = listOfNotNull(
            compact.replace(",", "").toBigDecimalOrNull(),                  // 1,200.00
            compact.replace(".", "").replace(",", ".").toBigDecimalOrNull(), // 1.200,00
        )
        return readings.any { r -> allowed.any { it.compareTo(r) == 0 } }
    }
}
