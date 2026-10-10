package com.licencereclaim.billing

import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.ScanStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Spec §3 and §8: 25 vs 26; a tier change after a scan switches the price with no proration. */
class TierSyncTest : BillingTestBase() {

    @Test
    fun `a Small subscriber who grows to 26 moves to Business at the same interval`() {
        val (tenant, _) = tenantWithScan("grew", licensedUsers = 26)
        val sub = subscribe(tenant.googleCustomerId, lookupKey = "wr_small_month")

        assertThat(billing.syncTier(tenant.id)).isTrue()

        assertThat(stripe.priceSwitches).containsExactly(sub.itemId!! to "price_business_month")
        assertThat(accounts.find(tenant.googleCustomerId)!!.priceLookupKey).isEqualTo("wr_business_month")
    }

    @Test
    fun `25 stays Small`() {
        val (tenant, _) = tenantWithScan("stayed", licensedUsers = 25)
        subscribe(tenant.googleCustomerId, lookupKey = "wr_small_month")
        assertThat(billing.syncTier(tenant.id)).isFalse()
        assertThat(stripe.priceSwitches).isEmpty()
    }

    @Test
    fun `a Business subscriber who shrinks to 25 gets the cheaper price too`() {
        val (tenant, _) = tenantWithScan("shrank", licensedUsers = 25)
        val sub = subscribe(tenant.googleCustomerId, lookupKey = "wr_business_year")
        assertThat(billing.syncTier(tenant.id)).isTrue()
        assertThat(stripe.priceSwitches).containsExactly(sub.itemId!! to "price_small_year")
    }

    @Test
    fun `a subscription that is not paying, or a free domain, is left alone`() {
        val (ended, _) = tenantWithScan("endedtier", licensedUsers = 30)
        subscribe(ended.googleCustomerId, status = "incomplete_expired", lookupKey = "wr_small_month")
        val (free, _) = tenantWithScan("freetier", licensedUsers = 30)
        assertThat(billing.syncTier(ended.id)).isFalse()
        assertThat(billing.syncTier(free.id)).isFalse()
        assertThat(stripe.priceSwitches).isEmpty()
    }

    @Test
    fun `a finished scan triggers it`() {
        seedPrices()
        val tenant = tenants.create("C-tier-scan", "tier-scan.test")
        subscribe(tenant.googleCustomerId, lookupKey = "wr_small_month")

        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)

        assertThat(stripe.priceSwitches.map { it.second }).containsExactly("price_business_month")
    }

    @Test
    fun `Stripe down never fails the scan`() {
        seedPrices()
        val tenant = tenants.create("C-tier-down", "tier-down.test")
        subscribe(tenant.googleCustomerId, lookupKey = "wr_small_month")
        stripe.failing = true

        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)

        assertThat(jobs.find(tenant.id, job.id)!!.status).isIn(ScanStatus.COMPLETE, ScanStatus.PARTIAL)
    }
}
