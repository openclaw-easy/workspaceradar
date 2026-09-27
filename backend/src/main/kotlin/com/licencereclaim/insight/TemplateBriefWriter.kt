package com.licencereclaim.insight

/** The brief without a model: always correct, used when AI is off, fails or is rejected. */
object TemplateBriefWriter : BriefWriter {
    const val CLEAN_HEADLINE = "Nothing needs doing this week"

    override fun write(facts: BriefFacts): BriefText {
        if (facts.actions.isEmpty()) return BriefText(CLEAN_HEADLINE, emptyList())
        val headline = if (facts.actions.size == 1) "One thing to look at" else "${facts.actions.size} things to look at"
        return BriefText(headline, facts.actions.map { a -> BriefActionText(a.id, title(a), body(facts, a)) })
    }

    private fun count(a: BriefAction) = a.figures.first { it.unit == FigureUnit.COUNT }.display
    private fun money(a: BriefAction) = a.figures.firstOrNull { it.unit == FigureUnit.MONEY_MONTHLY }?.display

    private fun when_(facts: BriefFacts) = if (facts.realisableAtRenewalOnly) "at renewal" else "once released"

    private fun title(a: BriefAction) = when (a.kind) {
        BriefActionKind.SUSPENDED_STILL_LICENSED -> "Suspended accounts still licensed"
        BriefActionKind.DORMANT_ENABLED -> "Inactive seats"
        BriefActionKind.UNUSED_AI_ADDONS -> "Unused AI add-ons"
        BriefActionKind.NEVER_USED_LICENCES -> "Licences never used"
        BriefActionKind.AT_RISK_BEFORE_RENEWAL -> "Likely unused by renewal"
        BriefActionKind.ADMINS_WITHOUT_2SV -> "Admins without 2-step verification"
        BriefActionKind.DECLARE_PLAN -> "Tell us your plan"
        BriefActionKind.PRICE_MISSING -> "Some licences have no price"
        BriefActionKind.SCAN_INCOMPLETE -> "Some figures are incomplete"
    }

    private fun body(facts: BriefFacts, a: BriefAction): String {
        val cost = money(a)?.let { " They cost $it a month, which can be saved ${when_(facts)}." } ?: ""
        return when (a.kind) {
            BriefActionKind.SUSPENDED_STILL_LICENSED -> "${count(a)} suspended accounts still hold a licence.$cost"
            BriefActionKind.DORMANT_ENABLED -> "${count(a)} enabled accounts show no activity within your threshold.$cost"
            BriefActionKind.UNUSED_AI_ADDONS -> "${count(a)} people hold a Gemini add-on with no recorded use.$cost"
            BriefActionKind.NEVER_USED_LICENCES -> "${count(a)} licences bought more than a month ago have never been used.$cost"
            BriefActionKind.AT_RISK_BEFORE_RENEWAL ->
                "${count(a)} seats are projected to go unused before your renewal." +
                    (money(a)?.let { " Projected cost: $it a month. This is a projection, not counted in savings." } ?: "")
            BriefActionKind.ADMINS_WITHOUT_2SV -> "${count(a)} accounts with admin roles have no 2-step verification."
            BriefActionKind.DECLARE_PLAN -> "Declare your plan type in Settings so savings show when they can be realised."
            BriefActionKind.PRICE_MISSING -> "${count(a)} seats hold a licence with no known price. Enter your price in Settings."
            BriefActionKind.SCAN_INCOMPLETE -> "Part of this scan didn't finish, so some figures may be missing."
        }
    }
}
