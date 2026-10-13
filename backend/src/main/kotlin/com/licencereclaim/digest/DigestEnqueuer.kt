package com.licencereclaim.digest

import com.licencereclaim.config.BusinessCalendar
import com.licencereclaim.persistence.DigestOutboxRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.ScanTrigger
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.scan.HistoryService
import com.licencereclaim.scan.SavingsReader
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * Queues a change digest after a scheduled scan (spec §3). Called by
 * [com.licencereclaim.scan.ScanOrchestrator] once a job is finished; decides everything itself,
 * and never throws: a digest problem must never fail or alter a scan.
 */
@Component
class DigestEnqueuer(
    private val props: DigestProperties,
    private val tenants: TenantRepository,
    private val history: HistoryService,
    private val savings: SavingsReader,
    private val outbox: DigestOutboxRepository,
    private val calendar: BusinessCalendar,
) {
    private val log = LoggerFactory.getLogger(DigestEnqueuer::class.java)

    /** True when a digest was queued for [job]. */
    fun afterScan(tenantId: UUID, job: ScanJob): Boolean = try {
        enqueue(tenantId, job)
    } catch (e: Exception) {
        log.warn("could not queue a change digest for scan {} tenant {}", job.id, tenantId, e)
        false
    }

    private fun enqueue(tenantId: UUID, job: ScanJob): Boolean {
        if (!props.enabled) return false
        if (job.trigger != ScanTrigger.SCHEDULED) return false
        if (job.status != ScanStatus.COMPLETE && job.status != ScanStatus.PARTIAL) return false
        val tenant: Tenant = tenants.find(tenantId) ?: return false
        val recipient = tenant.digestRecipient ?: return false

        // The latest change must end at this very scan: if another scan has completed since,
        // this one is no longer "what just changed".
        val change = history.history(tenantId).latestChange?.takeIf { it.to.jobId == job.id } ?: return false
        val summary = savings.read(tenant, job).summary ?: return false
        val facts = DigestFactsBuilder.build(change, summary, tenant.primaryDomain, calendar.zone) ?: return false

        return outbox.enqueue(tenantId, job.id, recipient, facts).also {
            if (it) log.info("queued a change digest for scan {} tenant {}", job.id, tenantId)
        }
    }
}
