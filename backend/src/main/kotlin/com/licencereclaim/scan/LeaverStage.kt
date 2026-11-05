package com.licencereclaim.scan

import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.persistence.LeaverStorageRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.Tenant
import org.springframework.stereotype.Component
import java.time.LocalDate

/**
 * How much storage each account that cannot sign in still holds (spec 2026-11-05 §5), so that
 * releasing a suspended account's licence can say what to transfer before the account is deleted.
 *
 * Asks only when the roster has a suspended or archived seat, and in a request of its own: one name
 * Google rejects fails a whole request, so this cannot cost another stage its report. Reads a report
 * only when every application has landed, stepping back as [HygieneStage] does. A partial report is
 * never read, and a seat it leaves out is unknown, not empty.
 *
 * There is no "could not check" record: a row is a figure Google gave, and no row is unknown, whether
 * the seat was missing, its value unusable or the report unavailable. Isolated in [ScanOrchestrator]
 * like the other optional stages, so it can never fail a scan.
 */
@Component
class LeaverStage(private val repo: LeaverStorageRepository) {

    fun run(tenant: Tenant, job: ScanJob, client: GoogleWorkspaceClient, reportDate: LocalDate, roster: Roster) {
        val leavers = roster.users.filter { it.suspended || it.archived }
        if (leavers.isEmpty()) return
        val report = (0L..HygieneStage.MAX_DAYS_BACK)
            .asSequence()
            .map { client.getUserUsageReport(reportDate.minusDays(it), PARAMETERS) }
            .firstOrNull { it.hasData }
            ?: return
        val reported = report.rows.associate { it.userId to it.parameters[USED_QUOTA_MB] }
        val known = leavers.mapNotNull { u -> usedMb(reported[u.id])?.let { ReclamationCalculator.seatIdFor(tenant.id, u.id) to it } }.toMap()
        repo.save(tenant.id, job.id, report.date, known)
    }

    /** Null for anything but a whole number of MB, zero or more: a negative figure is not a small one. */
    private fun usedMb(raw: String?): Long? = raw?.trim()?.toLongOrNull()?.takeIf { it >= 0 }

    companion object {
        const val USED_QUOTA_MB = "accounts:used_quota_in_mb"
        val PARAMETERS = listOf(USED_QUOTA_MB)
    }
}
