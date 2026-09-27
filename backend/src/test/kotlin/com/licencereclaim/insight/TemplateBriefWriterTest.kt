package com.licencereclaim.insight

import com.licencereclaim.money.Currency
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class TemplateBriefWriterTest {
    private fun money(minor: Long, display: String, prov: FigureProvenance = FigureProvenance.LIST_PRICE_ESTIMATE) =
        BriefFigure(minor, FigureUnit.MONEY_MONTHLY, Currency.EUR, prov, display)
    private fun count(n: Long, prov: FigureProvenance = FigureProvenance.MEASURED) = BriefFigure(n, FigureUnit.COUNT, null, prov, n.toString())
    private fun facts(vararg actions: BriefAction, atRenewalOnly: Boolean = false) =
        BriefFacts(Currency.EUR, PlanType.FLEXIBLE, null, atRenewalOnly, actions.toList())

    @Test fun `every kind renders, passes its own validator, and uses no pronoun`() {
        BriefActionKind.entries.forEach { kind ->
            val figs = when (kind) {
                BriefActionKind.DECLARE_PLAN, BriefActionKind.SCAN_INCOMPLETE -> emptyList()
                BriefActionKind.ADMINS_WITHOUT_2SV, BriefActionKind.PRICE_MISSING -> listOf(count(2))
                BriefActionKind.AT_RISK_BEFORE_RENEWAL -> listOf(count(3, FigureProvenance.PROJECTION), money(7590, "75.90 EUR", FigureProvenance.PROJECTION))
                else -> listOf(count(7), money(12_345, "123.45 EUR"))
            }
            val f = facts(BriefAction("a1", kind, figs, null), atRenewalOnly = true)
            val text = TemplateBriefWriter.write(f)
            assertThat(BriefValidator.validate(f, text)).describedAs(kind.name).isNull()
            assertThat(text.actions.single().body).doesNotContainPattern("\\b(he|she|his|her|him)\\b")
        }
    }

    @Test fun `a clean domain gets the fixed message`() {
        assertThat(TemplateBriefWriter.write(facts()).headline).isEqualTo(TemplateBriefWriter.CLEAN_HEADLINE)
    }

    @Test fun `at renewal only never says now`() {
        val f = facts(BriefAction("a1", BriefActionKind.DORMANT_ENABLED, listOf(count(7), money(100, "1.00 EUR")), null), atRenewalOnly = true)
        assertThat(TemplateBriefWriter.write(f).actions.single().body).containsIgnoringCase("at renewal").doesNotContainIgnoringCase("now")
    }
}
