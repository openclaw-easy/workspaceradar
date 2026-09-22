package com.licencereclaim.api.dto

import com.fasterxml.jackson.annotation.JsonRawValue
import com.licencereclaim.persistence.EvidenceRow
import java.time.Instant
import java.util.UUID

/**
 * One row of `GET /api/v1/seats/{id}/evidence` (Rule 9 -- "evidence before claims"): the raw
 * request/response behind the verdict that job produced for this seat. [requestParams] and
 * [responseBody] are already-serialised JSON text pulled straight from the `jsonb` columns in
 * `scan_evidence` -- [JsonRawValue] embeds them as JSON in the response body rather than
 * re-encoding them as an escaped JSON string.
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
 * [jobId] is null when this seat has never been judged by any scan yet (a roster exists, but
 * dormancy has not run) -- [rows] is then simply empty rather than the endpoint failing, since
 * the seat itself is real (it already passed the tenant-scoped lookup) and just has no verdict
 * behind it yet.
 */
data class SeatEvidenceDto(val seatId: UUID, val jobId: UUID?, val rows: List<EvidenceRowDto>)
