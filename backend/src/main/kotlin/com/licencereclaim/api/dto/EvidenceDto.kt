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
 * `GET /api/v1/seats/{id}/evidence` -- the **job's** evidence bundle, paginated. Despite the
 * URL, [rows] is not filtered to this seat: `scan_evidence` has no `seat_id` column, so it
 * cannot be narrowed past "the responses that produced this job's verdicts" -- which
 * necessarily includes this seat's, since a scan judges every seat from the same handful of
 * bulk Directory/Licensing/Reports calls. [seatId] records which seat's ownership gated this
 * request (the caller still has to own that seat to see anything at all), not a claim that
 * [rows] was filtered by it.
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
)
