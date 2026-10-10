package com.licencereclaim.api

import com.licencereclaim.api.dto.BriefActionDto
import com.licencereclaim.api.dto.BriefDto
import com.licencereclaim.insight.BriefService
import com.licencereclaim.insight.TemplateBriefWriter
import com.licencereclaim.insight.WrittenBy
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.TenantRepository
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * `GET /api/v1/scans/{id}/brief` (AI insights spec §3.3). 404 for a scan that is FAILED or
 * still running -- unlike other per-scan endpoints, there is no "reconstructed from nothing"
 * fallback for a brief, so this deliberately does not raise [ScanFailedException] (409); a
 * failed scan's result rows are already deleted (Rule 8/[com.licencereclaim.persistence.ScanResultRepository.deleteResults]),
 * so there are no facts to build a brief from at all.
 */
@RestController
class BriefController(
    private val jobs: ScanJobRepository,
    private val tenants: TenantRepository,
    private val briefs: BriefService,
) {
    private val log = LoggerFactory.getLogger(BriefController::class.java)

    @GetMapping("/api/v1/scans/{id}/brief")
    fun brief(@PathVariable id: UUID, http: HttpServletRequest): ResponseEntity<BriefDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val job = jobs.find(tenantId, id) ?: return ResponseEntity.notFound().build()
        if (job.status != ScanStatus.COMPLETE && job.status != ScanStatus.PARTIAL) return ResponseEntity.notFound().build()

        val stored = briefs.briefFor(tenant, job)
        // BriefValidator guarantees one text per action. Should stored text ever diverge from its
        // facts anyway, the facts are still right: serve the template's words for them, not a 500.
        val matches = stored.text.actions.map { it.id }.toSet() == stored.facts.actions.map { it.id }.toSet()
        if (!matches) log.warn("brief text for job {} does not match its actions; serving the template", job.id)
        val text = if (matches) stored.text else TemplateBriefWriter.write(stored.facts)
        val textById = text.actions.associateBy { it.id }
        return ResponseEntity.ok(
            BriefDto(
                jobId = job.id,
                writtenBy = if (matches) stored.writtenBy else WrittenBy.TEMPLATE,
                headline = text.headline,
                actions = stored.facts.actions.map { a ->
                    val t = textById.getValue(a.id)
                    BriefActionDto(a.id, a.kind, t.title, t.body, a.figures, a.link)
                },
            ),
        )
    }
}
