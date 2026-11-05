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

    @Test fun `a count of 1 is singular in every body, and no body uses a person pronoun`() {
        val expected = mapOf(
            BriefActionKind.SUSPENDED_STILL_LICENSED to "1 suspended account still holds a licence.",
            BriefActionKind.DORMANT_ENABLED to "1 enabled account shows no activity",
            BriefActionKind.UNUSED_AI_ADDONS to "1 person holds a Gemini add-on",
            BriefActionKind.NEVER_USED_LICENCES to "1 seat has a licence bought more than a month ago and never used.",
            BriefActionKind.AT_RISK_BEFORE_RENEWAL to "1 seat is projected to go unused",
            BriefActionKind.ADMINS_WITHOUT_2SV to "1 account with an admin role has no 2-step verification.",
            BriefActionKind.PRICE_MISSING to "1 seat holds a licence with no known price.",
        )
        expected.forEach { (kind, start) ->
            val figs = if (kind == BriefActionKind.ADMINS_WITHOUT_2SV || kind == BriefActionKind.PRICE_MISSING) listOf(count(1))
            else listOf(count(1), money(1380, "13.80 EUR"))
            val f = facts(BriefAction("a1", kind, figs, null), atRenewalOnly = true)
            val text = TemplateBriefWriter.write(f)
            val body = text.actions.single().body
            assertThat(body).describedAs(kind.name).startsWith(start)
            assertThat(body).describedAs(kind.name).doesNotContainPattern("\\b(they|them|their|he|she|his|her|him)\\b")
            assertThat(text.headline).isEqualTo("Something to look at")
            assertThat(BriefValidator.validate(f, text)).describedAs(kind.name).isNull()
        }
    }

    @Test fun `a money total that leaves seats out says so, and passes its validator`() {
        val dormant = BriefAction("a1", BriefActionKind.DORMANT_ENABLED, listOf(count(7), money(12_345, "123.45 EUR")), null, unpricedSeats = 2)
        val atRisk = BriefAction("a2", BriefActionKind.AT_RISK_BEFORE_RENEWAL,
            listOf(count(3, FigureProvenance.PROJECTION), money(7590, "75.90 EUR", FigureProvenance.PROJECTION)), null, unpricedSeats = 1)
        val f = facts(dormant, atRisk, atRenewalOnly = true)
        val text = TemplateBriefWriter.write(f)
        assertThat(text.actions[0].body).isEqualTo(
            "7 enabled accounts show no activity within your threshold. " +
                "Monthly cost: 123.45 EUR, which can be saved at renewal if you renew for fewer licences (not including 2 seats with a licence we could not price).",
        )
        assertThat(text.actions[1].body).contains("Projected cost: 75.90 EUR a month (not including 1 seat with a licence we could not price).")
        assertThat(BriefValidator.validate(f, text)).isNull()
    }

    @Test fun `a count above 1 stays plural, and never-used is worded as seats`() {
        val f = facts(BriefAction("a1", BriefActionKind.NEVER_USED_LICENCES, listOf(count(3), money(4140, "41.40 EUR")), null))
        val a = TemplateBriefWriter.write(f).actions.single()
        assertThat(a.title).isEqualTo("Seats never used")
        assertThat(a.body).isEqualTo("3 seats have a licence bought more than a month ago and never used. Monthly cost: 41.40 EUR, which can be saved once released.")
    }
}
