package com.licencereclaim.api

import com.licencereclaim.api.dto.LatestScanDto
import com.licencereclaim.api.dto.MoneyDto
import com.licencereclaim.api.dto.ScanCreateRequestDto
import com.licencereclaim.api.dto.ScanCreatedDto
import com.licencereclaim.api.dto.ScanStatusDto
import com.licencereclaim.auth.GoogleOAuthService
import com.licencereclaim.billing.BillingService
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyEngine
import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanTrigger
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.scan.ScanOrchestrator
import jakarta.servlet.http.HttpServletRequest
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
 * `POST /api/v1/scans`, `GET /api/v1/scans` and `GET /api/v1/scans/{id}` (spec section 10). Every handler resolves
 * `tenantId` off the session via [tenantId] and passes it straight to the repository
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
 * -- it hands [restClient], an access-token supplier and the tenant's customer id to
 * [ScanOrchestrator.startIfIdle], which builds the client one layer down, after the job row
 * exists, so its raw-evidence recorder can be wired to that job's id (see that class's KDoc).
 * The supplier is not invoked until the pipeline actually runs -- on
 * [com.licencereclaim.config.AsyncConfig]'s executor, never on this request thread, which is
 * what keeps this endpoint's own response fast (the zero-friction promise, CLAUDE.md section 4).
 * It is [GoogleOAuthService.accessTokenSource]: one per scan, refreshing once and reusing the
 * token until shortly before it expires (audit B8).
 *
 * **Rate limit.** Admin SDK quota is charged to our one Cloud project, not to each customer,
 * so one tenant scanning back to back would starve every other tenant's first scan -- and a
 * first scan is the zero-friction moment (CLAUDE.md section 4). The reuse window already bounds
 * the normal path to one scan per [reuseWindow] per threshold. The two ways around it are
 * bounded here: a `force` start needs [forceCooldown] since the tenant's last manual start, and
 * no tenant starts more than [dailyManualScans] manual scans in 24 hours, a number normal use
 * never reaches. Both answer 429 with `Retry-After`. Scheduled scans are not counted.
 * Before them, a free tenant's scan is refused with 402 once its free scan is used (billing spec §4.3).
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
    private val billing: BillingService,
    @Value("\${scan.reuse-window:PT30M}") private val reuseWindow: Duration,
    @Value("\${scan.force-cooldown:PT10M}") private val forceCooldown: Duration,
    @Value("\${scan.daily-manual-scans:50}") private val dailyManualScans: Int,
) {

    @PostMapping
    fun createScan(
        @RequestBody(required = false) request: ScanCreateRequestDto?,
        http: HttpServletRequest,
    ): ResponseEntity<ScanCreatedDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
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

        // Billing (spec §4.3): a free tenant gets one completed scan per 30 days. After reuse, which
        // starts nothing (the app asks for a scan on every load), and before the rate limits.
        billing.freeScanBlock(tenant)?.let { throw FreeScanUsedException(it.nextFreeScanAt, it.latestJobId) }

        // A scan already running is answered by startIfIdle below with a 409 naming it, which
        // tells the admin more than a 429 would, and starts nothing either way. A scheduled scan
        // still waiting in its queue is not "running": this request will take its place (see
        // ScanJobRepository.createIfIdle), so it is rate-limited like any other start.
        val running = jobs.inFlight(tenantId)?.takeUnless { it.waitingScheduled }
        if (running == null) enforceRateLimit(tenantId, forced = request?.force == true, now = Instant.now())

        // One scan at a time per tenant (D2). A same-threshold request already got the running
        // job back above; `force` or a different threshold while one runs is a 409 naming it.
        val outcome = orchestrator.startIfIdle(
            tenantId = tenantId,
            thresholdDays = thresholdDays,
            trigger = ScanTrigger.MANUAL,
            clientFor = orchestrator.httpClientFor(restClient, oauth.accessTokenSource(tenantId), tenant.googleCustomerId),
        )
        return when (outcome) {
            is ScanOrchestrator.StartOutcome.Started ->
                ResponseEntity.status(HttpStatus.ACCEPTED).body(ScanCreatedDto(outcome.job.id))
            is ScanOrchestrator.StartOutcome.Busy ->
                throw ScanInProgressException(outcome.inFlight.id, outcome.inFlight.status)
        }
    }

    /**
     * The scan a session may look at when it may not start one: a replaced admin's load is refused its `POST` ([CurrentAdminGuard]),
     * and reads stay open (ruling 37). The newest with a result, else the newest at all; starts nothing. On the collection, so it
     * cannot collide with `/{id}`, which binds a UUID.
     */
    @GetMapping
    fun latestScan(http: HttpServletRequest): ResponseEntity<LatestScanDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        if (tenants.find(tenantId) == null) return ResponseEntity.status(401).build()
        return ResponseEntity.ok(LatestScanDto((jobs.latestFinished(tenantId) ?: jobs.latest(tenantId))?.id))
    }

    @GetMapping("/{id}")
    fun getScan(@PathVariable id: UUID, http: HttpServletRequest): ResponseEntity<ScanStatusDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val job = jobs.find(tenantId, id) ?: return ResponseEntity.notFound().build()
        return ResponseEntity.ok(job.toDto(results, tenant.currency))
    }

    private fun enforceRateLimit(tenantId: UUID, forced: Boolean, now: Instant) {
        val window = Duration.ofDays(1)
        val starts = jobs.manualStartsSince(tenantId, now.minus(window))
        if (forced) {
            val latest = starts.firstOrNull()
            if (latest != null && latest.plus(forceCooldown).isAfter(now)) {
                throw ScanRateLimitedException(secondsUntil(latest.plus(forceCooldown), now))
            }
        }
        if (starts.size >= dailyManualScans) {
            throw ScanRateLimitedException(secondsUntil(starts[dailyManualScans - 1].plus(window), now))
        }
    }

    private fun secondsUntil(then: Instant, now: Instant): Long =
        Duration.between(now, then).seconds.coerceAtLeast(1)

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
