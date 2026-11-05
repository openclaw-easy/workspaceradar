package com.licencereclaim.insight

import com.licencereclaim.insight.TextChecks.matchesAny
import com.licencereclaim.money.Currency
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate

class TextChecksTest {
    @Test fun `an address is an email, a two-step phrase is not`() {
        assertThat(TextChecks.hasEmail("a@b.co")).isTrue()
        assertThat(TextChecks.hasEmail("2-step")).isFalse()
    }

    @Test fun `a number word is caught unless it is part of 2-step`() {
        assertThat(TextChecks.hasNumberWord("two seats")).isTrue()
        assertThat(TextChecks.hasNumberWord("2-step verification")).isFalse()
        assertThat(TextChecks.hasNumberWord("two-step verification")).isFalse()
    }

    @Test fun `promises of an immediate saving and yearly figures are caught`() {
        assertThat(TextChecks.promisesNow("on your next bill")).isTrue()
        assertThat(TextChecks.promisesNow("at renewal")).isFalse()
        assertThat(TextChecks.saysPerYear("per annum")).isTrue()
        assertThat(TextChecks.saysPerYear("a month")).isFalse()
    }

    @Test fun `only the tenant's own currency is allowed`() {
        assertThat(TextChecks.foreignCurrency("$5", Currency.EUR)).isTrue()
        assertThat(TextChecks.foreignCurrency("5 EUR", Currency.EUR)).isFalse()
        assertThat(TextChecks.foreignCurrency("5 GBP", Currency.GBP)).isFalse()
        assertThat(TextChecks.foreignCurrency("no money here", Currency.EUR)).isFalse()
    }

    @Test fun `numbers match under either separator reading`() {
        assertThat("1.200,00" matchesAny setOf(BigDecimal("1200.00"))).isTrue()
        assertThat("1,200.00" matchesAny setOf(BigDecimal("1200.00"))).isTrue()
        assertThat("1,201.00" matchesAny setOf(BigDecimal("1200.00"))).isFalse()
    }

    @Test fun `a date is excused in its written forms but a bare day is not`() {
        val d = TextChecks.dateMentions(LocalDate.of(2027, 3, 1))
        assertThat(d.replace("on 1 March 2027 and March 1st", "")).doesNotContain("2027")
        assertThat(d.containsMatchIn("3 seats")).isFalse()
        assertThat(TextChecks.dateMentions(null).containsMatchIn("1 March 2027")).isFalse()
    }
    @Test fun `a sentence with renewal and a figure or a saving word needs the condition, however it is worded`() {
        for (s in listOf(
            "That is 40.00 EUR a month, which comes off at your annual renewal.",
            "Worth 40.00 EUR a month at contract renewal.",
            "Worth 40.00 at contract renewal.",
            "That is \u20ac40 a month once the contract renews.",
            "It comes off at your annual renewal.",
            "You pay 40.00 EUR a month until the renewal.",
            "Renewal takes 40.00 EUR a month away.",
            "Renewing drops the cost.",
            "The price falls when the plan renews.",
            "It renews cheaper.",
            "That goes away when your annual contract renews.",
        )) {
            assertThat(TextChecks.promisesRenewalSaving(s)).describedAs(s).isTrue()
            assertThat(TextChecks.promisesRenewalSaving("Worth watching. $s Declare your plan.")).describedAs("as one sentence of many: $s").isTrue()
        }
    }

    @Test fun `any accepted form of the condition lets such a sentence pass`() {
        for (s in listOf(
            "That is 40.00 EUR a month at your annual renewal, if you renew for fewer licences.",
            "Worth 40.00 EUR a month at contract renewal if you renew with fewer licenses.",
            "To lower the bill, choose \"Auto-renew my contract with fewer licenses\" under Billing.",
            "Moving would save 40.00 EUR a month at your renewal, if you choose that edition when you renew.",
            "You could move at renewal, if you choose it when you renew.",
            "2 unassigned seats cost 40.00 EUR a month, which you save if you drop them at your renewal on 1 March 2027.",
        )) assertThat(TextChecks.promisesRenewalSaving(s)).describedAs(s).isFalse()
    }

    @Test fun `the condition must be in the sentence that makes the promise`() {
        assertThat(TextChecks.promisesRenewalSaving("Worth 40.00 EUR a month at renewal. Then renew for fewer licences.")).isTrue()
    }

    @Test fun `renewal with no figure and no saving word promises nothing`() {
        for (s in listOf(
            "Your annual plan renews on 2 December 2026.",
            "Renewal in 40 days.",
            "Renewal in 1 day.",
            "60 seats are likely unused by renewal.",
            "Renewal is on 1 March 2027.",
            "3 seats are projected to go unused before your renewal.",
            "Your annual plan renews on 2 December 2026, 30 days after 2 November 2026, the day I wrote this.",
            "Google renews for the user accounts you have that day, so a released account that still exists may still count: check before renewal.",
        )) assertThat(TextChecks.promisesRenewalSaving(s)).describedAs(s).isFalse()
    }

    @Test fun `the templates' own renewal sentences pass, in every form they take`() {
        val date = LocalDate.of(2027, 3, 1)
        val sentences = PlanType.entries.flatMap { plan ->
            val f = com.licencereclaim.agent.BriefingFixtures.everything(plan, date)
            listOfNotNull(com.licencereclaim.agent.BriefingTemplate.qualifier(f), com.licencereclaim.agent.BriefingTemplate.renewalNote(f), com.licencereclaim.agent.BriefingTemplate.renewalLead(f)) +
                com.licencereclaim.agent.BriefingTemplate.write(f).leads.values +
                com.licencereclaim.agent.ProposalText.release(false, "90", "Business Standard", 1380, Currency.EUR, plan, date) +
                com.licencereclaim.agent.ProposalText.release(true, null, "Business Standard", 1380, Currency.EUR, plan, null)
        } + listOf(
            com.licencereclaim.savings.SavingsLabels.atRenewal(date, date.minusDays(1)),
            com.licencereclaim.savings.SavingsLabels.atRenewal(null, date),
            // Ruling 123: an edition move and unassigned seats state the condition their own way.
            "Moving to Business Starter would save 40.00 EUR a month at your renewal on 1 March 2027, if you choose that edition when you renew.",
            "Moving to Business Starter would save 40.00 EUR a month (on an annual plan, from renewal, if you choose that edition when you renew).",
            "On your annual plan you can move to Business Starter at renewal on 1 March 2027, if you choose it when you renew.",
            "On Flexible you could move to Business Starter now; on an annual plan, at renewal, if you choose it when you renew.",
            "2 licences are bought and not assigned, 40.00 EUR a month if you drop them at your renewal on 1 March 2027.",
            "1 licence is bought and not assigned, 20.00 EUR a month if you drop it at your renewal.",
        )
        for (s in sentences) assertThat(TextChecks.promisesRenewalSaving(s)).describedAs(s).isFalse()
    }
}
