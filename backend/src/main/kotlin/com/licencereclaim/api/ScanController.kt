package com.licencereclaim.api

import com.licencereclaim.api.dto.MoneyDto
import com.licencereclaim.api.dto.ScanCreateRequestDto
import com.licencereclaim.api.dto.ScanCreatedDto
import com.licencereclaim.api.dto.ScanStatusDto
import com.licencereclaim.auth.GoogleOAuthService
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyEngine
import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanTrigger
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.scan.ScanOrchestrator
import jakarta.servlet.http.HttpSession
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.client.RestClient
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * `POST /api/v1/scans` and `GET /api/v1/scans/{id}` (spec section 10). Every handler resolves
 * `tenantId` off the [HttpSession] via [tenantId] and passes it straight to the repository
 * layer -- no controller here builds SQL, and no controller takes a tenant id from the request.
 *
 * [createScan] validates `thresholdDays` itself, before calling [ScanOrchestrator.startIfIdle] at
 * all, and reports a violation as [BadRequestException] -- so the range check a client can
 * trigger is visibly request validation, distinct in *type* from the internal invariants
 * [ApiExceptionHandler] deliberately does not echo to a client (see its own KDoc).
 * [ScanOrchestrator]'s own internal range check still exists as defence in depth for a
 * non-HTTP caller; the HTTP path here never reaches it.
 *
 * [createScan] does not build the [com.licencereclaim.google.HttpGoogleWorkspaceClient] itself
 * -- it hands [restClient], an `accessToken` supplier and the tenant's customer id to
 * [ScanOrchestrator.start], which builds the client one layer down, after the job row exists,
 * so its raw-evidence recorder can be wired to that job's id (see that class's KDoc). The
 * `accessToken` lambda is not invoked until the pipeline actually runs -- on
 * [com.licencereclaim.config.AsyncConfig]'s executor, never on this request thread, which is
 * what keeps this endpoint's own response fast (the zero-friction promise, CLAUDE.md section 4).
 * [GoogleOAuthService.accessToken] deliberately fetches a token per call (see its own KDoc), so
 * there is no long-lived client to build or cache here in the first place.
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
    @Value("\${scan.reuse-window:PT30M}") private val reuseWindow: Duration,
) {

    @PostMapping
    fun createScan(
        @RequestBody(required = false) request: ScanCreateRequestDto?,
        session: HttpSession,
    ): ResponseEntity<ScanCreatedDto> {
        val tenantId = session.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val thresholdDays = validatedThresholdDays(request?.thresholdDays)

        // Quota guard, not a cache: the threshold is validated *first*, so a bad threshold is
        // still a 400 even when a reusable job exists -- reuse must never turn an invalid
        // request into a successful-looking one.
        if (request?.force != true) {
            val reusable = jobs.reusableJob(tenantId, thresholdDays, Instant.now().minus(reuseWindow))
            if (reusable != null) {
                return ResponseEntity.status(HttpStatus.ACCEPTED)
                    .body(ScanCreatedDto(reusable.id, reused = true))
            }
        }

        // One scan at a time per tenant (D2). A same-threshold request already got the running
        // job back above; `force` or a different threshold while one runs is a 409 naming it.
        val outcome = orchestrator.startIfIdle(
            tenantId = tenantId,
            thresholdDays = thresholdDays,
            trigger = ScanTrigger.MANUAL,
            clientFor = orchestrator.httpClientFor(restClient, { oauth.accessToken(tenantId) }, tenant.googleCustomerId),
        )
        return when (outcome) {
            is ScanOrchestrator.StartOutcome.Started ->
                ResponseEntity.status(HttpStatus.ACCEPTED).body(ScanCreatedDto(outcome.job.id))
            is ScanOrchestrator.StartOutcome.Busy ->
                throw ScanInProgressException(outcome.inFlight.id, outcome.inFlight.status)
        }
    }

    @GetMapping("/{id}")
    fun getScan(@PathVariable id: UUID, session: HttpSession): ResponseEntity<ScanStatusDto> {
        val tenantId = session.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val job = jobs.find(tenantId, id) ?: return ResponseEntity.notFound().build()
        return ResponseEntity.ok(job.toDto(results, tenant.currency))
    }

    /** `thresholdDays` is the one piece of request input this whole API validates -- see the
     *  class KDoc for why a violation is [BadRequestException] rather than the range check
     *  [ScanOrchestrator] performs internally. */
    private fun validatedThresholdDays(requested: Int?): Int {
        val value = requested ?: DormancyEngine.DEFAULT_THRESHOLD_DAYS
        if (value !in DormancyEngine.MIN_THRESHOLD_DAYS..DormancyEngine.MAX_THRESHOLD_DAYS) {
            throw BadRequestException(
                "thresholdDays must be between ${DormancyEngine.MIN_THRESHOLD_DAYS} and " +
                    "${DormancyEngine.MAX_THRESHOLD_DAYS}, was $value",
            )
        }
        return value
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
