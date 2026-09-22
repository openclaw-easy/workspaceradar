package com.licencereclaim.scan

import com.licencereclaim.config.AsyncConfig
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.NoUsageDataException
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.persistence.TenantRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.core.task.TaskExecutor
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.util.UUID

/**
 * Drives one scan end to end: create the job, run the roster stage, then the dormancy stage,
 * and land the job in whatever terminal status the result earns.
 *
 * [start] and [runNow] both funnel through [runPipeline] -- the only difference between them
 * is whether that call happens on [executor] (so the caller gets the QUEUED job back
 * immediately and polls) or inline on the calling thread (so a test can assert on the
 * finished job without racing a background thread). There is exactly one pipeline
 * implementation; nothing about status transitions, error codes or persistence is
 * duplicated between the two entry points.
 */
@Component
class ScanOrchestrator(
    private val tenants: TenantRepository,
    private val jobs: ScanJobRepository,
    private val roster: RosterStage,
    private val dormancy: DormancyStage,
    @Qualifier(AsyncConfig.BEAN_NAME) private val executor: TaskExecutor,
) {
    private val log = LoggerFactory.getLogger(ScanOrchestrator::class.java)

    /** Async: returns the QUEUED job immediately; the pipeline runs on [executor]. */
    fun start(tenantId: UUID, thresholdDays: Int, client: GoogleWorkspaceClient): ScanJob {
        val tenant = requireTenant(tenantId)
        val job = jobs.create(tenantId, thresholdDays)
        executor.execute { runPipeline(tenant, job, client, LocalDate.now()) }
        return job
    }

    /** Synchronous: runs the whole pipeline inline and returns the job in its final status.
     *  For tests, and for any caller that genuinely wants to block on the result. */
    fun runNow(
        tenantId: UUID,
        thresholdDays: Int,
        client: GoogleWorkspaceClient,
        today: LocalDate = LocalDate.now(),
    ): ScanJob {
        val tenant = requireTenant(tenantId)
        val job = jobs.create(tenantId, thresholdDays)
        runPipeline(tenant, job, client, today)
        return jobs.find(tenantId, job.id)!!
    }

    private fun requireTenant(tenantId: UUID): Tenant =
        tenants.find(tenantId) ?: error("no tenant $tenantId")

    private fun runPipeline(tenant: Tenant, job: ScanJob, client: GoogleWorkspaceClient, today: LocalDate) {
        try {
            roster.run(tenant, job, client, today)
            val result = dormancy.run(tenant, job, client, today)

            // COMPLETE requires every sampled date to have actually been fetched; any
            // shortfall is PARTIAL, never silently promoted to COMPLETE. This is exactly the
            // fetchedDates-vs-sampledDates comparison DormancyEngine itself uses to decide
            // Confidence.DEGRADED per verdict, applied here at the job level.
            val status = if (result.fetchedDates.containsAll(result.sampledDates)) {
                ScanStatus.COMPLETE
            } else {
                ScanStatus.PARTIAL
            }
            jobs.markFinished(tenant.id, job.id, status, result.snapshotDate)
        } catch (e: NoUsageDataException) {
            // The single most dangerous failure mode this batch guards against: an empty
            // report must never be read as "no activity". Fails the job outright and, because
            // DormancyStage never reaches its persistence calls when calculate() throws, no
            // dormancy_verdict row exists for this job either.
            log.warn("scan {} for tenant {} failed: no usage data", job.id, tenant.id, e)
            jobs.markFailed(tenant.id, job.id, "NO_USAGE_DATA", e.message)
        } catch (e: Exception) {
            log.error("scan {} for tenant {} failed", job.id, tenant.id, e)
            jobs.markFailed(tenant.id, job.id, "SCAN_ERROR", e.message)
        }
    }
}
