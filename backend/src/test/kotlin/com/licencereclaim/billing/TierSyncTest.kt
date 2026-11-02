package com.licencereclaim.billing

import com.licencereclaim.api.dto.toDto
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

    /** Terms §4: "the new price applies from your next renewal; the period already paid keeps its price." */
    @Test
    fun `after the switch the plan still states this period's price, and the new one from the renewal, with why`() {
        val (tenant, _) = tenantWithScan("grewshown", licensedUsers = 26)
        val sub = subscribe(tenant.googleCustomerId, lookupKey = "wr_small_month")

        billing.syncTier(tenant.id)
        val dto = billing.status(tenants.find(tenant.id)!!).toDto()

        assertThat(dto.subscribedTier).isEqualTo(Tier.SMALL)
        assertThat(dto.subscribedAmount!!.minorUnits).isEqualTo(500)
        val next = dto.nextPrice!!
        assertThat(next.from).isEqualTo(sub.currentPeriodEnd)
        assertThat(next.amount.minorUnits).isEqualTo(1500)
        assertThat(next.licensedUsers).isEqualTo(26)
    }

    @Test
    fun `a domain that shrinks is told the cheaper price too`() {
        val (tenant, _) = tenantWithScan("shrankshown", licensedUsers = 25)
        subscribe(tenant.googleCustomerId, lookupKey = "wr_business_year")

        billing.syncTier(tenant.id)
        val dto = billing.status(tenants.find(tenant.id)!!).toDto()

        assertThat(dto.subscribedAmount!!.minorUnits).isEqualTo(15000)
        assertThat(dto.nextPrice!!.amount.minorUnits).isEqualTo(5000)
    }

    @Test
    fun `no new price is stated once the renewal has come, while nothing is switched, or for a plan set to end`() {
        val (renewed, _) = tenantWithScan("renewedshown", licensedUsers = 26)
        val sub = subscribe(renewed.googleCustomerId, lookupKey = "wr_small_month")
        billing.syncTier(renewed.id)
        stripe.setSubscription(stripe.subscriptions.getValue(sub.id).copy(currentPeriodEnd = sub.currentPeriodEnd!!.plusSeconds(30 * 86_400)))
        billing.syncSubscription(sub.id, renewed.googleCustomerId)
        val afterRenewal = billing.status(tenants.find(renewed.id)!!).toDto()
        assertThat(afterRenewal.nextPrice).isNull()
        assertThat(afterRenewal.subscribedAmount!!.minorUnits).isEqualTo(1500)

        val (same, _) = tenantWithScan("sameshown", licensedUsers = 3)
        subscribe(same.googleCustomerId, lookupKey = "wr_small_month")
        assertThat(billing.status(tenants.find(same.id)!!).toDto().nextPrice).isNull()

        val (ending, _) = tenantWithScan("endingshown", licensedUsers = 26)
        val endingSub = subscribe(ending.googleCustomerId, lookupKey = "wr_small_month")
        billing.syncTier(ending.id)
        stripe.setSubscription(stripe.subscriptions.getValue(endingSub.id).copy(cancelAtPeriodEnd = true))
        billing.syncSubscription(endingSub.id, ending.googleCustomerId)
        assertThat(billing.status(tenants.find(ending.id)!!).toDto().nextPrice).isNull()
    }

    @Test
    fun `the count is named only while the latest scan explains the new price`() {
        val (tenant, _) = tenantWithScan("nolongerexplained", licensedUsers = 26)
        subscribe(tenant.googleCustomerId, lookupKey = "wr_small_month")
        billing.syncTier(tenant.id)
        seedFinishedScan(jdbc, tenant.id, licensedUsers = 3)

        val dto = billing.status(tenants.find(tenant.id)!!).toDto()

        assertThat(dto.nextPrice!!.amount.minorUnits).isEqualTo(1500)
        assertThat(dto.nextPrice!!.licensedUsers).isNull()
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
