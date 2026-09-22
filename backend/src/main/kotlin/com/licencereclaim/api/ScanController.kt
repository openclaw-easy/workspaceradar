package com.licencereclaim.api

import com.licencereclaim.api.dto.MoneyDto
import com.licencereclaim.api.dto.ScanCreateRequestDto
import com.licencereclaim.api.dto.ScanCreatedDto
import com.licencereclaim.api.dto.ScanStatusDto
import com.licencereclaim.auth.GoogleOAuthService
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyEngine
import com.licencereclaim.google.HttpGoogleWorkspaceClient
import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.scan.ScanOrchestrator
import jakarta.servlet.http.HttpSession
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.client.RestClient
import java.util.UUID

/**
 * `POST /api/v1/scans` and `GET /api/v1/scans/{id}` (spec section 10). Every handler resolves
 * `tenantId` off the [HttpSession] via [tenantId] and passes it straight to the repository
 * layer -- no controller here builds SQL, and no controller takes a tenant id from the request.
 *
 * [createScan] builds a fresh [HttpGoogleWorkspaceClient] per request rather than caching one:
 * [GoogleOAuthService.accessToken] deliberately fetches a token per call (see its own KDoc), so
 * there is no long-lived client to reuse in the first place, and the lambda passed as its
 * `accessToken` supplier is not invoked until [com.licencereclaim.scan.ScanOrchestrator]'s
 * pipeline actually runs -- on [com.licencereclaim.config.AsyncConfig]'s executor for [start],
 * never on this request thread, which is what keeps this endpoint's own response fast (the
 * zero-friction promise, CLAUDE.md section 4).
 */
@RestController
@RequestMapping("/api/v1/scans")
class ScanController(
    private val orchestrator: ScanOrchestrator,
    private val tenants: TenantRepository,
    private val jobs: ScanJobRepository,
    private val results: ScanResultRepository,
    private val oauth: GoogleOAuthService,
    private val restClient: RestClient,
) {

    @PostMapping
    fun createScan(
        @RequestBody(required = false) request: ScanCreateRequestDto?,
        session: HttpSession,
    ): ResponseEntity<ScanCreatedDto> {
        val tenantId = session.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val thresholdDays = request?.thresholdDays ?: DormancyEngine.DEFAULT_THRESHOLD_DAYS

        val client = HttpGoogleWorkspaceClient(
            restClient = restClient,
            accessToken = { oauth.accessToken(tenantId) },
            customerId = tenant.googleCustomerId,
        )
        val job = orchestrator.start(tenantId, thresholdDays, client)
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ScanCreatedDto(job.id))
    }

    @GetMapping("/{id}")
    fun getScan(@PathVariable id: UUID, session: HttpSession): ResponseEntity<ScanStatusDto> {
        val tenantId = session.tenantId() ?: return ResponseEntity.status(401).build()
        val job = jobs.find(tenantId, id) ?: return ResponseEntity.notFound().build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.notFound().build()
        return ResponseEntity.ok(job.toDto(results, tenant.currency))
    }
}

private fun ScanJob.toDto(results: ScanResultRepository, currency: Currency): ScanStatusDto {
    val degraded = results.verdicts(tenantId, id).count { it.confidence == Confidence.DEGRADED }
    return ScanStatusDto(
        jobId = id,
        status = status,
        thresholdDays = thresholdDays,
        snapshotDate = usageSnapshotDate,
        seatCount = seatCount,
        committedMonthly = committedMonthlyMinor?.let { MoneyDto(it, currency) },
        unpricedSeatCount = unpricedSeatCount,
        degradedVerdictCount = degraded,
        errorCode = errorCode,
    )
}
