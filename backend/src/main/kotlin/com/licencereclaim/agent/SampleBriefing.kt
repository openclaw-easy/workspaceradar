package com.licencereclaim.agent

import com.licencereclaim.persistence.AgentRoutineRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanTrigger
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.persistence.TenantRepository
import org.springframework.stereotype.Component

/**
 * The one free sample briefing (spec §3.6): after an admin's own finished scan, COMPLETE or
 * PARTIAL, to the connected admin's address, once per tenant, and never when a routine is
 * already on (that admin gets the real thing). It never names a seat, whatever the names-in-email
 * setting: nobody asked for this email. Once-only is claimed before queueing, so a failure loses
 * the sample rather than ever sending two.
 */
@Component
class SampleBriefing(
    private val tenants: TenantRepository,
    private val routines: AgentRoutineRepository,
    private val credentials: CredentialRepository,
    private val composer: BriefingComposer,
) : AgentScanHook.Listener {

    override fun scanReconciled(tenant: Tenant, job: ScanJob, result: AfterScanResult) {
        if (job.trigger != ScanTrigger.MANUAL) return
        if (tenant.sampleBriefingSentAt != null) return
        if (routines.list(tenant.id).any { it.enabled }) return
        val adminEmail = credentials.adminEmail(tenant.id)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return
        if (!tenants.markSampleBriefingSent(tenant.id)) return
        composer.compose(tenant, job, RoutineKind.WEEKLY_BRIEFING, SAMPLE_PERIOD, adminEmail, sample = true)
    }

    companion object {
        const val SAMPLE_PERIOD = "sample"
    }
}
