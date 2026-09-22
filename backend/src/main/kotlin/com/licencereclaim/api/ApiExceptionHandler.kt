package com.licencereclaim.api

import com.licencereclaim.api.dto.ScanFailedDto
import com.licencereclaim.persistence.ScanStatus
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import java.util.UUID

/**
 * Thrown by a controller that resolved a job and found it [ScanStatus.FAILED] before it ever
 * tried to build a savings figure from it. Task 15 deletes a failed job's result rows before
 * marking it failed, so there is nothing behind such a job to summarise -- reconstructing a
 * [com.licencereclaim.api.dto.SavingsDto] from its (empty) verdicts would produce a real-looking
 * zero rather than the failure it actually is. [ApiExceptionHandler] maps this to 409, carrying
 * [errorCode] so the client can show why, rather than a bare empty result.
 */
class ScanFailedException(val jobId: UUID, val errorCode: String?) :
    RuntimeException("scan $jobId is FAILED ($errorCode) -- no savings figure exists for it")

/**
 * Two deliberate departures from Spring's defaults, both because leaving them alone would
 * either leak information or misreport what actually happened:
 *
 * 1. [ScanFailedException] -> 409 Conflict, carrying the job's error code, never a bare 200
 *    with a savings figure that looks empty rather than absent.
 * 2. [IllegalArgumentException] whose message matches [ScanJobRepository]'s tenant-mismatch
 *    `require` -- `"... does not belong to tenant ..."`, thrown by every one of its mutators
 *    (`markRosterReady`/`markFinished`/`markFailed`) when a caller mutates a job id that does
 *    not belong to the tenant supplied alongside it -- maps to 404, not 403: 403 would confirm
 *    the job id exists at all, under someone else's tenant, which is exactly the cross-tenant
 *    leak this whole API is built to prevent. A default Spring resolver would otherwise surface
 *    this as 400 Bad Request, which is wrong for a different reason -- it is an authorization
 *    outcome, not a malformed request. Every *other* [IllegalArgumentException] (an
 *    out-of-range `thresholdDays`, say) is a genuine bad request and is mapped to 400 here
 *    explicitly, rather than left to whatever Spring's fallback error handling would otherwise
 *    do with an unhandled exception -- this advice, not the framework default, decides both
 *    outcomes.
 */
@RestControllerAdvice
class ApiExceptionHandler {

    private val log = LoggerFactory.getLogger(ApiExceptionHandler::class.java)

    @ExceptionHandler(ScanFailedException::class)
    fun handleScanFailed(e: ScanFailedException): ResponseEntity<ScanFailedDto> =
        ResponseEntity.status(HttpStatus.CONFLICT)
            .body(ScanFailedDto(jobId = e.jobId, status = ScanStatus.FAILED, errorCode = e.errorCode))

    @ExceptionHandler(IllegalArgumentException::class)
    fun handleIllegalArgument(e: IllegalArgumentException): ResponseEntity<Map<String, String?>> {
        val isTenantMismatch = e.message?.contains("does not belong to tenant") == true
        if (isTenantMismatch) {
            log.warn("rejected a cross-tenant mutation as 404: {}", e.message)
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(mapOf("error" to "not_found"))
        }
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(mapOf("error" to (e.message ?: "bad request")))
    }
}
