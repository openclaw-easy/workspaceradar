package com.licencereclaim.insight

import com.licencereclaim.savings.SavingsLabels

/** The brief without a model: always correct, used when AI is off, fails or is rejected. */
object TemplateBriefWriter : BriefWriter {
    const val CLEAN_HEADLINE = "Nothing needs doing this week"

    override fun write(facts: BriefFacts): BriefText {
        if (facts.actions.isEmpty()) return BriefText(CLEAN_HEADLINE, emptyList())
        // No number word: the validator rejects those, and the template must pass it too.
        val headline = if (facts.actions.size == 1) "Something to look at" else "${facts.actions.size} things to look at"
        return BriefText(headline, facts.actions.map { a -> BriefActionText(a.id, title(a), body(facts, a)) })
    }

    private fun countFigure(a: BriefAction) = a.figures.first { it.unit == FigureUnit.COUNT }
    private fun count(a: BriefAction) = countFigure(a).display

    /** "1 seat is" / "3 seats are": the count, the noun and the verb, agreed. */
    private fun counted(a: BriefAction, one: String, many: String) =
        "${count(a)} ${if (countFigure(a).value == 1L) one else many}"
    private fun money(a: BriefAction) = a.figures.firstOrNull { it.unit == FigureUnit.MONEY_MONTHLY }?.display

    private fun when_(facts: BriefFacts) = if (facts.realisableAtRenewalOnly) "at renewal ${SavingsLabels.RENEW_FOR_FEWER}" else "once released"

    /** " (not including 2 seats with a licence we could not price)": the report's own words. */
    private fun leftOut(a: BriefAction) = if (a.unpricedSeats <= 0) "" else
        " (not including ${a.unpricedSeats} ${if (a.unpricedSeats == 1) "seat" else "seats"} with a licence we could not price)"

    private fun title(a: BriefAction) = when (a.kind) {
        BriefActionKind.SUSPENDED_STILL_LICENSED -> "Suspended accounts still licensed"
        BriefActionKind.DORMANT_ENABLED -> "Inactive seats"
        BriefActionKind.UNUSED_AI_ADDONS -> "Unused AI add-ons"
        BriefActionKind.NEVER_USED_LICENCES -> "Seats never used"
        BriefActionKind.AT_RISK_BEFORE_RENEWAL -> "Likely unused by renewal"
        BriefActionKind.ADMINS_WITHOUT_2SV -> "Admins without 2-step verification"
        BriefActionKind.DECLARE_PLAN -> "Tell us your plan"
        BriefActionKind.PRICE_MISSING -> "Some licences have no price"
        BriefActionKind.SCAN_INCOMPLETE -> "Some figures are incomplete"
    }

    private fun body(facts: BriefFacts, a: BriefAction): String {
        // Pronoun-free, so it reads the same for one seat or many, and for people.
        val cost = money(a)?.let { " Monthly cost: $it, which can be saved ${when_(facts)}${leftOut(a)}." } ?: ""
        return when (a.kind) {
            BriefActionKind.SUSPENDED_STILL_LICENSED ->
                "${counted(a, "suspended account still holds", "suspended accounts still hold")} a licence.$cost"
            BriefActionKind.DORMANT_ENABLED ->
                "${counted(a, "enabled account shows", "enabled accounts show")} no activity within your threshold.$cost"
            BriefActionKind.UNUSED_AI_ADDONS ->
                "${counted(a, "person holds", "people hold")} a Gemini add-on with no recorded use.$cost"
            BriefActionKind.NEVER_USED_LICENCES ->
                "${counted(a, "seat has", "seats have")} a licence bought more than a month ago and never used.$cost"
            BriefActionKind.AT_RISK_BEFORE_RENEWAL ->
                "${counted(a, "seat is", "seats are")} projected to go unused before your renewal." +
                    (money(a)?.let { " Projected cost: $it a month${leftOut(a)}. This is a projection, not counted in savings." } ?: "")
            BriefActionKind.ADMINS_WITHOUT_2SV ->
                "${counted(a, "account with an admin role has", "accounts with admin roles have")} no 2-step verification."
            BriefActionKind.DECLARE_PLAN -> "Declare your plan type in Settings so savings show when they can be realised."
            BriefActionKind.PRICE_MISSING ->
                "${counted(a, "seat holds", "seats hold")} a licence with no known price. Enter your price in Settings."
            BriefActionKind.SCAN_INCOMPLETE -> "Some of Google's usage reports were missing or incomplete, so some seats may not have been judged."
        }
    }
}
