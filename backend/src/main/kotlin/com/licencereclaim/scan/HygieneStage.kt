package com.licencereclaim.scan

import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.hygiene.HygieneEngine
import com.licencereclaim.persistence.HygieneRepository
import com.licencereclaim.persistence.HygieneScanRecord
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.Tenant
import org.springframework.stereotype.Component
import java.time.LocalDate

/**
 * Account hygiene for one scan (docs/FEATURES.md, Batch 4 feature 4): one extra Accounts usage
 * report, on the date the dormancy verdicts were measured, for the seven hygiene parameters.
 * Like [AiSeatStage] it runs inside its own try/catch in [ScanOrchestrator], so it can never fail
 * a scan, and every outcome is recorded -- "could not check" included.
 */
@Component
class HygieneStage(
    private val engine: HygieneEngine,
    private val repo: HygieneRepository,
) {

    fun run(tenant: Tenant, job: ScanJob, client: GoogleWorkspaceClient, reportDate: LocalDate, roster: Roster) {
        val report = client.getUserUsageReport(reportDate, HygieneEngine.PARAMETERS)
        // An empty report is Google not having the data, not a domain with nothing to report.
        if (!report.hasData) {
            recordUnavailable(tenant, job, "NO_REPORT_DATA", reportDate)
            return
        }
        fun seatId(userId: String) = ReclamationCalculator.seatIdFor(tenant.id, userId)
        val seats = engine.judge(
            tenant.id, ReclamationCalculator::seatIdFor, roster.users.map { seatId(it.id) }, report,
            suspended = roster.users.filter { it.suspended }.mapTo(HashSet()) { seatId(it.id) },
            archived = roster.users.filter { it.archived }.mapTo(HashSet()) { seatId(it.id) },
            directoryAdmin = roster.users.mapNotNull { u -> u.isAdmin?.let { seatId(u.id) to it } }.toMap(),
        )
        repo.save(tenant.id, job.id, HygieneScanRecord(true, null, reportDate), seats)
    }

    fun recordUnavailable(tenant: Tenant, job: ScanJob, reason: String, reportDate: LocalDate? = null) {
        repo.save(tenant.id, job.id, HygieneScanRecord(false, reason, reportDate), emptyList())
    }
}
