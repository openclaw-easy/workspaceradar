package com.licencereclaim.insight

import com.licencereclaim.money.Currency
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate

class BriefValidatorTest {
    private val dormant = BriefAction("a1", BriefActionKind.DORMANT_ENABLED, listOf(
        BriefFigure(7, FigureUnit.COUNT, null, FigureProvenance.MEASURED, "7"),
        BriefFigure(120_000, FigureUnit.MONEY_MONTHLY, Currency.EUR, FigureProvenance.LIST_PRICE_ESTIMATE, "1200.00 EUR"),
    ), BriefLink("seats", "DORMANT"))
    private val admins = BriefAction("a2", BriefActionKind.ADMINS_WITHOUT_2SV, listOf(
        BriefFigure(2, FigureUnit.COUNT, null, FigureProvenance.MEASURED, "2"),
    ), BriefLink("security"))
    private fun facts(atRenewalOnly: Boolean = false) = BriefFacts(Currency.EUR, PlanType.FLEXIBLE, null, atRenewalOnly, listOf(dormant, admins))

    // -- fixtures for the renewal-date / AT_RISK_BEFORE_RENEWAL cases below --
    private val renewalDate = LocalDate.of(2026, 10, 15)
    private val atRisk = BriefAction("a3", BriefActionKind.AT_RISK_BEFORE_RENEWAL, listOf(
        BriefFigure(3, FigureUnit.COUNT, null, FigureProvenance.PROJECTION, "3"),
    ), BriefLink("seats", "AT_RISK"))
    private fun factsWithRenewal(atRenewalOnly: Boolean = true) =
        BriefFacts(Currency.EUR, PlanType.FLEXIBLE, renewalDate, atRenewalOnly, listOf(dormant, admins, atRisk))
    private fun textWithRenewal(headline: String, a1: String, a2: String, a3: String) = BriefText(
        headline,
        listOf(BriefActionText("a1", "Title", a1), BriefActionText("a2", "Title", a2), BriefActionText("a3", "Title", a3)),
    )
    private fun text(
        headline: String = "Things to act on",
        a1: String = "7 inactive seats cost 1,200.00 EUR a month.",
        a2: String = "2 admins have no 2-step verification.",
        ids: List<String> = listOf("a1", "a2"),
    ) = BriefText(headline, ids.mapIndexed { i, id -> BriefActionText(id, "Title", if (i == 0) a1 else a2) })

    @Test fun `a faithful text passes`() { assertThat(BriefValidator.validate(facts(), text())).isNull() }

    @Test fun `money formatted differently still matches`() {
        listOf("€1,200.00", "1.200 €", "EUR 1200", "1200", "1 200 EUR").forEach {
            assertThat(BriefValidator.validate(facts(), text(a1 = "7 seats cost $it a month."))).describedAs(it).isNull()
        }
    }

    @Test fun `the 2 in 2-step verification is not a figure`() {
        assertThat(BriefValidator.validate(facts(), text(a2 = "2 admins have no 2-step verification (2SV)."))).isNull()
    }

    @Test fun `an invented number is rejected`() {
        assertThat(BriefValidator.validate(facts(), text(a1 = "8 inactive seats cost 1,200.00 EUR."))).isEqualTo(RejectReason.UNKNOWN_NUMBER)
    }

    @Test fun `a real number on the wrong action is rejected`() {
        assertThat(BriefValidator.validate(facts(), text(a2 = "7 admins have no 2-step verification."))).isEqualTo(RejectReason.UNKNOWN_NUMBER)
    }

    @Test fun `a headline number must belong to some action`() {
        assertThat(BriefValidator.validate(facts(), text(headline = "9 things to do"))).isEqualTo(RejectReason.UNKNOWN_NUMBER)
        assertThat(BriefValidator.validate(facts(), text(headline = "7 seats to review"))).isNull()
    }

    @Test fun `missing, duplicate and unknown ids are rejected`() {
        assertThat(BriefValidator.validate(facts(), text(ids = listOf("a1")))).isEqualTo(RejectReason.MISSING_ID)
        assertThat(BriefValidator.validate(facts(), text(ids = listOf("a1", "a1")))).isEqualTo(RejectReason.DUPLICATE_ID)
        assertThat(BriefValidator.validate(facts(), text(ids = listOf("a1", "a9")))).isEqualTo(RejectReason.UNKNOWN_ID)
    }

    @Test fun `an email address is rejected`() {
        assertThat(BriefValidator.validate(facts(), text(a1 = "7 seats, e.g. anna@example.com, cost 1200 EUR."))).isEqualTo(RejectReason.EMAIL)
    }

    @Test fun `over-length text is rejected`() {
        assertThat(BriefValidator.validate(facts(), text(headline = "x".repeat(121)))).isEqualTo(RejectReason.TOO_LONG)
        assertThat(BriefValidator.validate(facts(), text(a1 = "x".repeat(281)))).isEqualTo(RejectReason.TOO_LONG)
    }

    @Test fun `now is rejected on a money action when savings are realisable at renewal only`() {
        assertThat(BriefValidator.validate(facts(atRenewalOnly = true), text(a1 = "Release 7 seats now to save 1200 EUR.")))
            .isEqualTo(RejectReason.PROMISES_NOW)
        assertThat(BriefValidator.validate(facts(atRenewalOnly = false), text(a1 = "Release 7 seats now to save 1200 EUR."))).isNull()
    }

    @Test fun `a renewal date part does not excuse a hallucinated count on a 2SV action`() {
        val text = textWithRenewal(
            headline = "Things to act on",
            a1 = "7 inactive seats cost 1,200.00 EUR a month.",
            a2 = "15 admins have no 2-step verification.",
            a3 = "3 seats are likely to go unused by the renewal.",
        )
        assertThat(BriefValidator.validate(factsWithRenewal(), text)).isEqualTo(RejectReason.UNKNOWN_NUMBER)
    }

    @Test fun `the same date part is accepted on an AT_RISK_BEFORE_RENEWAL action and in the headline`() {
        val onTheAction = textWithRenewal(
            headline = "Things to act on",
            a1 = "7 inactive seats cost 1,200.00 EUR a month.",
            a2 = "2 admins have no 2-step verification.",
            a3 = "15 seats are likely to go unused by the renewal on the 15th.",
        )
        assertThat(BriefValidator.validate(factsWithRenewal(), onTheAction)).isNull()

        val inTheHeadline = textWithRenewal(
            headline = "Renews on the 15th",
            a1 = "7 inactive seats cost 1,200.00 EUR a month.",
            a2 = "2 admins have no 2-step verification.",
            a3 = "3 seats are likely to go unused by the renewal.",
        )
        assertThat(BriefValidator.validate(factsWithRenewal(), inTheHeadline)).isNull()
    }

    @Test fun `now is rejected on an at-risk action when savings are realisable at renewal only`() {
        val text = textWithRenewal(
            headline = "Things to act on",
            a1 = "7 inactive seats cost 1,200.00 EUR a month.",
            a2 = "2 admins have no 2-step verification.",
            a3 = "Release these 3 seats now before the renewal.",
        )
        assertThat(BriefValidator.validate(factsWithRenewal(atRenewalOnly = true), text)).isEqualTo(RejectReason.PROMISES_NOW)
    }

    @Test fun `an over-length title is rejected`() {
        val text = BriefText(
            "Things to act on",
            listOf(
                BriefActionText("a1", "x".repeat(81), "7 inactive seats cost 1,200.00 EUR a month."),
                BriefActionText("a2", "Title", "2 admins have no 2-step verification."),
            ),
        )
        assertThat(BriefValidator.validate(facts(), text)).isEqualTo(RejectReason.TOO_LONG)
    }

    @Test fun `a headline promising now is rejected when savings are realisable at renewal only`() {
        val t = text(headline = "Release 7 seats now")
        assertThat(BriefValidator.validate(facts(atRenewalOnly = true), t)).isEqualTo(RejectReason.PROMISES_NOW)
        assertThat(BriefValidator.validate(facts(atRenewalOnly = false), t)).isNull()
        assertThat(BriefValidator.validate(facts(atRenewalOnly = true), text(headline = "Save this month"))).isEqualTo(RejectReason.PROMISES_NOW)
    }

    @Test fun `a number written as a word is rejected wherever it appears`() {
        listOf("seven", "Twenty", "a hundred", "thousand", "a dozen", "half", "double", "twice", "triple", "10 percent", "ONE").forEach { w ->
            assertThat(BriefValidator.validate(facts(), text(a1 = "7 seats cost 1200 EUR, $w of them idle.")))
                .describedAs("body: $w").isEqualTo(RejectReason.UNKNOWN_NUMBER)
        }
        assertThat(BriefValidator.validate(facts(), text(headline = "Three things to act on"))).isEqualTo(RejectReason.UNKNOWN_NUMBER)
        val badTitle = BriefText("Things to act on", listOf(
            BriefActionText("a1", "Seven idle seats", "7 inactive seats cost 1,200.00 EUR a month."),
            BriefActionText("a2", "Title", "2 admins have no 2-step verification."),
        ))
        assertThat(BriefValidator.validate(facts(), badTitle)).isEqualTo(RejectReason.UNKNOWN_NUMBER)
    }

    @Test fun `two-step verification is not a number word, and words merely containing one are fine`() {
        assertThat(BriefValidator.validate(facts(), text(a2 = "2 admins have no two-step verification."))).isNull()
        assertThat(BriefValidator.validate(facts(), text(a2 = "2 admins have no Two-Step Verification; someone often forgets."))).isNull()
    }
}
