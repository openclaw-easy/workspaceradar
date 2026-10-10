package com.licencereclaim.billing

import com.licencereclaim.scan.RetentionScheduler
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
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
        assertThat(accounts.orphanedLive()).isEmpty()
    }

    @Test
    fun `a free domain, or one already ending, asks nothing of Stripe`() {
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

        assertThat(accounts.pruneEnded(now.minus(BillingAccountRepository.ENDED_RETENTION))).isEqualTo(1)

        assertThat(accountIds()).containsExactlyInAnyOrder("C-gone-recent", "C-gone-live", "C-connected")
    }

    private fun insertAccount(customerId: String, status: String, periodEnd: Instant) {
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
