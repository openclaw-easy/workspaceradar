package com.licencereclaim.agent

import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Ruling 571: the agent's hook runs once, right after a scan is marked finished, and swallows its failures; a deploy or a crash
 * can also stop it before it commits. Rescans are paid only, so without this a free tenant's latest scan could stay unreconciled
 * (Ask's finding-derived answers "not finished") until the next weekly scan, or for good. Every [SWEEP_INTERVAL] this reconciles
 * again each tenant's latest finished scan that has no marker and finished [GRACE] ago, at most [BATCH] per sweep. The hook is
 * safe to run again (a reconcile is keyed by finding, a CHANGES message by scan, the sample briefing claims itself first), and
 * [AgentScanHook.recover] goes ahead only while the scan is still the latest. One tenant's failure never stops the others; logs
 * carry ids only.
 */
@Component
class HookRecoverySweep(
    private val props: AgentProperties,
    private val jobs: ScanJobRepository,
    private val hook: AgentScanHook,
) {
    private val log = LoggerFactory.getLogger(HookRecoverySweep::class.java)

    @Scheduled(fixedDelayString = SWEEP_INTERVAL, initialDelayString = SWEEP_INTERVAL)
    fun sweep() { recover() }

    /** The scans this sweep reconciled (their marker is now set). */
    fun recover(): List<UUID> {
        if (!props.enabled) return emptyList()
        val due = jobs.unreconciledLatest(Instant.now().minus(GRACE), BATCH)
        return due.filter { job ->
            try {
                recoverOne(job).also { ok ->
                    if (ok) log.info("agent hook recovered scan {} tenant {}", job.id, job.tenantId)
                    else log.warn("agent hook recovery did not reconcile scan {} tenant {}", job.id, job.tenantId)
                }
            } catch (e: Exception) {
                log.warn("agent hook recovery failed for scan {} tenant {}: {}", job.id, job.tenantId, e.javaClass.simpleName)
                false
            }
        }.map { it.id }
    }

    /** True when the hook reconciled [job] (it wrote the marker). */
    fun recoverOne(job: ScanJob): Boolean = hook.recover(job.tenantId, job) != null

    companion object {
        /** The hook runs right after `markFinished`; a marker still missing this long after is a failed or stopped hook. */
        val GRACE: Duration = Duration.ofMinutes(5)
        const val BATCH = 20
        const val SWEEP_INTERVAL = "\${agent.hook-recovery-interval-ms:300000}"
    }
}
