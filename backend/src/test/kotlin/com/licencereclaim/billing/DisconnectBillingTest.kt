package com.licencereclaim.billing

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.licencereclaim.scan.RetentionScheduler
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant

/** Spec §4.7 and §8. */
class DisconnectBillingTest : BillingTestBase() {

    @Autowired lateinit var retention: RetentionScheduler

    private fun disconnect(tenantId: java.util.UUID) =
        mockMvc.delete("/api/v1/tenant") { signedIn(tenantId) }.andExpect { status { isOk() } }

    @Test
    fun `disconnecting a paying domain ends its subscription with the period paid, and keeps the record`() {
        val (tenant, _) = tenantWithScan("leaving", licensedUsers = 3)
        val sub = subscribe(tenant.googleCustomerId)

        disconnect(tenant.id)

        assertThat(stripe.cancelled).containsExactly(sub.id)
        assertThat(tenants.find(tenant.id)).isNull()
        val kept = accounts.find(tenant.googleCustomerId)!!
        assertThat(kept.cancelAtPeriodEnd).isTrue()
        assertThat(kept.status).isEqualTo("active")
    }

    @Test
    fun `reconnecting before the period ends finds the plan still paid`() {
        val (tenant, _) = tenantWithScan("comeback", licensedUsers = 3)
        subscribe(tenant.googleCustomerId)
        disconnect(tenant.id)

        val again = tenants.create(tenant.googleCustomerId, "comeback.test")
        mockMvc.get("/api/v1/billing") { signedIn(again.id) }.andExpect {
            status { isOk() }
            jsonPath("$.paid") { value(true) }
            jsonPath("$.cancelAtPeriodEnd") { value(true) }
        }
    }

    @Test
    fun `Stripe down never blocks the disconnect, and the sweep ends the subscription later`() {
        val (tenant, _) = tenantWithScan("stripedown", licensedUsers = 3)
        val sub = subscribe(tenant.googleCustomerId)
        stripe.failing = true

        mockMvc.delete("/api/v1/tenant") { signedIn(tenant.id) }.andExpect {
            status { isOk() }
            jsonPath("$.dataDeleted") { value(true) }
        }
        assertThat(tenants.find(tenant.id)).isNull()
        assertThat(stripe.cancelled).isEmpty()

        stripe.failing = false
        retention.cancelOrphanedSubscriptions()

        assertThat(stripe.cancelled).containsExactly(sub.id)
        assertThat(billing.cancelOrphans()).isZero()
        assertThat(stripe.cancelled).containsExactly(sub.id)
    }

    @Test
    fun `a payer whose webhook was lost has the subscription Stripe holds ended, though none was stored`() {
        val (tenant, _) = tenantWithScan("lostthenleft", licensedUsers = 3)
        accounts.createIfAbsent(tenant.googleCustomerId, "cus_lostthenleft", Instant.now().minusSeconds(60))
        val sub = stripe.putSubscription("cus_lostthenleft", tenant.googleCustomerId)

        disconnect(tenant.id)

        assertThat(stripe.cancelled).containsExactly(sub.id)
        val kept = accounts.find(tenant.googleCustomerId)!!
        assertThat(kept.stripeSubscriptionId).isEqualTo(sub.id)
        assertThat(kept.cancelAtPeriodEnd).isTrue()
    }

    @Test
    fun `two live subscriptions of one customer (two tabs, both paid) are both ended, and the second is warned about`() {
        val (tenant, _) = tenantWithScan("twotabs", licensedUsers = 3)
        val first = subscribe(tenant.googleCustomerId)
        val second = stripe.putSubscription("cus_${tenant.googleCustomerId}", tenant.googleCustomerId)
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        val logger = LoggerFactory.getLogger(BillingService::class.java) as Logger
        logger.addAppender(appender)

        try {
            disconnect(tenant.id)
        } finally {
            logger.detachAppender(appender)
        }

        assertThat(stripe.cancelled).containsExactlyInAnyOrder(first.id, second.id)
        assertThat(appender.list.filter { it.level == Level.WARN }.map { it.formattedMessage })
            .anyMatch { it.contains("second live subscription") }
    }

    @Test
    fun `the sweep retries a gone domain whose subscription was never stored, and counts only what it ended`() {
        val (tenant, _) = tenantWithScan("sweepnull", licensedUsers = 3)
        accounts.createIfAbsent(tenant.googleCustomerId, "cus_sweepnull", Instant.now().minusSeconds(60))
        val sub = stripe.putSubscription("cus_sweepnull", tenant.googleCustomerId, status = "trialing")
        stripe.failing = true
        disconnect(tenant.id)
        stripe.failing = false
        assertThat(stripe.cancelled).isEmpty()

        assertThat(billing.cancelOrphans()).isEqualTo(1)
        assertThat(billing.cancelOrphans()).isZero()

        assertThat(stripe.cancelled).containsExactly(sub.id)
        assertThat(accounts.find(tenant.googleCustomerId)!!.cancelAtPeriodEnd).isTrue()
    }

    @Test
    fun `the abandoned-domain sweep ends a live subscription that is not being paid`() {
        val (tenant, _) = tenantWithScan("abandonedpayer", licensedUsers = 3)
        val sub = subscribe(tenant.googleCustomerId, status = "paused")
        tenants.backdateAdminSeen(tenant.id, Instant.now().minus(Duration.ofDays(396)))

        retention.disconnectAbandonedTenants()

        assertThat(tenants.find(tenant.id)).isNull()
        assertThat(stripe.cancelled).containsExactly(sub.id)
    }

    @Test
    fun `the abandoned-domain sweep leaves a paying domain alone`() {
        val (tenant, _) = tenantWithScan("stillpaying", licensedUsers = 3)
        subscribe(tenant.googleCustomerId)
        tenants.backdateAdminSeen(tenant.id, Instant.now().minus(Duration.ofDays(800)))

        retention.disconnectAbandonedTenants()

        assertThat(tenants.find(tenant.id)).isNotNull()
        assertThat(stripe.cancelled).isEmpty()
    }

    @Test
    fun `a free domain, or one already ending, has nothing cancelled`() {
        val (free, _) = tenantWithScan("freeleaving", licensedUsers = 3)
        disconnect(free.id)
        val (ending, _) = tenantWithScan("alreadyending", licensedUsers = 3)
        subscribe(ending.googleCustomerId, cancelAtPeriodEnd = true)
        disconnect(ending.id)
        assertThat(stripe.cancelled).isEmpty()
    }

    @Test
    fun `webhook event ids older than 30 days are pruned`() {
        accounts.recordEvent("evt_old", "customer.subscription.updated", Instant.now().minus(Duration.ofDays(31)))
        accounts.recordEvent("evt_new", "customer.subscription.updated", Instant.now())
        retention.pruneStripeEvents()
        assertThat(jdbc.sql("select id from stripe_event").query(String::class.java).list()).containsExactly("evt_new")
    }

    @Test
    fun `an ended account of a disconnected domain is deleted 30 days after its period, not before`() {
        val now = Instant.parse("2026-12-01T00:00:00Z")
        insertAccount("C-gone-old", status = "canceled", periodEnd = now.minus(Duration.ofDays(31)))
        insertAccount("C-gone-recent", status = "canceled", periodEnd = now.minus(Duration.ofDays(29)))
        insertAccount("C-gone-live", status = "active", periodEnd = now.minus(Duration.ofDays(40)))
        insertAccount("C-connected", status = "canceled", periodEnd = now.minus(Duration.ofDays(90)))
        tenants.create("C-connected", "connected.test")

        assertThat(billing.pruneEndedAccounts(now)).isEqualTo(1)

        assertThat(accountIds()).containsExactlyInAnyOrder("C-gone-recent", "C-gone-live", "C-connected")
    }

    @Test
    fun `an old account is never deleted while its Stripe customer still has a live subscription`() {
        val now = Instant.now()
        insertAccount("C-gone-lost", status = null, periodEnd = now.minus(Duration.ofDays(60)))
        val live = stripe.putSubscription("cus_C-gone-lost", "C-gone-lost")
        insertAccount("C-gone-down", status = "canceled", periodEnd = now.minus(Duration.ofDays(60)))

        stripe.failing = true
        assertThat(billing.pruneEndedAccounts(now)).isZero()
        stripe.failing = false
        assertThat(billing.pruneEndedAccounts(now)).isEqualTo(1)

        assertThat(accountIds()).containsExactly("C-gone-lost")
        assertThat(stripe.cancelled).containsExactly(live.id)
    }

    private fun insertAccount(customerId: String, status: String?, periodEnd: Instant) {
        jdbc.sql(
            """insert into billing_account (google_customer_id, stripe_customer_id, stripe_subscription_id, status,
                 price_lookup_key, current_period_end, cancel_at_period_end, stripe_synced_at)
               values (?, ?, ?, ?, 'wr_small_month', ?, false, ?)""",
        ).params(customerId, "cus_$customerId", "sub_$customerId", status, Timestamp.from(periodEnd), Timestamp.from(periodEnd))
            .update()
    }

    private fun accountIds(): List<String> =
        jdbc.sql("select google_customer_id from billing_account").query(String::class.java).list()
}
