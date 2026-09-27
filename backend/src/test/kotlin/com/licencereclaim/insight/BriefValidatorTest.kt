package com.licencereclaim.insight

import com.licencereclaim.money.Currency
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class BriefValidatorTest {
    private val dormant = BriefAction("a1", BriefActionKind.DORMANT_ENABLED, listOf(
        BriefFigure(7, FigureUnit.COUNT, null, FigureProvenance.MEASURED, "7"),
        BriefFigure(120_000, FigureUnit.MONEY_MONTHLY, Currency.EUR, FigureProvenance.LIST_PRICE_ESTIMATE, "1200.00 EUR"),
    ), BriefLink("seats", "DORMANT"))
    private val admins = BriefAction("a2", BriefActionKind.ADMINS_WITHOUT_2SV, listOf(
        BriefFigure(2, FigureUnit.COUNT, null, FigureProvenance.MEASURED, "2"),
    ), BriefLink("security"))
    private fun facts(atRenewalOnly: Boolean = false) = BriefFacts(Currency.EUR, PlanType.FLEXIBLE, null, atRenewalOnly, listOf(dormant, admins))
    private fun text(
        headline: String = "Two things to act on",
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
}
