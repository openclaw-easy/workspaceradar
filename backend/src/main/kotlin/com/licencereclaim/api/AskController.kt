package com.licencereclaim.api

import com.licencereclaim.api.dto.toDto
import com.licencereclaim.ask.AskQuestion
import com.licencereclaim.ask.AskService
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.TenantRepository
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * Spec 2026-11-20 §3: one question about the tenant's newest finished scan. Under the agent's base, so `AgentApiGuard` makes
 * it 404 while the agent is off. The tenant is the session's and nothing else's. Not `@PaidFeature`: the one paid question
 * answers LOCKED for a free tenant, with nothing of its domain.
 */
@RestController
@RequestMapping(AgentController.BASE)
class AskController(
    private val tenants: TenantRepository,
    private val jobs: ScanJobRepository,
    private val ask: AskService,
) {
    private val log = LoggerFactory.getLogger(AskController::class.java)

    @GetMapping("/ask/{question}")
    fun ask(@PathVariable question: String, @RequestParam(required = false) jobId: String?, http: HttpServletRequest): ResponseEntity<Any> {
        val tenant = http.tenantId()?.let(tenants::find) ?: return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        // Drive sharing spec §7.2: a question whose gate is off for the tenant does not exist.
        val hidden = ask.hiddenQuestions(tenant)
        val q = AskQuestion.parse(question)?.takeIf { it !in hidden } ?: return ResponseEntity.notFound().build()
        // Ruling 296: missing is the client's mistake; malformed names no scan.
        val raw = jobId?.trim()?.takeIf { it.isNotEmpty() } ?: return ResponseEntity.badRequest().body(mapOf("error" to "JOB_ID_REQUIRED"))
        val id = runCatching { UUID.fromString(raw) }.getOrNull() ?: return ResponseEntity.notFound().build()
        val job = jobs.find(tenant.id, id)?.takeIf { it.status == ScanStatus.COMPLETE || it.status == ScanStatus.PARTIAL }
            ?: return ResponseEntity.notFound().build()
        // Spec §1.1: answers are about the newest finished scan only; findings are current state.
        val latest = jobs.latestFinished(tenant.id)
        if (latest != null && latest.id != job.id) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(mapOf("reason" to NOT_LATEST_SCAN, "latestJobId" to latest.id))
        }
        val paid = ask.isPaid(tenant)
        val scan = ask.scanOf(tenant, job)
        val answer = ask.answer(tenant, job, q, scan, paid)
        // Spec §3: the demand signal the owner's AI decision needs; ids and an enum only.
        log.info("ask answered question={} state={} tenant={}", q, answer.state, tenant.id)
        return ResponseEntity.ok(answer.toDto(scan, paid, hidden))
    }

    companion object {
        const val NOT_LATEST_SCAN = "NOT_LATEST_SCAN"
    }
}
