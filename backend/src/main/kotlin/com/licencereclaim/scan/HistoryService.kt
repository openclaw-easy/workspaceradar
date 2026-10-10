package com.licencereclaim.scan

import com.licencereclaim.history.ChangeEngine
import com.licencereclaim.history.ChangeSet
import com.licencereclaim.history.LineCost
import com.licencereclaim.history.ReleasedLicence
import com.licencereclaim.history.ScanSnapshot
import com.licencereclaim.persistence.HygieneRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import org.springframework.stereotype.Service
import java.util.UUID

/** A tenant's history: the change between its latest two COMPLETE scans, and every licence
 *  released since its first. Built only from COMPLETE scans' persisted results. */
data class TenantHistory(
    val completed: List<ScanJob>,
    val latestChange: ChangeSet?,
    val releasedSinceFirst: List<ReleasedLicence>,
)

@Service
class HistoryService(
    private val jobs: ScanJobRepository,
    private val results: ScanResultRepository,
    private val hygiene: HygieneRepository,
    private val engine: ChangeEngine,
) {

    fun history(tenantId: UUID): TenantHistory {
        val completed = jobs.completed(tenantId)
        val snapshots = completed.map { snapshot(tenantId, it) }
        return TenantHistory(
            completed = completed,
            latestChange = snapshots.takeLast(2).takeIf { it.size == 2 }?.let { (a, b) -> engine.compare(a, b) },
            releasedSinceFirst = engine.releasedSinceFirst(snapshots),
        )
    }

    private fun snapshot(tenantId: UUID, job: ScanJob) = ScanSnapshot(
        jobId = job.id,
        startedAt = job.startedAt ?: error("job ${job.id} has no start time"),
        thresholdDays = job.thresholdDays,
        stateBySeat = results.verdicts(tenantId, job.id).associate { it.seatId to it.state },
        skusBySeat = results.seatLicenceSkus(tenantId, job.id).mapValues { it.value.toSet() },
        costBySeatSku = results.savingsLines(tenantId, job.id).associate {
            (it.seatId to it.skuId) to LineCost(it.monthlyAmount?.minorUnits, it.provenance)
        },
        // Recorded with that scan's hygiene facts (B7), one row per roster account; unknown when
        // the hygiene report could not be read.
        archivedSeats = hygiene.scan(tenantId, job.id)?.takeIf { it.fetched }
            ?.let { hygiene.seats(tenantId, job.id).filter { it.archived }.mapTo(HashSet()) { it.seatId } },
    )
}
