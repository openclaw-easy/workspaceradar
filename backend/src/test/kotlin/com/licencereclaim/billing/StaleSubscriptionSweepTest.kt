package com.licencereclaim.billing

import com.licencereclaim.scan.RetentionScheduler
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.scheduling.annotation.Scheduled
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Stripe retries a webhook for up to three days, then gives up
 * (docs.stripe.com/webhooks#automatic-retries). A lost `deleted` would leave `active` forever,
 * since the entitlement never looks at the period end of an active subscription.
 */
class StaleSubscriptionSweepTest : BillingTestBase() {

    @Autowired lateinit var retention: RetentionScheduler

    private val lastWeek = Instant.now().minus(Duration.ofDays(7)).truncatedTo(ChronoUnit.SECONDS)

    @Test
    fun `a subscription stored active whose period passed, and which Stripe says ended, turns the domain free`() {
        val (tenant, _) = tenantWithScan("lostend", licensedUsers = 3)
        val sub = subscribe(tenant.googleCustomerId, periodEnd = lastWeek)
        stripe.setSubscription(sub.copy(status = "canceled"))
        assertThat(billing.isPaid(tenants.find(tenant.id)!!)).isTrue()

        assertThat(billing.refreshStaleSubscriptions(Instant.now())).isEqualTo(1)

        assertThat(billing.isPaid(tenants.find(tenant.id)!!)).isFalse()
    }

    @Test
    fun `a subscription that renewed while its webhook was lost moves to the new period and stays paid`() {
        val (tenant, _) = tenantWithScan("lostrenewal", licensedUsers = 3)
        val sub = subscribe(tenant.googleCustomerId, periodEnd = lastWeek)
        val next = lastWeek.plus(Duration.ofDays(30))
        stripe.setSubscription(sub.copy(currentPeriodEnd = next))

        billing.refreshStaleSubscriptions(Instant.now())

        assertThat(accounts.find(tenant.googleCustomerId)!!.currentPeriodEnd).isEqualTo(next)
        assertThat(billing.isPaid(tenants.find(tenant.id)!!)).isTrue()
    }

    @Test
    fun `a period still running, or a subscription already ended, is not asked about`() {
        val (running, _) = tenantWithScan("running", licensedUsers = 3)
        subscribe(running.googleCustomerId)
        val (ended, _) = tenantWithScan("alreadyended", licensedUsers = 3)
        subscribe(ended.googleCustomerId, status = "canceled", periodEnd = lastWeek)

        assertThat(billing.refreshStaleSubscriptions(Instant.now())).isZero()

        assertThat(stripe.subscriptionFetches).isEmpty()
    }

    @Test
    fun `Stripe down leaves a paying domain paid, and one failure doesn't stop the rest`() {
        val (down, _) = tenantWithScan("sweepdown", licensedUsers = 3)
        subscribe(down.googleCustomerId, periodEnd = lastWeek)
        stripe.failing = true

        assertThat(billing.refreshStaleSubscriptions(Instant.now())).isZero()
        assertThat(billing.isPaid(tenants.find(down.id)!!)).isTrue()
        stripe.failing = false

        val (missing, _) = tenantWithScan("sweepmissing", licensedUsers = 3)
        val gone = subscribe(missing.googleCustomerId, periodEnd = lastWeek)
        stripe.subscriptions.remove(gone.id)
        val (fine, _) = tenantWithScan("sweepfine", licensedUsers = 3)
        val sub = subscribe(fine.googleCustomerId, periodEnd = lastWeek)
        stripe.setSubscription(sub.copy(status = "canceled"))

        billing.refreshStaleSubscriptions(Instant.now())

        assertThat(accounts.find(fine.googleCustomerId)!!.status).isEqualTo("canceled")
    }

    @Test
    fun `the daily sweep runs it`() {
        val (tenant, _) = tenantWithScan("sweepwired", licensedUsers = 3)
        val sub = subscribe(tenant.googleCustomerId, periodEnd = lastWeek)
        stripe.setSubscription(sub.copy(status = "canceled"))

        retention.refreshStaleSubscriptions()

        assertThat(accounts.find(tenant.googleCustomerId)!!.status).isEqualTo("canceled")
        val schedule = RetentionScheduler::class.java.getMethod("refreshStaleSubscriptions").getAnnotation(Scheduled::class.java)
        assertThat(schedule.fixedDelay).isEqualTo(RetentionScheduler.SWEEP_INTERVAL_MS)
    }
}
