package com.licencereclaim.agent

import com.licencereclaim.insight.RejectReason
import com.licencereclaim.money.Currency
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class BriefingValidatorTest {
    private val annual = BriefingFixtures.priced()
    private val flexible = BriefingFixtures.priced(PlanType.FLEXIBLE)

    private fun withLead(f: BriefingFacts, lead: String, headline: String = "Idle seats") =
        BriefingValidator.validate(f, BriefingText(headline, mapOf(BriefingPart.NUMBER to lead)))

    @Test fun `accepts the template`() {
        assertThat(BriefingValidator.validate(annual, BriefingTemplate.write(annual))).isNull()
    }

    @Test fun `rejects an unknown number`() = assertThat(withLead(annual, "7 seats are idle.")).isEqualTo(RejectReason.UNKNOWN_NUMBER)

    @Test fun `accepts a known number and a known amount`() {
        assertThat(withLead(annual, "60 seats cost 916.90 EUR a month.")).isNull()
        assertThat(withLead(annual, "60 seats cost 916,90 EUR a month.")).isNull()
    }

    @Test fun `a count beside a currency is not money`() {
        assertThat(withLead(annual, "90 EUR a month on 60 seats.")).isEqualTo(RejectReason.UNKNOWN_NUMBER)
        assertThat(withLead(annual, "EUR 90 a month on 60 seats.")).isEqualTo(RejectReason.UNKNOWN_NUMBER)
        assertThat(withLead(annual, "916.90 EUR a month on 60 seats.")).isNull()
    }

    @Test fun `a domain with digits or a number word does not trip the checks`() {
        for (d in listOf("acme24.com", "ten.example")) {
            val f = BriefingFixtures.domain(d)
            assertThat(withLead(f, "60 seats at $d cost 916.90 EUR a month.", "What changed on $d")).describedAs(d).isNull()
        }
        assertThat(withLead(annual, "7 seats at example.test.")).isEqualTo(RejectReason.UNKNOWN_NUMBER)
    }

    @Test fun `now in a headline is rejected on annual only`() {
        assertThat(withLead(annual, "60 seats are idle.", "Save 916.90 EUR a month now")).isEqualTo(RejectReason.PROMISES_NOW)
        assertThat(withLead(flexible, "60 seats are idle.", "Save 916.90 EUR a month now")).isNull()
    }

    @Test fun `a bare day that matches the scan date is not excused`() {
        assertThat(withLead(annual, "14 seats are idle.")).isEqualTo(RejectReason.UNKNOWN_NUMBER)
        assertThat(withLead(annual, "21 seats are idle.")).isEqualTo(RejectReason.UNKNOWN_NUMBER)
    }

    @Test fun `the worst-case template lead fits`() {
        val e = BriefingFixtures.everything()
        val f = e.copy(proposals = List(5) { BriefingFixtures.proposal().copy(id = java.util.UUID.randomUUID()) }, openProposalCount = 1130, idleIgnored = 12)
        val t = BriefingTemplate.write(f)
        assertThat(t.leads.values.maxOf { it.length }).isLessThanOrEqualTo(BriefingValidator.LEAD_MAX)
        assertThat(BriefingValidator.validate(f, BriefingTemplate.write(f.stable()))).isNull()
    }

    @Test fun `rejects a blank headline or a blank lead`() {
        assertThat(withLead(annual, "60 seats cost 916.90 EUR a month.", "   ")).isEqualTo(RejectReason.BLANK_OR_BROKEN)
        assertThat(withLead(annual, "  ")).isEqualTo(RejectReason.BLANK_OR_BROKEN)
    }

    @Test fun `rejects a line break, which would reach the email's subject`() {
        assertThat(withLead(annual, "60 seats cost 916.90 EUR a month.", "Idle seats\nBcc: x")).isEqualTo(RejectReason.BLANK_OR_BROKEN)
        assertThat(withLead(annual, "60 seats cost 916.90 EUR a month.", "Idle seats\r")).isEqualTo(RejectReason.BLANK_OR_BROKEN)
        assertThat(withLead(annual, "60 seats\ncost 916.90 EUR a month.")).isEqualTo(RejectReason.BLANK_OR_BROKEN)
    }

    @Test fun `every figure is monthly, so a week, a quarter or a day is rejected like a year`() {
        for (period in listOf("per week", "a week", "each week", "/week", "weekly", "per quarter", "a quarter", "quarterly", "per day", "a day", "daily")) {
            assertThat(withLead(flexible, "You are paying 916.90 EUR $period for 60 seats.")).describedAs(period).isEqualTo(RejectReason.NOT_MONTHLY)
        }
        assertThat(withLead(flexible, "You are paying 916.90 EUR a month for 60 seats.")).isNull()
    }

    @Test fun `with seats it could not judge, the model may not call it all clear`() {
        val partial = annual.copy(unknownSeats = 3)
        for (claim in listOf("Nothing needs your attention", "All clear", "All clear this week", "Nothing to do", "Everything looks fine", "No action needed")) {
            assertThat(withLead(partial, "60 seats cost 916.90 EUR a month.", claim)).describedAs(claim).isEqualTo(RejectReason.CLAIMS_ALL_CLEAR)
        }
        assertThat(withLead(annual, "60 seats cost 916.90 EUR a month.", "Nothing needs your attention")).isNull()
        assertThat(withLead(partial, "3 of the seats could not be judged; 60 cost 916.90 EUR a month.")).isNull()
        assertThat(withLead(annual.copy(degradedSeats = 7), "7 seats rest on incomplete data; 60 cost 916.90 EUR a month.")).isNull()
        assertThat(withLead(annual.copy(idleSuspended = 5), "5 are suspended and 55 unused; 60 cost 916.90 EUR a month.")).isNull()
    }

    @Test fun `a count of days to renewal is not the model's to give`() {
        val f = BriefingFixtures.everything()
        assertThat(BriefingValidator.validate(f, BriefingText("Idle seats", mapOf(
            BriefingPart.NUMBER to "60 seats cost 916.90 EUR a month; 2 could not be priced.", BriefingPart.CHANGES to "Some changes.",
            BriefingPart.WATCH to "Renewal in 40 days.",
        )))).isEqualTo(RejectReason.UNKNOWN_NUMBER)
    }

    @Test fun `rejects an email`() = assertThat(withLead(annual, "Ask bob@example.test about 60 seats.")).isEqualTo(RejectReason.EMAIL)

    @Test fun `rejects a number word`() = assertThat(withLead(annual, "Sixty seats are idle.")).isEqualTo(RejectReason.UNKNOWN_NUMBER)

    @Test fun `rejects another currency`() = assertThat(withLead(annual, "That is $916.90 a month.")).isEqualTo(RejectReason.WRONG_CURRENCY)

    @Test fun `rejects a yearly framing`() = assertThat(withLead(annual, "That is 916.90 EUR per year.")).isEqualTo(RejectReason.NOT_MONTHLY)

    @Test fun `rejects now on an annual plan but not on flexible`() {
        assertThat(withLead(annual, "You could save 916.90 EUR a month now.")).isEqualTo(RejectReason.PROMISES_NOW)
        assertThat(withLead(flexible, "You could save 916.90 EUR a month now.")).isNull()
    }

    @Test fun `rejects a missing or an extra part`() {
        assertThat(BriefingValidator.validate(annual, BriefingText("h", emptyMap()))).isEqualTo(RejectReason.MISSING_ID)
        assertThat(BriefingValidator.validate(annual, BriefingText("h", mapOf(BriefingPart.NUMBER to "x", BriefingPart.WATCH to "y"))))
            .isEqualTo(RejectReason.UNKNOWN_ID)
    }

    @Test fun `rejects a clean tenant's text that invents a part`() {
        assertThat(BriefingValidator.validate(BriefingFixtures.empty(), BriefingText("h", mapOf(BriefingPart.NUMBER to "x"))))
            .isEqualTo(RejectReason.UNKNOWN_ID)
    }

    @Test fun `rejects too long text`() {
        assertThat(withLead(annual, "a".repeat(BriefingValidator.LEAD_MAX + 1))).isEqualTo(RejectReason.TOO_LONG)
        assertThat(withLead(annual, "ok", "h".repeat(BriefingValidator.HEADLINE_MAX + 1))).isEqualTo(RejectReason.TOO_LONG)
    }

    @Test fun `a lead that leaves out the unpriced count is rejected`() {
        val f = BriefingFixtures.unpricedOnly()
        assertThat(withLead(f, "Some seats are idle.")).isEqualTo(RejectReason.UNPRICED_NOT_SAID)
        assertThat(withLead(f, "3 seats are idle and none could be priced.")).isNull()
        assertThat(BriefingValidator.validate(f, BriefingText("h", mapOf(BriefingPart.CHANGES to "x")))).isNotNull()
    }

    @Test fun `accepts the renewal date written out on an annual tenant`() {
        assertThat(withLead(annual, "The saving can apply only at renewal on 1 March 2027, if you renew for fewer licences.")).isNull()
        assertThat(withLead(annual, "Renewal is on 1 March 2027 and 3 seats are idle.")).isEqualTo(RejectReason.UNKNOWN_NUMBER)
    }

    @Test fun `a saving tied to renewal without the condition is rejected, in the headline too`() {
        for (flat in listOf(
            "The saving applies at renewal on 1 March 2027.",
            "It comes off the bill from your renewal.",
            "You will save 916.90 EUR a month at renewal.",
            "That money comes back on renewal.",
            "It lands when you renew.",
            "You could save 916.90 EUR a month if you renew.",
        )) {
            assertThat(withLead(annual, flat)).describedAs(flat).isEqualTo(RejectReason.RENEWAL_SAVING_NOT_CONDITIONAL)
        }
        assertThat(withLead(annual, "60 seats are idle.", "Save 916.90 EUR a month at renewal")).isEqualTo(RejectReason.RENEWAL_SAVING_NOT_CONDITIONAL)
    }

    @Test fun `the condition has to be in the sentence that makes the promise`() {
        assertThat(withLead(annual, "You will save 916.90 EUR a month at renewal. Renew for fewer licences.")).isEqualTo(RejectReason.RENEWAL_SAVING_NOT_CONDITIONAL)
        assertThat(withLead(annual, "You could save 916.90 EUR a month at renewal, if you renew for fewer licenses.")).isNull()
    }

    @Test fun `the condition applies whatever the plan, since a plan changes nothing about what renewal needs`() {
        val unknown = BriefingFixtures.priced(PlanType.UNKNOWN)
        assertThat(withLead(unknown, "On an annual plan the saving applies at renewal.")).isEqualTo(RejectReason.RENEWAL_SAVING_NOT_CONDITIONAL)
        assertThat(withLead(unknown, "It depends on your plan: on an annual plan, at renewal if you renew for fewer licences.")).isNull()
        assertThat(withLead(flexible, "The saving comes at renewal.")).isEqualTo(RejectReason.RENEWAL_SAVING_NOT_CONDITIONAL)
    }

    @Test fun `money tied to renewal in a wording no list would hold is rejected, on either plan`() {
        for (f in listOf(annual, flexible)) {
            val minor = f.idle.monthlyMinor!!
            val amount = com.licencereclaim.money.MoneyText.grouped(minor)
            assertThat(withLead(f, "That is $amount EUR a month, which comes off at your annual renewal.")).isEqualTo(RejectReason.RENEWAL_SAVING_NOT_CONDITIONAL)
            assertThat(withLead(f, "Worth $amount EUR a month at contract renewal.")).isEqualTo(RejectReason.RENEWAL_SAVING_NOT_CONDITIONAL)
        }
    }

    @Test fun `a mention of renewal that promises no saving is not touched`() {
        assertThat(withLead(annual, "Your plan renews on 1 March 2027.")).isNull()
        assertThat(withLead(annual, "60 seats are likely unused by renewal.")).isNull()
        assertThat(withLead(annual, "Renewal is on 1 March 2027.")).isNull()
    }

    @Test fun `the template passes on every plan, and the prompt asks for what the validator wants`() {
        for (plan in PlanType.entries) {
            val f = BriefingFixtures.priced(plan)
            assertThat(BriefingValidator.validate(f, BriefingTemplate.write(f))).describedAs(plan.name).isNull()
        }
        assertThat(com.licencereclaim.insight.BriefingPrompt.SYSTEM).contains("can apply only at renewal").contains("if you renew for fewer licences").doesNotContain("the saving applies at renewal")
    }

    @Test fun `accepts the comparison scan's date`() {
        val f = BriefingFixtures.everything()
        val t = BriefingTemplate.write(f.stable())
        assertThat(t.leads.getValue(BriefingPart.CHANGES)).contains("14 October 2026")
        assertThat(BriefingValidator.validate(f, t)).isNull()
    }

    @Test fun `the ignored count and the proposals are not the model's to say`() {
        val f = BriefingFixtures.withIgnored(3)
        assertThat(withLead(f, "60 seats are idle, 3 of them you've asked me to ignore.")).isEqualTo(RejectReason.UNKNOWN_NUMBER)
        assertThat(withLead(f, "60 seats are idle.")).isNull()
        val e = BriefingFixtures.everything()
        val withPropose = BriefingTemplate.write(e.stable()).let { it.copy(leads = it.leads + (BriefingPart.PROPOSE to "1 proposal for you to decide.")) }
        assertThat(BriefingValidator.validate(e, withPropose)).isEqualTo(RejectReason.UNKNOWN_ID)
        assertThat(BriefingValidator.validate(e, BriefingTemplate.write(e.stable()))).isNull()
        // The open count moves with every decision too: the model never sees it, so it may not write it.
        val many = BriefingFixtures.priced().copy(proposals = BriefingFixtures.manyProposals(113).proposals, openProposalCount = 113)
        assertThat(withLead(many, "60 seats are idle and 113 proposals wait.")).isEqualTo(RejectReason.UNKNOWN_NUMBER)
        assertThat(BriefingValidator.validate(many, BriefingTemplate.write(many.stable()))).isNull()
    }

    @Test fun `on a GBP tenant euros are rejected`() {
        val f = BriefingFixtures.priced(currency = Currency.GBP)
        assertThat(withLead(f, "916.90 EUR a month.")).isEqualTo(RejectReason.WRONG_CURRENCY)
    }

    @Test fun `a date alone does not excuse a count on a tenant with no renewal`() {
        val f = BriefingFixtures.priced(renewalDate = null)
        assertThat(withLead(f, "Renewal is on 1 March 2027.")).isEqualTo(RejectReason.UNKNOWN_NUMBER)
    }
}
