package com.licencereclaim.agent

import com.licencereclaim.billing.Entitlement
import com.licencereclaim.persistence.Tenant
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/** Switches the weekly briefing on at a domain's first paid subscription (spec 2026-11-07 §1.1). */
@Component
class WeeklyOnUpgrade(private val props: AgentProperties, private val entitlement: Entitlement, private val routines: RoutineSwitch) {
    private val log = LoggerFactory.getLogger(WeeklyOnUpgrade::class.java)

    /** Never throws: a failure here must not fail the checkout sync or Home. */
    fun maybeEnable(tenant: Tenant, sessionEmail: String?): Boolean = runCatching {
        // The cheap check first: Home asks on every visit, and any existing row (on or an explicit off) ends the question.
        props.enabled && !routines.hasWeeklyRow(tenant) && entitlement.paidBySubscription(tenant) && routines.enableOnUpgrade(tenant, sessionEmail)
    }.onFailure { log.warn("tenant {}: weekly briefing not switched on at upgrade", tenant.id, it) }.getOrDefault(false)
}
