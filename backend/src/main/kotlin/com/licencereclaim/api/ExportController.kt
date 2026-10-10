package com.licencereclaim.api

import com.licencereclaim.billing.PaidFeature
import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SeatRow
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.persistence.TenantRepository
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * `GET /api/v1/scans/{id}/seats.csv` (Task 18) -- the same seat list
 * `GET /api/v1/scans/{id}/seats` serves, as a file an admin can open in a spreadsheet or email
 * around. Built from [ScanResultRepository.seatRows], the exact same query the JSON endpoint
 * uses (see [SeatController]) -- one source of truth for what a seat row *is*, so the two
 * surfaces can never quietly disagree.
 *
 * Every guard [SeatController.seatsForScan] has, this endpoint has too: 401 on a stale
 * session, 409 ([ScanFailedException]) on a [ScanStatus.FAILED] job, 404 across tenants.
 *
 * The leading `# status=... snapshot_date=... plan=...` line is not part of the CSV's column
 * data -- it is the envelope [SeatPageDto][com.licencereclaim.api.dto.SeatPageDto] carries in
 * JSON, restated as a comment line, because a CSV that leaves this application loses every
 * field the JSON response has around it. Without it, a `PARTIAL` job's export -- built on
 * verdicts some of which are [com.licencereclaim.dormancy.Confidence.DEGRADED] -- would look
 * exactly like a confident `COMPLETE` one once detached from the UI and emailed around, which
 * is precisely the CLAUDE.md Risk 1 surface this line exists to close.
 */
@RestController
class ExportController(
    private val jobs: ScanJobRepository,
    private val tenants: TenantRepository,
    private val results: ScanResultRepository,
) {

    @PaidFeature
    @GetMapping("/api/v1/scans/{id}/seats.csv")
    fun seatsCsv(@PathVariable id: UUID, http: HttpServletRequest): ResponseEntity<ByteArray> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val job = jobs.find(tenantId, id) ?: return ResponseEntity.notFound().build()
        if (job.status == ScanStatus.FAILED) throw ScanFailedException(job.id, job.errorCode)

        val total = results.seatRowCount(tenantId, job.id, state = null)
        val rows = results.seatRows(tenantId, job.id, state = null, limit = total, offset = 0)

        val csv = buildString {
            append("# status=${job.status} snapshot_date=${job.usageSnapshotDate ?: ""} plan=${tenant.planType}\n")
            append(HEADER).append('\n')
            rows.forEach { row -> append(csvRow(row, tenant)).append('\n') }
        }

        val filename = "scan-${job.id}-seats.csv"
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_TYPE, "text/csv; charset=UTF-8")
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"$filename\"")
            .body(csv.toByteArray(StandardCharsets.UTF_8))
    }

    private fun csvRow(row: SeatRow, tenant: Tenant): String {
        val currency: Currency? = row.monthlyAmountMinor?.let { tenant.currency }
        val fields = listOf(
            row.primaryEmail,
            row.orgUnitPath,
            row.state.name,
            row.confidence.name,
            row.suspended.toString(),
            row.daysInactive?.toString().orEmpty(),
            row.lastActivityAt?.toString().orEmpty(),
            row.skuIds.joinToString(","),
            row.monthlyAmountMinor?.toString().orEmpty(),
            currency?.name.orEmpty(),
            row.provenance?.name.orEmpty(),
            // Item 10 of the batch-2 fix wave: the file must carry its own qualifiers, same
            // reasoning as the leading "# status=..." line above -- a spreadsheet detached
            // from the UI must not present a partly-priced seat's cost as complete.
            row.unpricedSkuCount.toString(),
        )
        return fields.joinToString(",") { csvEscape(it) }
    }

    private companion object {
        const val HEADER = "primary_email,org_unit_path,state,confidence,suspended,days_inactive," +
            "last_activity_at,sku_ids,monthly_licence_cost_minor,currency,provenance,unpriced_sku_count"
    }
}
