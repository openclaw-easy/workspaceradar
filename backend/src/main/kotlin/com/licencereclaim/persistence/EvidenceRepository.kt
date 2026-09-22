package com.licencereclaim.persistence

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

data class EvidenceRow(
    val id: UUID,
    val api: String,
    val endpoint: String,
    val requestParams: String,
    val responseBody: String,
    val httpStatus: Int,
    val fetchedAt: Instant,
)

/**
 * The literal implementation of Rule 9 ("evidence before claims"): every call the product
 * makes to Google is written here, request and response, so a savings figure shown to an
 * admin can be traced back to the API responses that produced it. Written to by
 * [com.licencereclaim.google.RecordingGoogleWorkspaceClient], which the calculator never
 * knows about.
 *
 * `request_params` and `response_body` are `jsonb` columns -- the JDBC driver sends a plain
 * `String` parameter as `text`, so every insert casts it explicitly with `?::jsonb`.
 */
@Repository
class EvidenceRepository(private val jdbc: JdbcClient) {

    fun record(
        tenantId: UUID,
        scanJobId: UUID,
        api: String,
        endpoint: String,
        requestParamsJson: String,
        responseBodyJson: String,
        httpStatus: Int,
    ) {
        jdbc.sql(
            """insert into scan_evidence
               (id, tenant_id, scan_job_id, api, endpoint, request_params, response_body, http_status)
               values (?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?)""",
        ).params(
            UUID.randomUUID(), tenantId, scanJobId, api, endpoint,
            requestParamsJson, responseBodyJson, httpStatus,
        ).update()
    }

    /**
     * Ordered by `fetched_at, id` -- the tiebreaker matters because this is a
     * traceability-facing read: two rows recorded inside the same clock tick (as happens
     * routinely, since a scan fires several calls back to back) would otherwise come back
     * in an arbitrary order.
     */
    fun all(tenantId: UUID, scanJobId: UUID): List<EvidenceRow> =
        jdbc.sql(
            """select id, api, endpoint, request_params, response_body, http_status, fetched_at
               from scan_evidence
               where tenant_id = ? and scan_job_id = ?
               order by fetched_at, id""",
        ).params(tenantId, scanJobId).query { rs, _ ->
            EvidenceRow(
                id = rs.getObject("id", UUID::class.java),
                api = rs.getString("api"),
                endpoint = rs.getString("endpoint"),
                requestParams = rs.getString("request_params"),
                responseBody = rs.getString("response_body"),
                httpStatus = rs.getInt("http_status"),
                fetchedAt = rs.getTimestamp("fetched_at").toInstant(),
            )
        }.list()

    /**
     * A page of [all], same ordering (`fetched_at, id`) so paging is stable across requests.
     * `GET /api/v1/seats/{id}/evidence` (Task 17 fix round 2) uses this instead of [all] --
     * a job's evidence bundle inlines every Directory/Licensing/Reports response it recorded,
     * uncapped, fully in heap, if read in one shot; this bounds it the same way
     * [ScanResultRepository.seatRows] bounds the seat list.
     */
    fun page(tenantId: UUID, scanJobId: UUID, limit: Int, offset: Int): List<EvidenceRow> =
        jdbc.sql(
            """select id, api, endpoint, request_params, response_body, http_status, fetched_at
               from scan_evidence
               where tenant_id = ? and scan_job_id = ?
               order by fetched_at, id
               limit ? offset ?""",
        ).params(tenantId, scanJobId, limit, offset).query { rs, _ ->
            EvidenceRow(
                id = rs.getObject("id", UUID::class.java),
                api = rs.getString("api"),
                endpoint = rs.getString("endpoint"),
                requestParams = rs.getString("request_params"),
                responseBody = rs.getString("response_body"),
                httpStatus = rs.getInt("http_status"),
                fetchedAt = rs.getTimestamp("fetched_at").toInstant(),
            )
        }.list()

    fun count(tenantId: UUID, scanJobId: UUID): Int =
        jdbc.sql("select count(*) from scan_evidence where tenant_id = ? and scan_job_id = ?")
            .params(tenantId, scanJobId).query(Int::class.java).single()

    /** Global retention sweep, run on a schedule rather than per tenant -- evidence is kept
     *  30 days (spec section 6). Returns the number of rows removed. */
    fun prune(olderThan: Instant): Int =
        jdbc.sql("delete from scan_evidence where fetched_at < ?")
            .param(Timestamp.from(olderThan)).update()

    /**
     * Test support only -- ages a row so the pruning test can exercise the retention
     * boundary without waiting 30 days. `internal` rather than public: nothing in the
     * running product should ever backdate evidence, so this stays off the repository's
     * public surface and is reachable only from code compiled alongside it (the test
     * source set is a friend module here).
     */
    internal fun backdate(scanJobId: UUID, fetchedAt: Instant) {
        jdbc.sql("update scan_evidence set fetched_at = ? where scan_job_id = ?")
            .params(Timestamp.from(fetchedAt), scanJobId).update()
    }
}
