package com.licencereclaim.billing

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant

/** Spec §8: every Stripe status × billing on/off × the complimentary list, as one table. */
class EntitlementRulesTest {

    private val now = Instant.parse("2026-11-01T12:00:00Z")
    private val future = now.plus(Duration.ofDays(10))
    private val past = now.minus(Duration.ofDays(1))

    private fun account(status: String?, periodEnd: Instant? = future) =
        BillingAccount("C01", "cus_1", "sub_1", status, "wr_small_month", periodEnd, false, now)

    private val statuses = listOf(
        "active", "trialing", "past_due", "unpaid", "incomplete", "incomplete_expired", "paused", "canceled",
    )

    /** What Stripe's status alone means, with billing on and no complimentary access. */
    private val paidByStatus = mapOf(
        "active" to true, "trialing" to true, "past_due" to true,
        "unpaid" to false, "incomplete" to false, "incomplete_expired" to false, "paused" to false,
        "canceled" to true, // with the period end in the future; see the next test for the past
    )

    @Test
    fun `every status, with billing on or off and with or without complimentary access`() {
        for (status in statuses) for (active in listOf(true, false)) for (complimentary in listOf(true, false)) {
            val expected = !active || complimentary || paidByStatus.getValue(status)
            assertThat(EntitlementRules.isPaid(active, complimentary, account(status), now))
                .describedAs("status=$status active=$active complimentary=$complimentary")
                .isEqualTo(expected)
        }
    }

    @Test
    fun `a canceled subscription is paid until its period ends, and free after`() {
        assertThat(EntitlementRules.isPaid(true, false, account("canceled", future), now)).isTrue()
        assertThat(EntitlementRules.isPaid(true, false, account("canceled", past), now)).isFalse()
        assertThat(EntitlementRules.isPaid(true, false, account("canceled", now), now)).isFalse()
        assertThat(EntitlementRules.isPaid(true, false, account("canceled", null), now)).isFalse()
    }

    @Test
    fun `no account, or an account with no subscription yet, is free while billing is on`() {
        assertThat(EntitlementRules.isPaid(true, false, null, now)).isFalse()
        assertThat(EntitlementRules.isPaid(true, false, account(null), now)).isFalse()
        assertThat(EntitlementRules.isPaid(false, false, null, now)).isTrue()
        assertThat(EntitlementRules.isPaid(true, true, null, now)).isTrue()
    }

    @Test
    fun `the free scan comes back exactly 30 days after the last completed one started`() {
        val day29 = now.minus(Duration.ofDays(29))
        assertThat(EntitlementRules.nextFreeScanAt(day29, now)).isEqualTo(day29.plus(Duration.ofDays(30)))
        assertThat(EntitlementRules.nextFreeScanAt(now.minus(Duration.ofDays(31)), now)).isNull()
        assertThat(EntitlementRules.nextFreeScanAt(now.minus(Duration.ofDays(30)), now)).isNull()
        assertThat(EntitlementRules.nextFreeScanAt(null, now)).isNull()
    }
}
