package com.licencereclaim.api

import com.licencereclaim.billing.PaidFeature
import com.licencereclaim.config.BusinessCalendar
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.report.PdfRenderer
import com.licencereclaim.report.ReportFactsLoader
import com.licencereclaim.report.ReportHtml
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * `GET /api/v1/scans/{id}/report.pdf` -- the savings report an admin forwards to whoever
 * approves releasing licences (docs/superpowers/specs/2026-09-28-savings-report-pdf-design.md).
 *
 * Every guard `seats.csv` has, this has too: 401 on a stale session, 404 across tenants, 409 on
 * a [ScanStatus.FAILED] job. It is also a 409 while the scan is still running, because a report
 * with no savings figure has nothing to say. Rendered fresh on every request; nothing stored.
 */
@RestController
class ReportController(
    private val jobs: ScanJobRepository,
    private val tenants: TenantRepository,
    private val loader: ReportFactsLoader,
    private val renderer: PdfRenderer,
    private val calendar: BusinessCalendar,
) {

    @PaidFeature
    @GetMapping("/api/v1/scans/{id}/report.pdf")
    fun report(@PathVariable id: UUID, http: HttpServletRequest): ResponseEntity<ByteArray> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val job = jobs.find(tenantId, id) ?: return ResponseEntity.notFound().build()
        if (job.status == ScanStatus.FAILED) throw ScanFailedException(job.id, job.errorCode)

        val facts = loader.load(tenant, job, calendar.today()) ?: throw ScanInProgressException(job.id, job.status)
        val pdf = renderer.render(ReportHtml.render(facts))

        val domain = tenant.primaryDomain.lowercase().replace(Regex("[^a-z0-9.-]"), "-")
        val filename = "licence-savings-$domain-${job.usageSnapshotDate ?: "unmeasured"}.pdf"
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_TYPE, "application/pdf")
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"$filename\"")
            .body(pdf)
    }
}
