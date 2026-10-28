package com.licencereclaim.agent

import com.licencereclaim.billing.Entitlement
import com.licencereclaim.persistence.AgentRoutineRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanTrigger
import com.licencereclaim.persistence.Tenant
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.LocalDateTime

/**
 * The CHANGES routine (spec §2.4): after a scheduled scan that opened or resolved a finding and
 * whose briefing has something in its changes part, one message keyed by that scan. When the weekly briefing is on and opens within [QUIET_BEFORE_WEEKLY],
 * none: that briefing, built from this same scan, says it moments later. An admin's own scan sends
 * nothing: they are looking already.
 */
@Component
class ChangesRoutine(
    private val routines: AgentRoutineRepository,
    private val composer: BriefingComposer,
    private val entitlement: Entitlement = Entitlement.EVERYONE,
    private val clock: Clock = Clock.systemUTC(),
) : AgentScanHook.Listener {

    override fun scanReconciled(tenant: Tenant, job: ScanJob, result: AfterScanResult) {
        if (job.trigger != ScanTrigger.SCHEDULED) return
        if (result.created.isEmpty() && result.resolved.isEmpty()) return
        val routine = routines.find(tenant.id, RoutineKind.CHANGES)?.takeIf { it.enabled } ?: return
        if (!entitlement.isPaid(tenant)) return
        if (weeklyOpensSoon(tenant)) return
        // A finding opened or resolved is not yet news: only what the briefing's changes part would
        // say is (a NO_2SV row, or a new user who left again, opens findings and changes nothing there).
        if (composer.factsFor(tenant, job, sample = false)?.changes?.empty != false) return
        composer.compose(tenant, job, RoutineKind.CHANGES, job.id.toString(), routine.recipient, sample = false)
    }

    private fun weeklyOpensSoon(tenant: Tenant): Boolean {
        if (routines.find(tenant.id, RoutineKind.WEEKLY_BRIEFING)?.enabled != true) return false
        val local = LocalDateTime.ofInstant(clock.instant(), tenant.timeZone)
        val next = RoutineClock.nextOpens(RoutineKind.WEEKLY_BRIEFING, local) ?: return false
        return Duration.between(local, next) <= QUIET_BEFORE_WEEKLY
    }

    companion object {
        val QUIET_BEFORE_WEEKLY: Duration = Duration.ofHours(24)
    }
}
