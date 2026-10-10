package com.licencereclaim.api

import com.licencereclaim.api.dto.FreeScanUsedDto
import com.licencereclaim.api.dto.ScanFailedDto
import com.licencereclaim.billing.BillingReasons
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.TenantMismatchException
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import java.time.Instant
import java.util.UUID

/**
 * Thrown by a controller that resolved a job and found it [ScanStatus.FAILED] before it ever
 * tried to build a savings figure from it. Task 15 deletes a failed job's result rows before
 * marking it failed, so there is nothing behind such a job to summarise -- reconstructing a
 * [com.licencereclaim.api.dto.SavingsDto] from its (empty) verdicts would produce a real-looking
 * zero rather than the failure it actually is. [ApiExceptionHandler] maps this to 409, carrying
 * [errorCode] so the client can show why, rather than a bare empty result. Also thrown by the
 * seat-list endpoint for the same reason -- see [com.licencereclaim.api.SeatController].
 */
class ScanFailedException(val jobId: UUID, val errorCode: String?) :
    RuntimeException("scan $jobId is FAILED ($errorCode) -- no savings figure exists for it")

/**
 * `POST /api/v1/scans` while a scan is already running for the tenant (decision D2,
 * 2026-09-27): one scan at a time. [jobId] is the running one, so the client can attach to it
 * instead of starting a second full domain scan against Google's quota.
 */
class ScanInProgressException(val jobId: UUID, val status: ScanStatus) :
    RuntimeException("scan $jobId is already running")

/**
 * A genuine client-input validation failure -- currently just an out-of-range `thresholdDays`
 * on `POST /api/v1/scans`. Thrown deliberately, by name, at the exact point a request value
 * enters the system (see [com.licencereclaim.api.ScanController]), with a message written to be
 * safe to show the client verbatim. This is the type that is allowed to echo its message in the
 * response body -- see [ApiExceptionHandler]'s KDoc for why nothing else is.
 */
class BadRequestException(message: String) : RuntimeException(message)

/**
 * Three deliberate departures from Spring's defaults, each because leaving it alone would
 * either leak information or misreport what actually happened:
 *
 * 1. [ScanFailedException] -> 409 Conflict, carrying the job's error code, never a bare 200
 *    with a savings or seat-list figure that looks empty rather than absent.
 * 2. [TenantMismatchException] -> 404, not 403: 403 would confirm the job id exists at all,
 *    under someone else's tenant, which is exactly the cross-tenant leak this whole API is
 *    built to prevent. Matched **by type**, not by inspecting a message -- see that class's own
 *    KDoc for why: it is a distinct exception precisely so this handler cannot be broken by an
 *    unrelated rewording of a `require` message elsewhere.
 * 3. [BadRequestException] -> 400, echoing its own message, because that message is one this
 *    code wrote deliberately for the client to read.
 *
 * Deliberately **not** present: a catch-all `IllegalArgumentException` handler. An earlier
 * version of this advice had one, matching a message substring to tell a cross-tenant mutation
 * apart from a real validation error -- fragile in the direction [TenantMismatchException] now
 * fixes, and dangerous in a second direction fixed here: `Money`'s negative-amount/
 * currency-mismatch `require`s and `PricedLicence`'s init check are internal invariants, not
 * request validation, and are reachable (however unexpectedly) from
 * [com.licencereclaim.api.SavingsController]'s reconstruction of a saved job's figures. Echoing
 * one of *those* messages as "400 Bad Request" would report a server-side data-integrity bug to
 * the admin as their own mistake. An `IllegalArgumentException` that is not [BadRequestException]
 * is therefore left to propagate to Spring's own default handling (a logged 500), which is the
 * honest outcome for a bug nobody asked the client about.
 */
/**
 * A scan start refused by the per-tenant rate limit (see [ScanController]). Answered 429 with
 * `Retry-After`, so a script backs off and the admin can be told when to try again.
 */
class ScanRateLimitedException(val retryAfterSeconds: Long) :
    RuntimeException("scan rate limit reached; retry after $retryAfterSeconds s")

/**
 * A free tenant's manual scan, refused because its one completed scan of the last 30 days is used
 * (billing spec §2). Answered 402 with when the next free scan is and [latestJobId], the scan the
 * app shows instead: it asks for a scan on every load, and must land on the latest one, not an error.
 */
class FreeScanUsedException(val nextFreeScanAt: Instant, val latestJobId: UUID?) :
    RuntimeException("free scan used; next one at $nextFreeScanAt")

@RestControllerAdvice
class ApiExceptionHandler {

    private val log = LoggerFactory.getLogger(ApiExceptionHandler::class.java)

    @ExceptionHandler(ScanFailedException::class)
    fun handleScanFailed(e: ScanFailedException): ResponseEntity<ScanFailedDto> =
        ResponseEntity.status(HttpStatus.CONFLICT)
            .body(ScanFailedDto(jobId = e.jobId, status = ScanStatus.FAILED, errorCode = e.errorCode))

    @ExceptionHandler(ScanInProgressException::class)
    fun handleScanInProgress(e: ScanInProgressException): ResponseEntity<ScanFailedDto> =
        ResponseEntity.status(HttpStatus.CONFLICT)
            .body(ScanFailedDto(jobId = e.jobId, status = e.status, errorCode = SCAN_IN_PROGRESS))

    @ExceptionHandler(TenantMismatchException::class)
    fun handleTenantMismatch(e: TenantMismatchException): ResponseEntity<Map<String, String?>> {
        log.warn("rejected a cross-tenant mutation as 404: {}", e.message)
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(mapOf("error" to "not_found"))
    }

    @ExceptionHandler(BadRequestException::class)
    fun handleBadRequest(e: BadRequestException): ResponseEntity<Map<String, String?>> =
        ResponseEntity.status(HttpStatus.BAD_REQUEST).body(mapOf("error" to e.message))

    @ExceptionHandler(ScanRateLimitedException::class)
    fun handleScanRateLimited(e: ScanRateLimitedException): ResponseEntity<Map<String, String>> =
        ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
            .header("Retry-After", e.retryAfterSeconds.toString())
            .body(mapOf("error" to SCAN_RATE_LIMITED))

    @ExceptionHandler(FreeScanUsedException::class)
    fun handleFreeScanUsed(e: FreeScanUsedException): ResponseEntity<FreeScanUsedDto> =
        ResponseEntity.status(HttpStatus.PAYMENT_REQUIRED)
            .body(FreeScanUsedDto(BillingReasons.FREE_SCAN_USED, e.nextFreeScanAt, e.latestJobId))

    companion object {
        const val SCAN_IN_PROGRESS = "SCAN_IN_PROGRESS"
        const val SCAN_RATE_LIMITED = "SCAN_RATE_LIMITED"
    }
}
