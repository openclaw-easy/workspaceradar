package com.licencereclaim.api.dto

import com.fasterxml.jackson.annotation.JsonRawValue
import com.licencereclaim.persistence.EvidenceRow
import java.time.Instant
import java.util.UUID

/**
 * One row of a job's evidence bundle (Rule 9 -- "evidence before claims"): a raw request/
 * response Google returned for one call that job made. [requestParams] and [responseBody] are
 * already-serialised JSON text pulled straight from the `jsonb` columns in `scan_evidence` --
 * [JsonRawValue] embeds them as JSON in the response body rather than re-encoding them as an
 * escaped JSON string.
 */
data class EvidenceRowDto(
    val id: UUID,
    val api: String,
    val endpoint: String,
    @JsonRawValue val requestParams: String,
    @JsonRawValue val responseBody: String,
    val httpStatus: Int,
    val fetchedAt: Instant,
)

fun EvidenceRow.toDto() = EvidenceRowDto(
    id = id, api = api, endpoint = endpoint,
    requestParams = requestParams, responseBody = responseBody,
    httpStatus = httpStatus, fetchedAt = fetchedAt,
)

/**
 * `GET /api/v1/seats/{id}/evidence` -- the raw Google responses behind this seat's verdict,
 * paginated. By default ([scopedToSeat] true) [rows] is only the responses that **name this
 * seat**: the Directory and Licensing pages it appears on, and each sampled usage report that
 * mentions it. That is the Rule 9 trace -- a figure on screen, back to the exact responses that
 * produced it -- and it is also what makes an *absence* legible: an UNKNOWN seat's evidence has
 * no usage-report rows at all, which is the literal record of Google never reporting on it.
 *
 * `scan_evidence` has no `seat_id` column (a scan judges every seat from the same handful of
 * bulk calls, so one response serves many seats), which is why this is a match on the seat's
 * email within each stored body rather than a join -- see
 * [com.licencereclaim.persistence.EvidenceRepository.page]'s KDoc for why a text match and not
 * a JSON path. `?scope=job` returns the whole scan's bundle ([scopedToSeat] false), which is
 * what this route returned for every seat until 2026-09-24.
 *
 * [page]/[size]/[totalCount] mirror [SeatPageDto]'s pagination shape and the same
 * [com.licencereclaim.api.MAX_PAGE_SIZE] cap -- inlining every recorded response for a job in
 * one response (every Directory/Licensing page, every sampled usage report, uncapped) would
 * otherwise put an unbounded amount of raw JSON in heap for a single request.
 *
 * [jobId] is `null`, and [rows] empty, when this seat has never been judged by any scan yet (a
 * roster exists, but dormancy has not run) -- the seat itself is real (it already passed the
 * tenant-scoped lookup), it just has no verdict, and therefore no evidence bundle, behind it
 * yet.
 */
data class JobEvidenceDto(
    val seatId: UUID,
    val jobId: UUID?,
    val page: Int,
    val size: Int,
    val totalCount: Int,
    val rows: List<EvidenceRowDto>,
    /**
     * True when [rows] are only the responses that name this seat -- the default, and the view
     * Rule 9 asks for. False for `?scope=job`, the whole scan's bundle. Carried in the body so
     * a client can say which one it is showing instead of presenting a whole-domain bundle as
     * if every row were about this person.
     */
    val scopedToSeat: Boolean,
)
