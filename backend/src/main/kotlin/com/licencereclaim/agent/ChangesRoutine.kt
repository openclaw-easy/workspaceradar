package com.licencereclaim.agent

import com.licencereclaim.billing.Entitlement
import com.licencereclaim.persistence.AgentMessageRepository
import com.licencereclaim.persistence.AgentRoutineRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanTrigger
import com.licencereclaim.persistence.Tenant
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration

/**
 * The CHANGES routine (spec §2.4): after a scheduled scan that opened or resolved a finding, one
 * message keyed by that scan. A weekly briefing sent in the last [QUIET_AFTER_WEEKLY] already
 * told the admin, so none then. An admin's own scan sends nothing: they are looking already.
 */
@Component
class ChangesRoutine(
    private val routines: AgentRoutineRepository,
    private val messages: AgentMessageRepository,
    private val composer: BriefingComposer,
    private val entitlement: Entitlement = Entitlement.EVERYONE,
    private val clock: Clock = Clock.systemUTC(),
) : AgentScanHook.Listener {

    override fun scanReconciled(tenant: Tenant, job: ScanJob, result: AfterScanResult) {
        if (job.trigger != ScanTrigger.SCHEDULED) return
        if (result.created.isEmpty() && result.resolved.isEmpty()) return
        val routine = routines.find(tenant.id, RoutineKind.CHANGES)?.takeIf { it.enabled } ?: return
        if (!entitlement.isPaid(tenant)) return
        val lastWeekly = messages.lastSentAt(tenant.id, RoutineKind.WEEKLY_BRIEFING)
        if (lastWeekly != null && lastWeekly.isAfter(clock.instant().minus(QUIET_AFTER_WEEKLY))) return
        composer.compose(tenant, job, RoutineKind.CHANGES, job.id.toString(), routine.recipient, sample = false)
    }

    companion object {
        val QUIET_AFTER_WEEKLY: Duration = Duration.ofDays(2)
    }
}
