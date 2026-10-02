package com.licencereclaim.digest

import com.licencereclaim.money.Currency
import com.licencereclaim.savings.PlanType
import com.licencereclaim.savings.SavingsLabels
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.UUID

class DigestEmailTest {

    private val today = LocalDate.of(2026, 9, 28)
    private val links = DigestEmail.Links(history = "https://app.test/?view=history", unsubscribe = "https://app.test/digest/unsubscribe?t=abc")

    private fun facts(
        dormant: DigestAmount = DigestAmount(3, 4080, 0, true),
        released: DigestAmount = DigestAmount(0, null, 0, false),
        plan: PlanType = PlanType.FLEXIBLE,
        renewal: LocalDate? = null,
        now: Long? = 418_000,
        atRenewal: Long? = null,
        figureEstimated: Boolean = true,
        domain: String = "example.test",
    ) = DigestFacts(
        jobId = UUID.randomUUID(), primaryDomain = domain, currency = Currency.EUR,
        previousScanOn = LocalDate.of(2026, 9, 21), scanOn = LocalDate.of(2026, 9, 28),
        becameDormant = dormant, released = released, planType = plan, renewalDate = renewal,
        realisableNowMinor = now, realisableAtRenewalMinor = atRenewal, figureEstimated = figureEstimated,
    )

    private fun render(f: DigestFacts, optedIn: LocalDate? = LocalDate.of(2026, 9, 1)) =
        DigestEmail.render(f, "admin@example.test", optedIn, links, today)

    @Test
    fun `the subject names what changed and the domain`() {
        assertThat(DigestEmail.subject(facts())).isEqualTo("3 seats became dormant on example.test")
        assertThat(DigestEmail.subject(facts(dormant = DigestAmount(0, null, 0, false), released = DigestAmount(1, 1380, 0, false))))
            .isEqualTo("1 licence released on example.test")
        assertThat(DigestEmail.subject(facts(dormant = DigestAmount(1, 680, 0, false), released = DigestAmount(2, 2760, 0, false))))
            .isEqualTo("1 seat became dormant, 2 licences released on example.test")
    }

    @Test
    fun `the body states each change with its money, estimates marked and explained`() {
        val text = render(facts(released = DigestAmount(2, 2760, 0, false))).text

        assertThat(text).contains("Since the scan on 21 September 2026, the scan on 28 September 2026 found:")
        assertThat(text).contains("3 seats became dormant — costing 40.80 EUR a month*.")
        assertThat(text).contains("2 licences were released from dormant seats — they cost 27.60 EUR a month while idle.")
        assertThat(text).contains("In total, as of this scan:\n\nReleasable this month: 4,180.00 EUR*.")
        assertThat(text).contains("* Estimated, in whole or in part, from Google's published list price")
        assertThat(text).contains(SavingsLabels.listPriceNote(PlanType.FLEXIBLE))
    }

    @Test
    fun `the list-price note follows the plan, and an annual plan is not told it is overstated`() {
        val annual = render(facts(plan = PlanType.ANNUAL_COMMITMENT, renewal = LocalDate.of(2027, 3, 31), now = null, atRenewal = 418_000)).text
        assertThat(annual).contains(SavingsLabels.listPriceNote(PlanType.ANNUAL_COMMITMENT)).doesNotContain("overstate")
        val unknown = render(facts(plan = PlanType.UNKNOWN, atRenewal = 418_000)).text
        assertThat(unknown).contains(SavingsLabels.listPriceNote(PlanType.UNKNOWN))
    }

    @Test
    fun `a released licence is never described as money saved`() {
        val text = render(facts(released = DigestAmount(2, 2760, 0, false))).text.lowercase()
        assertThat(text).doesNotContain("saved").doesNotContain("saving")
    }

    @Test
    fun `unpriced licences are counted rather than silently left out`() {
        val partly = render(facts(dormant = DigestAmount(2, 1360, 1, false), figureEstimated = false)).text
        assertThat(partly).contains("2 seats became dormant — costing 13.60 EUR a month, 1 licence not priced.")

        val none = render(facts(dormant = DigestAmount(1, null, 2, false), figureEstimated = false)).text
        assertThat(none).contains("1 seat became dormant (2 licences not priced).")
    }

    @Test
    fun `the releasable figures follow the plan, exactly like the dashboard`() {
        val annual = render(facts(plan = PlanType.ANNUAL_COMMITMENT, renewal = LocalDate.of(2027, 3, 31), now = null, atRenewal = 418_000)).text
        assertThat(annual).contains("Releasable at renewal (31 March 2027): 4,180.00 EUR*.").doesNotContain("Releasable this month")

        val unknown = render(facts(plan = PlanType.UNKNOWN, atRenewal = 418_000)).text
        assertThat(unknown).contains("Releasable this month, if you're on the Flexible plan: 4,180.00 EUR*.")
        assertThat(unknown).contains("Releasable at renewal (renewal date unknown): 4,180.00 EUR*.")
    }

    @Test
    fun `a missing figure is a dash, never zero, and declared-only figures carry no star`() {
        val text = render(facts(dormant = DigestAmount(1, 680, 0, false), now = null, figureEstimated = false)).text
        assertThat(text).contains("Releasable this month: —.")
        assertThat(text).doesNotContain("*").doesNotContain("0.00 EUR")
    }

    @Test
    fun `every email says why it was sent, links to History, and can be stopped in one click`() {
        val email = render(facts())

        assertThat(email.to).isEqualTo("admin@example.test")
        assertThat(email.text).contains("switched on change emails for example.test on 1 September 2026")
        assertThat(email.text).contains("See what changed: https://app.test/?view=history")
        assertThat(email.text).contains("Stop these emails: https://app.test/digest/unsubscribe?t=abc")
        assertThat(email.html).contains("href=\"https://app.test/?view=history\"").contains("href=\"https://app.test/digest/unsubscribe?t=abc\"")
        assertThat(email.headers).containsEntry("List-Unsubscribe", "<https://app.test/digest/unsubscribe?t=abc>")
        assertThat(email.headers).containsEntry("List-Unsubscribe-Post", "List-Unsubscribe=One-Click")
        assertThat(render(facts(), optedIn = null).text).contains("switched on change emails for example.test.")
    }

    @Test
    fun `the html escapes what it repeats`() {
        val html = render(facts(domain = "a&b<c>.test")).html
        assertThat(html).contains("a&amp;b&lt;c&gt;.test").doesNotContain("a&b<c>")
    }
}
