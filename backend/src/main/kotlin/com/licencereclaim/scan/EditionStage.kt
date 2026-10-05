package com.licencereclaim.scan

import com.licencereclaim.google.CustomerStorage
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.persistence.EditionScanRecord
import com.licencereclaim.persistence.EditionScanRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.Tenant
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * The facts the edition check needs (docs/FEATURES.md, feature 15): the domain's pooled storage on
 * the date the verdicts were measured -- or up to [EXTRA_DAYS] earlier, since the customer report can
 * lag the per-user one -- and whether Vault was used in the last 180 days. Isolated in
 * [ScanOrchestrator] like the other optional stages: it never fails a scan, and unknown stays unknown.
 */
@Component
class EditionStage(private val repo: EditionScanRepository) {

    fun run(tenant: Tenant, job: ScanJob, client: GoogleWorkspaceClient, reportDate: LocalDate, today: LocalDate) {
        var storage: CustomerStorage = client.getCustomerStorage(reportDate)
        var tries = 0
        while (!storage.fetched && storage.unavailableReason == "NO_REPORT_DATA" && tries < EXTRA_DAYS) {
            tries++
            storage = client.getCustomerStorage(reportDate.minusDays(tries.toLong()))
        }
        val end = today.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)
        val vault = client.hasVaultActivity(end.minus(VAULT_WINDOW), end)
        repo.save(
            tenant.id, job.id,
            EditionScanRecord(
                storageFetched = storage.fetched,
                storageReportDate = storage.reportDate,
                usedMb = storage.usedMb?.takeIf { storage.fetched },
                totalMb = storage.totalMb?.takeIf { storage.fetched },
                storageUnavailableReason = storage.unavailableReason?.takeIf { !storage.fetched },
                vaultUsed = vault,
            ),
        )
    }

    fun recordUnavailable(tenant: Tenant, job: ScanJob, reason: String) {
        repo.save(tenant.id, job.id, EditionScanRecord(false, null, null, null, reason, null))
    }

    companion object {
        const val EXTRA_DAYS = 2
        val VAULT_WINDOW: Duration = Duration.ofDays(180)
    }
}
