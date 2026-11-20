package com.licencereclaim.scan

import com.licencereclaim.google.AuthorizedApps
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.StorageBands
import com.licencereclaim.persistence.AuthorizedAppRow
import com.licencereclaim.persistence.CustomerReportRecord
import com.licencereclaim.persistence.CustomerReportRepository
import com.licencereclaim.persistence.JobNoLongerInFlightException
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.Tenant
import org.springframework.stereotype.Component
import java.time.LocalDate

/**
 * Spec 2026-11-20 §6, §7: the customer report's storage bands and third-party app list, two requests of their own, each walking
 * back up to [EXTRA_DAYS] days on its own while Google has no data for the date (as [EditionStage] does). Isolated in
 * [ScanOrchestrator] like the other optional stages: it never fails a scan, writes no verdict, figure or price, and either read
 * failing leaves the other. Domain counts and app names only: nobody's own storage figure, and never who granted an app.
 */
@Component
class CustomerReportStage(private val repo: CustomerReportRepository) {

    fun run(tenant: Tenant, job: ScanJob, client: GoogleWorkspaceClient, reportDate: LocalDate) {
        val bands = walkBack(reportDate, { it.reason == NO_REPORT_DATA }) { safely({ client.getCustomerStorageBands(it) }) { e -> StorageBands.unavailable(e) } }
        val apps = walkBack(reportDate, { it.reason == NO_REPORT_DATA }) { safely({ client.getAuthorizedApps(it) }) { e -> AuthorizedApps.unavailable(e) } }
        repo.save(
            tenant.id, job.id,
            CustomerReportRecord(
                bandsState = bands.state, bandsReportDate = bands.reportDate, bandsUnavailableReason = bands.reason,
                usersQuotaLt50 = bands.lt50, usersQuota50To80 = bands.ge50lt80, usersQuotaGe80 = bands.ge80,
                appsState = apps.state, appsReportDate = apps.reportDate, appsUnavailableReason = apps.reason, appsTruncated = apps.truncated,
            ),
            apps.apps.map { AuthorizedAppRow(it.name, it.users) },
        )
    }

    /** The read could not run: both unknown on this scan, never "no apps" or "nobody near full". */
    fun recordUnavailable(tenant: Tenant, job: ScanJob, reason: String) {
        repo.save(tenant.id, job.id, CustomerReportRecord.unread(reason), emptyList())
    }

    private fun <T> walkBack(from: LocalDate, noData: (T) -> Boolean, read: (LocalDate) -> T): T {
        var answer = read(from)
        var back = 0L
        while (noData(answer) && back < EXTRA_DAYS) {
            back++
            answer = read(from.minusDays(back))
        }
        return answer
    }

    /** A client that breaks the never-throws contract costs this read only, never the other one. */
    private fun <T> safely(read: () -> T, failed: (String) -> T): T = try {
        read()
    } catch (e: JobNoLongerInFlightException) {
        throw e
    } catch (e: Exception) {
        failed(READ_ERROR)
    }

    companion object {
        const val EXTRA_DAYS = 2L
        private const val NO_REPORT_DATA = "NO_REPORT_DATA"
        private const val READ_ERROR = "READ_ERROR"
    }
}
