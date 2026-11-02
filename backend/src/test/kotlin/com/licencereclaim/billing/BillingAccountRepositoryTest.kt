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
    fun `the period's price survives a price switch, and moves on when the period does`() {
        val end = Instant.parse("2026-11-09T00:00:00Z")
        accounts.storeSubscription("C01", sub(key = "wr_small_month"), t0)
        assertThat(accounts.find("C01")!!.periodPriceLookupKey).isEqualTo("wr_small_month")

        accounts.storeSubscription("C01", sub(key = "wr_business_month"), t0.plusSeconds(10))
        assertThat(accounts.find("C01")!!.priceLookupKey).isEqualTo("wr_business_month")
        assertThat(accounts.find("C01")!!.periodPriceLookupKey).isEqualTo("wr_small_month")

        accounts.storeSubscription("C01", sub(key = "wr_business_month").copy(currentPeriodEnd = end.plus(Duration.ofDays(30))), t0.plusSeconds(20))
        assertThat(accounts.find("C01")!!.periodPriceLookupKey).isEqualTo("wr_business_month")
    }

    @Test
    fun `a new subscription starts its own period's price`() {
        accounts.storeSubscription("C01", sub(id = "sub_1", key = "wr_small_month"), t0)
        accounts.storeSubscription("C01", sub(id = "sub_2", key = "wr_business_year"), t0.plusSeconds(10))
        assertThat(accounts.find("C01")!!.periodPriceLookupKey).isEqualTo("wr_business_year")
    }

    /** A row from before V30 has no period price: the price it held until now is what the period was billed at. */
    @Test
    fun `a row stored before the column existed takes its old price as the period's`() {
        accounts.storeSubscription("C01", sub(key = "wr_small_month"), t0)
        jdbc.sql("update billing_account set period_price_lookup_key = null where google_customer_id = 'C01'").update()

        accounts.storeSubscription("C01", sub(key = "wr_business_month"), t0.plusSeconds(10))

        assertThat(accounts.find("C01")!!.periodPriceLookupKey).isEqualTo("wr_small_month")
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
    fun `every account of a gone domain is swept, whatever its status, even with no subscription stored`() {
        tenants.create("C-connected", "connected.test")
        accounts.storeSubscription("C-connected", sub(id = "sub_a").copy(customerId = "cus_a"), t0)
        accounts.storeSubscription("C-gone", sub(id = "sub_b").copy(customerId = "cus_b"), t0)
        accounts.storeSubscription("C-gone-ending", sub(id = "sub_c", cancel = true).copy(customerId = "cus_c"), t0)
        accounts.storeSubscription("C-gone-ended", sub(id = "sub_d", status = "canceled").copy(customerId = "cus_d"), t0)
        accounts.storeSubscription("C-gone-trialing", sub(id = "sub_e", status = "trialing").copy(customerId = "cus_e"), t0)
        accounts.storeSubscription("C-gone-pastdue", sub(id = "sub_f", status = "past_due").copy(customerId = "cus_f"), t0)
        accounts.createIfAbsent("C-gone-nosub", "cus_g", t0)

        assertThat(accounts.ofGoneDomains().map { it.googleCustomerId }).containsExactly(
            "C-gone", "C-gone-ended", "C-gone-ending", "C-gone-nosub", "C-gone-pastdue", "C-gone-trialing",
        )
        val noSub = accounts.ofGoneDomains().single { it.googleCustomerId == "C-gone-nosub" }
        assertThat(noSub.stripeSubscriptionId).isNull()
        assertThat(noSub.stripeCustomerId).isEqualTo("cus_g")
    }

    @Test
    fun `prune candidates are ended or never-paid accounts of gone domains past the cutoff, and a reconnected one is never deleted`() {
        accounts.storeSubscription("C-old-ended", sub(id = "sub_a", status = "canceled").copy(customerId = "cus_a", currentPeriodEnd = t0.minus(Duration.ofDays(40))), t0)
        accounts.createIfAbsent("C-old-nosub", "cus_b", t0.minus(Duration.ofDays(40)))
        accounts.storeSubscription("C-old-live", sub(id = "sub_c", status = "past_due").copy(customerId = "cus_c", currentPeriodEnd = t0.minus(Duration.ofDays(40))), t0)
        accounts.createIfAbsent("C-new-nosub", "cus_d", t0)

        assertThat(accounts.endedOfGoneDomains(t0.minus(Duration.ofDays(30))).map { it.googleCustomerId })
            .containsExactly("C-old-ended", "C-old-nosub")

        tenants.create("C-old-nosub", "back.test")
        assertThat(accounts.deleteOfGoneDomain("C-old-nosub")).isFalse()
        assertThat(accounts.deleteOfGoneDomain("C-old-ended")).isTrue()
        assertThat(accounts.find("C-old-nosub")).isNotNull()
        assertThat(accounts.find("C-old-ended")).isNull()
    }

    @Test
    fun `licensed users are distinct seats holding a licence in that scan`() {
        val tenant = tenants.create("C-count", "count.test")
        val job = seedFinishedScan(jdbc, tenant.id, licensedUsers = 3, unlicensedUsers = 2, licencesPerUser = 2)
        assertThat(results.licensedUserCount(tenant.id, job)).isEqualTo(3)
    }

    @Test
    fun `licensed users count only that scan of that tenant, and a suspended user holding a licence counts`() {
        val tenant = tenants.create("C-scoped", "scoped.test")
        val older = seedFinishedScan(jdbc, tenant.id, licensedUsers = 7)
        val latest = seedFinishedScan(jdbc, tenant.id, licensedUsers = 4)
        val other = tenants.create("C-neighbour", "neighbour.test")
        seedFinishedScan(jdbc, other.id, licensedUsers = 9)
        jdbc.sql(
            """update seat set suspended = true
               where id = (select seat_id from seat_licence where scan_job_id = ? order by seat_id limit 1)""",
        ).param(latest).update()

        assertThat(results.licensedUserCount(tenant.id, latest)).isEqualTo(4)
        assertThat(results.licensedUserCount(tenant.id, older)).isEqualTo(7)
        assertThat(results.licensedUserCount(other.id, latest)).isZero()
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
