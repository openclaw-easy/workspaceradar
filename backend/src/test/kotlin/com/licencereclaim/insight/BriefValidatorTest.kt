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

    @Test fun `the renewal date, written as a date, is accepted on an AT_RISK_BEFORE_RENEWAL action and in the headline`() {
        listOf(
            "3 seats are likely to go unused by the renewal on the 15th.",
            "3 seats are likely to go unused by 15 October 2026.",
            "3 seats are likely to go unused by October 15, 2026.",
            "3 seats are likely to go unused by 2026-10-15.",
            "3 seats are likely to go unused by the 15th of October.",
            "3 seats are likely to go unused before the October 2026 renewal.",
        ).forEach { a3 ->
            val onTheAction = textWithRenewal(
                headline = "Things to act on",
                a1 = "7 inactive seats cost 1,200.00 EUR a month.",
                a2 = "2 admins have no 2-step verification.",
                a3 = a3,
            )
            assertThat(BriefValidator.validate(factsWithRenewal(), onTheAction)).describedAs(a3).isNull()
        }

        val inTheHeadline = textWithRenewal(
            headline = "Renews on the 15th",
            a1 = "7 inactive seats cost 1,200.00 EUR a month.",
            a2 = "2 admins have no 2-step verification.",
            a3 = "3 seats are likely to go unused by the renewal.",
        )
        assertThat(BriefValidator.validate(factsWithRenewal(), inTheHeadline)).isNull()
    }

    /** The 2026-10-25 audit: a bare day or month number is not a date mention, so a hallucinated
     *  count that happens to equal one is still caught -- on the date-aware kinds and on a money
     *  kind once savings are gated to renewal, where the date used to excuse any such number. */
    @Test fun `a bare number equal to a renewal date part does not excuse a wrong count`() {
        val onAtRisk = textWithRenewal(
            headline = "Things to act on",
            a1 = "7 inactive seats cost 1,200.00 EUR a month.",
            a2 = "2 admins have no 2-step verification.",
            a3 = "15 seats are likely to go unused by the renewal on the 15th.",
        )
        assertThat(BriefValidator.validate(factsWithRenewal(), onAtRisk)).isEqualTo(RejectReason.UNKNOWN_NUMBER)

        val onMoney = textWithRenewal(
            headline = "Things to act on",
            a1 = "15 inactive seats cost 1,200.00 EUR a month, releasable at your renewal on 15 October 2026, if you renew for fewer licences.",
            a2 = "2 admins have no 2-step verification.",
            a3 = "3 seats are likely to go unused by the renewal.",
        )
        assertThat(BriefValidator.validate(factsWithRenewal(atRenewalOnly = true), onMoney)).isEqualTo(RejectReason.UNKNOWN_NUMBER)

        val faithful = onMoney.copy(
            actions = onMoney.actions.map {
                if (it.id == "a1") it.copy(body = "7 inactive seats cost 1,200.00 EUR a month, releasable at your renewal on 15 October 2026, if you renew for fewer licences.") else it
            },
        )
        assertThat(BriefValidator.validate(factsWithRenewal(atRenewalOnly = true), faithful)).isNull()
    }

    @Test fun `a renewal date part is accepted on a DECLARE_PLAN action, and not on PRICE_MISSING`() {
        val declare = BriefAction("a3", BriefActionKind.DECLARE_PLAN, emptyList(), BriefLink("settings"))
        val factsWith = { a3: BriefAction -> BriefFacts(Currency.EUR, PlanType.UNKNOWN, renewalDate, true, listOf(dormant, admins, a3)) }
        val text = textWithRenewal(
            headline = "Things to act on",
            a1 = "7 inactive seats cost 1,200.00 EUR a month.",
            a2 = "2 admins have no 2-step verification.",
            a3 = "Your contract renews on 15 October 2026: declare your plan in Settings.",
        )
        assertThat(BriefValidator.validate(factsWith(declare), text)).isNull()

        val missingPrice = BriefAction("a3", BriefActionKind.PRICE_MISSING, listOf(
            BriefFigure(4, FigureUnit.COUNT, null, FigureProvenance.MEASURED, "4"),
        ), BriefLink("settings"))
        assertThat(BriefValidator.validate(factsWith(missingPrice), text)).isEqualTo(RejectReason.UNKNOWN_NUMBER)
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

    @Test fun `a saving tied to renewal without the condition is rejected, in a body, a title or the headline`() {
        val flat = "7 seats cost 1200 EUR, which can be saved at renewal."
        assertThat(BriefValidator.validate(facts(atRenewalOnly = true), text(a1 = flat))).isEqualTo(RejectReason.RENEWAL_SAVING_NOT_CONDITIONAL)
        assertThat(BriefValidator.validate(facts(atRenewalOnly = true), text(a1 = "7 seats cost 1200 EUR a month, which can be saved at renewal, if you renew for fewer licences."))).isNull()
        assertThat(BriefValidator.validate(facts(atRenewalOnly = true), text(headline = "Save at your renewal"))).isEqualTo(RejectReason.RENEWAL_SAVING_NOT_CONDITIONAL)
        val title = BriefText("Things to act on", listOf(BriefActionText("a1", "Savings at renewal", "7 inactive seats cost 1,200.00 EUR a month."), BriefActionText("a2", "Title", "2 admins have no 2-step verification.")))
        assertThat(BriefValidator.validate(facts(atRenewalOnly = true), title)).isEqualTo(RejectReason.RENEWAL_SAVING_NOT_CONDITIONAL)
    }

    @Test fun `money tied to renewal in a wording no list would hold is rejected, on either plan`() {
        for (atRenewalOnly in listOf(true, false)) {
            assertThat(BriefValidator.validate(facts(atRenewalOnly), text(a1 = "7 seats, 1,200.00 EUR a month, which comes off at your annual renewal.")))
                .isEqualTo(RejectReason.RENEWAL_SAVING_NOT_CONDITIONAL)
            assertThat(BriefValidator.validate(facts(atRenewalOnly), text(a1 = "7 seats, worth 1,200.00 EUR a month at contract renewal.")))
                .isEqualTo(RejectReason.RENEWAL_SAVING_NOT_CONDITIONAL)
        }
    }

    @Test fun `the template passes the validator and fits, and the prompt asks for what the validator wants`() {
        for (atRenewalOnly in listOf(true, false)) {
            val f = facts(atRenewalOnly)
            val t = TemplateBriefWriter.write(f)
            assertThat(BriefValidator.validate(f, t)).isNull()
            assertThat(t.actions.maxOf { it.body.length }).isLessThanOrEqualTo(BriefValidator.BODY_MAX)
        }
        assertThat(BriefPrompt.SYSTEM).contains("if you renew for fewer licences")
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

    @Test fun `every way of promising a saving before renewal is rejected when savings are realisable at renewal only`() {
        listOf(
            "now", "right now", "Today", "tonight", "tomorrow", "starting tomorrow", "this week", "this month",
            "next week", "next month", "immediately", "immediate savings", "instantly", "an instant saving",
            "right away", "straight away", "straightaway", "at once", "ASAP", "on your next invoice",
            "on your next bill", "from the next billing cycle", "from your next billing period",
        ).forEach { phrase ->
            assertThat(BriefValidator.validate(facts(atRenewalOnly = true), text(a1 = "Release 7 seats $phrase to save 1200 EUR.")))
                .describedAs("body: $phrase").isEqualTo(RejectReason.PROMISES_NOW)
            assertThat(BriefValidator.validate(facts(atRenewalOnly = true), text(headline = "Save 1200 EUR $phrase")))
                .describedAs("headline: $phrase").isEqualTo(RejectReason.PROMISES_NOW)
            assertThat(BriefValidator.validate(facts(atRenewalOnly = false), text(a1 = "Release 7 seats $phrase to save 1200 EUR.")))
                .describedAs("flexible: $phrase").isNull()
        }
    }

    @Test fun `words that merely contain a timing word are not a promise`() {
        listOf(
            "As is known, 7 seats cost 1200 EUR, which can be saved at renewal, if you renew for fewer licences.",
            "7 seats go nowhere and cost 1200 EUR, released at renewal, if you renew for fewer licences.",
            "7 seats cost 1200 EUR; acknowledge them before renewal.",
            "Snowed-under admins: 7 seats cost 1200 EUR, saved at your renewal, if you renew for fewer licences.",
            "7 seats cost 1200 EUR a month, which can be saved at renewal, if you renew for fewer licences.",
            "7 seats cost 1200 EUR. Their instantiation was long ago; release them at renewal, if you renew for fewer licences.",
        ).forEach {
            assertThat(BriefValidator.validate(facts(atRenewalOnly = true), text(a1 = it))).describedAs(it).isNull()
        }
    }

    @Test fun `a monthly figure presented as yearly is rejected`() {
        listOf(
            "7 seats cost 1,200.00 EUR a year.", "7 seats cost 1200 EUR per year.", "7 seats cost 1200 EUR annually.",
            "7 seats cost 1200 EUR yearly.", "7 seats cost 1200 EUR per annum.", "7 seats cost 1200 EUR/year.",
            "7 seats cost 1200 EUR / yr.", "7 seats cost 1200 EUR each year.", "An annual saving of 1200 EUR from 7 seats.",
            "7 seats: 1200 a year.",
        ).forEach {
            assertThat(BriefValidator.validate(facts(), text(a1 = it))).describedAs(it).isEqualTo(RejectReason.NOT_MONTHLY)
        }
        assertThat(BriefValidator.validate(facts(), text(headline = "Save 1200 EUR a year"))).isEqualTo(RejectReason.NOT_MONTHLY)
        // A year in another sentence, or the annual plan, is not the figure's period.
        assertThat(BriefValidator.validate(facts(), text(a1 = "7 seats have been idle for over a year. They cost 1200 EUR a month."))).isNull()
        assertThat(BriefValidator.validate(facts(), text(a1 = "On the annual plan, 7 seats cost 1200 EUR a month."))).isNull()
    }

    @Test fun `a currency other than the tenant's is rejected wherever it appears`() {
        listOf("$1,200.00", "1200 USD", "£1200", "1200 GBP", "1200 dollars", "1200 CHF", "¥1200").forEach {
            assertThat(BriefValidator.validate(facts(), text(a1 = "7 seats cost $it a month."))).describedAs(it).isEqualTo(RejectReason.WRONG_CURRENCY)
        }
        assertThat(BriefValidator.validate(facts(), text(headline = "Up to $1200 to save"))).isEqualTo(RejectReason.WRONG_CURRENCY)
        // The tenant's own currency, in any of its spellings, passes.
        listOf("€1200", "1200 EUR", "1200 euros", "1200 eur").forEach {
            assertThat(BriefValidator.validate(facts(), text(a1 = "7 seats cost $it a month."))).describedAs(it).isNull()
        }
        val usd = BriefFacts(Currency.USD, PlanType.FLEXIBLE, null, false, listOf(
            dormant.copy(figures = listOf(dormant.figures[0], dormant.figures[1].copy(currency = Currency.USD, display = "1200.00 USD"))), admins,
        ))
        assertThat(BriefValidator.validate(usd, text(a1 = "7 seats cost $1,200.00 a month."))).isNull()
        assertThat(BriefValidator.validate(usd, text(a1 = "7 seats cost 1,200.00 EUR a month."))).isEqualTo(RejectReason.WRONG_CURRENCY)
    }

    @Test fun `a money figure that leaves unpriced seats out must say how many`() {
        val partly = facts().copy(actions = listOf(dormant.copy(unpricedSeats = 3), admins))
        assertThat(BriefValidator.validate(partly, text(a1 = "7 inactive seats cost 1,200.00 EUR a month.")))
            .isEqualTo(RejectReason.UNPRICED_NOT_SAID)
        assertThat(BriefValidator.validate(partly, text(a1 = "7 inactive seats cost 1,200.00 EUR a month, 3 of them not priced."))).isNull()
        // The count of unpriced seats is a figure of that action only.
        assertThat(BriefValidator.validate(facts(), text(a1 = "7 inactive seats cost 1,200.00 EUR a month, 3 of them not priced.")))
            .isEqualTo(RejectReason.UNKNOWN_NUMBER)
        // Without the money figure there is no total to qualify.
        assertThat(BriefValidator.validate(partly, text(a1 = "7 inactive seats to review."))).isNull()
    }

    @Test fun `a count or a date part written as money is rejected`() {
        assertThat(BriefValidator.validate(facts(), text(a1 = "7 EUR could be saved on 7 seats."))).isEqualTo(RejectReason.UNKNOWN_NUMBER)
        assertThat(BriefValidator.validate(facts(), text(a1 = "Save €7 on 7 seats; they cost 1200 EUR."))).isEqualTo(RejectReason.UNKNOWN_NUMBER)
        assertThat(BriefValidator.validate(facts(), text(headline = "2 EUR to save"))).isEqualTo(RejectReason.UNKNOWN_NUMBER)
        val withDate = textWithRenewal(
            headline = "Things to act on",
            a1 = "7 inactive seats cost 1,200.00 EUR a month.",
            a2 = "2 admins have no 2-step verification.",
            a3 = "3 seats, about 15 EUR, may go unused.",
        )
        assertThat(BriefValidator.validate(factsWithRenewal(), withDate)).isEqualTo(RejectReason.UNKNOWN_NUMBER)
        assertThat(BriefValidator.validate(factsWithRenewal(), withDate.copy(headline = "2026 EUR at stake"))).isEqualTo(RejectReason.UNKNOWN_NUMBER)
    }
}
