package com.licencereclaim.scan

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.savings.SavingsEngine
import com.licencereclaim.savings.SavingsSummary
import com.licencereclaim.savings.SeatSavings
import org.springframework.stereotype.Component
import java.time.Instant

/** What [SavingsReader.read] found. [summary] is null until dormancy has run. */
data class SavingsReading(
    val summary: SavingsSummary?,
    val degradedVerdictCount: Int,
    val pricedAt: Instant?,
    val lastLoginMisleadingCount: Int,
    /** Of [degradedVerdictCount], the seats that did get a verdict: the rest are in the summary's unknown count. */
    val judgedOnIncompleteEvidence: Int = 0,
)

/**
 * Rebuilds a scan's [SavingsSummary] from its persisted rows, exactly as
 * [com.licencereclaim.scan.DormancyStage] computed it at scan time -- rather than persisting a
 * second, potentially-diverging copy of the summary itself.
 *
 * One implementation for every surface that shows the figure (the dashboard's
 * `GET /savings` and the PDF report), so the two can never quietly disagree about the number
 * an approver is asked to act on. The caller handles [ScanStatus.FAILED] first: a failed
 * job's result rows are deleted, and it has no figure to read.
 */
@Component
class SavingsReader(
    private val results: ScanResultRepository,
    private val savingsEngine: SavingsEngine,
) {

    fun read(tenant: Tenant, job: ScanJob): SavingsReading {
        val verdicts = results.verdicts(tenant.id, job.id)
        val degradedCount = verdicts.count { it.confidence == Confidence.DEGRADED }

        if (job.status != ScanStatus.COMPLETE && job.status != ScanStatus.PARTIAL) {
            return SavingsReading(summary = null, degradedCount, pricedAt = null, lastLoginMisleadingCount = 0)
        }

        val licencesBySeat = results.savingsLines(tenant.id, job.id).groupBy { it.seatId }
        val seats = verdicts.map { SeatSavings(it, licencesBySeat[it.seatId].orEmpty()) }
        return SavingsReading(
            summary = savingsEngine.summarise(seats, tenant.planType, tenant.renewalDate, tenant.currency),
            degradedVerdictCount = degradedCount,
            pricedAt = results.maxPricedAt(tenant.id, job.id),
            lastLoginMisleadingCount = results.lastLoginMisleadingCount(tenant.id, job.id),
            judgedOnIncompleteEvidence = verdicts.count { it.confidence == Confidence.DEGRADED && it.state != DormancyState.UNKNOWN },
        )
    }
}
