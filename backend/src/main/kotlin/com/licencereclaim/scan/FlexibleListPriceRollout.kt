package com.licencereclaim.scan

import com.licencereclaim.persistence.ListPricesSeeded
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.pricing.ListPricePlan
import com.licencereclaim.savings.PlanType
import org.slf4j.LoggerFactory
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component

/**
 * When the seeder inserts Flexible list prices, reprices every kept scan of every tenant that
 * declared FLEXIBLE.
 *
 * Stored figures are frozen at scan time. Without this, a Flexible tenant scanned before the
 * Flexible rows existed (2026-10-10) would keep its annual-rate figures until its next scan,
 * while every screen, the PDF and the email already said "Google's Flexible-plan list price".
 * Only tenants on FLEXIBLE are touched: nobody else is priced at those rows.
 *
 * Runs once per new set of Flexible rows -- the seeder publishes only when a row was actually
 * inserted, so a restart does nothing. A failure for one tenant is logged and does not stop the
 * others or the application: that tenant's figures stay at the annual rate (the lower one,
 * never an overstatement) until its next scan reprices them.
 */
@Component
class FlexibleListPriceRollout(
    private val tenants: TenantRepository,
    private val recompute: SavingsRecomputeService,
) {

    private val log = LoggerFactory.getLogger(FlexibleListPriceRollout::class.java)

    @EventListener
    fun on(event: ListPricesSeeded) {
        if (ListPricePlan.FLEXIBLE !in event.plans) return
        val ids = tenants.idsOnPlan(PlanType.FLEXIBLE)
        ids.forEach { tenantId ->
            try {
                recompute.repriceAllKept(tenantId)
            } catch (e: RuntimeException) {
                log.error("could not reprice tenant {} at the new Flexible list prices; its next scan will", tenantId, e)
            }
        }
        log.info("repriced {} Flexible tenant(s) at the new Flexible list prices", ids.size)
    }
}
