package com.licencereclaim.agent

import com.licencereclaim.billing.Entitlement
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.Tenant
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/** Switches the weekly briefing on at a domain's first paid subscription (spec 2026-11-07 §1.1). */
@Component
class WeeklyOnUpgrade(
    private val props: AgentProperties,
    private val entitlement: Entitlement,
    private val routines: RoutineSwitch,
    private val credentials: CredentialRepository,
) {
    private val log = LoggerFactory.getLogger(WeeklyOnUpgrade::class.java)

    /**
     * Never throws: a failure here must not fail the checkout sync or Home. Home is a GET that no write guard covers, so
     * only the connected admin's own session switches it on, addressed to the connected admin's address: a session of an
     * admin since replaced writes nothing (the same rule as [ProposalDecisionService.isReplaced]).
     */
    fun maybeEnable(tenant: Tenant, sessionEmail: String?): Boolean = runCatching {
        // The cheap check first: Home asks on every visit, and any existing row (on or an explicit off) ends the question.
        if (!props.enabled || routines.hasWeeklyRow(tenant)) return@runCatching false
        val session = sessionEmail?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return@runCatching false
        val current = credentials.adminEmail(tenant.id)?.trim()?.lowercase()
        if (current != null && current != session) return@runCatching false
        entitlement.paidBySubscription(tenant) && routines.enableOnUpgrade(tenant, current ?: session)
    }.onFailure { log.warn("tenant {}: weekly briefing not switched on at upgrade", tenant.id, it) }.getOrDefault(false)
}
