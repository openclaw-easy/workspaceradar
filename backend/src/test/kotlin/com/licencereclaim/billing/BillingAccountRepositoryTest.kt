package com.licencereclaim.billing

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.ScanTrigger
import com.licencereclaim.persistence.TenantRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Duration
import java.time.Instant

class BillingAccountRepositoryTest : PostgresTestBase() {

    @Autowired lateinit var accounts: BillingAccountRepository
    @Autowired lateinit var tenants: TenantRepository
    @Autowired lateinit var jobs: ScanJobRepository
    @Autowired lateinit var results: ScanResultRepository
    @Autowired lateinit var jdbc: JdbcClient

    private val t0 = Instant.parse("2026-10-10T10:00:00Z")

    private fun sub(id: String = "sub_1", status: String = "active", key: String = "wr_small_month", cancel: Boolean = false) =
        StripeSubscription(id, "cus_1", status, "si_1", "price_sm", key, Instant.parse("2026-11-09T00:00:00Z"), cancel, "C01")

    @Test
    fun `the first checkout's customer is kept, and a second create changes nothing`() {
        val first = accounts.createIfAbsent("C01", "cus_1", t0)
        val second = accounts.createIfAbsent("C01", "cus_2", t0.plusSeconds(5))
        assertThat(second).isEqualTo(first)
        assertThat(second.stripeCustomerId).isEqualTo("cus_1")
        assertThat(second.status).isNull()
        assertThat(accounts.findByStripeCustomer("cus_1")?.googleCustomerId).isEqualTo("C01")
    }

    @Test
    fun `a subscription is stored, and an older fetch never overwrites a newer one`() {
        assertThat(accounts.storeSubscription("C01", sub(status = "active"), t0.plusSeconds(10))).isTrue()
        assertThat(accounts.storeSubscription("C01", sub(status = "incomplete"), t0.plusSeconds(5))).isFalse()
        val stored = accounts.find("C01")!!
        assertThat(stored.status).isEqualTo("active")
        assertThat(stored.priceLookupKey).isEqualTo("wr_small_month")
        assertThat(stored.currentPeriodEnd).isEqualTo(Instant.parse("2026-11-09T00:00:00Z"))
        assertThat(stored.stripeSyncedAt).isEqualTo(t0.plusSeconds(10))

        assertThat(accounts.storeSubscription("C01", sub(status = "past_due", cancel = true), t0.plusSeconds(20))).isTrue()
        assertThat(accounts.find("C01")!!.status).isEqualTo("past_due")
        assertThat(accounts.find("C01")!!.cancelAtPeriodEnd).isTrue()
    }

    @Test
    fun `an event id is recorded once, and old ones are pruned`() {
        assertThat(accounts.recordEvent("evt_1", "customer.subscription.updated", t0)).isTrue()
        assertThat(accounts.recordEvent("evt_1", "customer.subscription.updated", t0.plusSeconds(1))).isFalse()
        accounts.recordEvent("evt_old", "customer.subscription.created", t0.minus(Duration.ofDays(31)))
        assertThat(accounts.pruneEvents(t0.minus(Duration.ofDays(30)))).isEqualTo(1)
        assertThat(accounts.recordEvent("evt_1", "x", t0)).isFalse()
    }

    @Test
    fun `a live subscription whose domain is gone is an orphan, unless it already ends`() {
        tenants.create("C-connected", "connected.test")
        accounts.storeSubscription("C-connected", sub(id = "sub_a").copy(customerId = "cus_a"), t0)
        accounts.storeSubscription("C-gone", sub(id = "sub_b").copy(customerId = "cus_b"), t0)
        accounts.storeSubscription("C-gone-ending", sub(id = "sub_c", cancel = true).copy(customerId = "cus_c"), t0)
        accounts.storeSubscription("C-gone-ended", sub(id = "sub_d", status = "canceled").copy(customerId = "cus_d"), t0)
        assertThat(accounts.orphanedLive().map { it.googleCustomerId }).containsExactly("C-gone")
    }

    @Test
    fun `licensed users are distinct seats holding a licence in that scan`() {
        val tenant = tenants.create("C-count", "count.test")
        val job = seedFinishedScan(jdbc, tenant.id, licensedUsers = 3, unlicensedUsers = 2, licencesPerUser = 2)
        assertThat(results.licensedUserCount(tenant.id, job)).isEqualTo(3)
    }

    @Test
    fun `the last completed manual scan ignores failures and scheduled scans`() {
        val tenant = tenants.create("C-last", "last.test")
        val day = Duration.ofDays(1)
        seedFinishedScan(jdbc, tenant.id, 1, ScanStatus.COMPLETE, ScanTrigger.MANUAL, t0.minus(day.multipliedBy(5)))
        seedFinishedScan(jdbc, tenant.id, 1, ScanStatus.PARTIAL, ScanTrigger.MANUAL, t0.minus(day.multipliedBy(4)))
        seedFinishedScan(jdbc, tenant.id, 1, ScanStatus.FAILED, ScanTrigger.MANUAL, t0.minus(day.multipliedBy(3)), errorCode = "SCAN_ABANDONED")
        seedFinishedScan(jdbc, tenant.id, 1, ScanStatus.COMPLETE, ScanTrigger.SCHEDULED, t0.minus(day.multipliedBy(2)))
        assertThat(jobs.lastCompletedManualStart(tenant.id)).isEqualTo(t0.minus(day.multipliedBy(4)))
        assertThat(jobs.lastCompletedManualStart(tenants.create("C-none", "none.test").id)).isNull()
    }

    @Test
    fun `the tables survive a tenant's deletion`() {
        val tenant = tenants.create("C-survive", "survive.test")
        accounts.storeSubscription("C-survive", sub(), t0)
        tenants.delete(tenant.id)
        assertThat(accounts.find("C-survive")).isNotNull()
        assertThat(jdbc.sql("select count(*) from billing_account").query(Int::class.java).single()).isEqualTo(1)
    }
}
