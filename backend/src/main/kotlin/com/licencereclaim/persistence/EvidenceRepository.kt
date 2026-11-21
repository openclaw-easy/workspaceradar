package com.licencereclaim.persistence

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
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
        ).params(tenantId, scanJobId).query { rs, _ -> row(rs) }.list()

    /** The endpoints [scanJobId] recorded that start with [prefix]: which admin-log names still have their evidence (ruling 218). */
    fun endpointsLike(tenantId: UUID, scanJobId: UUID, prefix: String): Set<String> =
        jdbc.sql("select distinct endpoint from scan_evidence where tenant_id = ? and scan_job_id = ? and starts_with(endpoint, ?)")
            .params(tenantId, scanJobId, prefix).query(String::class.java).set()

    /** One endpoint's rows of [scanJobId], in the order [all] uses; one query, not the whole job read and filtered (ruling 242). */
    fun forEndpoint(tenantId: UUID, scanJobId: UUID, endpoint: String): List<EvidenceRow> =
        jdbc.sql(
            """select id, api, endpoint, request_params, response_body, http_status, fetched_at
               from scan_evidence
               where tenant_id = ? and scan_job_id = ? and endpoint = ?
               order by fetched_at, id""",
        ).params(tenantId, scanJobId, endpoint).query { rs, _ -> row(rs) }.list()

    /**
     * A page of [all], same ordering (`fetched_at, id`) so paging is stable across requests.
     * `GET /api/v1/seats/{id}/evidence` (Task 17 fix round 2) uses this instead of [all] --
     * a job's evidence bundle inlines every Directory/Licensing/Reports response it recorded,
     * uncapped, fully in heap, if read in one shot; this bounds it the same way
     * [ScanResultRepository.seatRows] bounds the seat list.
     */
    /**
     * [mentioningEmail] narrows the page to responses that name that user -- the per-seat view
     * `GET /api/v1/seats/{id}/evidence` exists to give (Rule 9: a figure traceable to the API
     * responses that produced it). Null returns the whole job, unchanged.
     *
     * **Why a text match and not a JSON path.** `scan_evidence` holds two different body shapes:
     * [com.licencereclaim.google.RecordingGoogleWorkspaceClient] stores the *parsed* view (a JSON
     * array of users, a `UsageReport` with `rows`), while the live HTTP client's recorder stores
     * Google's *raw* JSON (`{"users":[...]}`, `{"usageReports":[{"entity":{"userEmail":...}}]}`).
     * A path filter would have to know both shapes and would silently stop matching the day
     * either one changed -- the worst failure for an evidence view, because an empty result
     * reads as "Google said nothing about this seat".
     *
     * **It matches EITHER identifier, and that is not belt-and-braces.** The two shapes name a
     * user differently: raw Google JSON uses the email (Licensing's `userId` *is* the address;
     * Reports carries `entity.userEmail`), while the parsed view's `LicenceAssignment.userId` and
     * `UsageReportRow.userId` are Google's own user id. An email-only match -- the first version
     * of this, on the stated belief that "every shape carries the email" -- returned only the
     * Directory row for every seat in the fixture, so every seat looked as if Google had never
     * reported on it. `ApiTest` caught it by checking the filter against an independent oracle.
     *
     * Both are matched quoted, so `bob@x.com` cannot match inside `ebob@x.com` and user id
     * `u-1` cannot match inside `u-10`, and case-folded, because Directory and Reports are not
     * contractually consistent about the case of an address.
     *
     * Cost: a text scan of each of the job's rows. At this product's scale (a few hundred seats,
     * a few dozen responses per job) that is nothing an admin will notice; it would not be the
     * right query for a 50,000-seat domain, which is not this product's buyer (CLAUDE.md §1).
     */
    fun page(
        tenantId: UUID,
        scanJobId: UUID,
        limit: Int,
        offset: Int,
        mentioning: SeatRecord? = null,
    ): List<EvidenceRow> {
        val mention = if (mentioning != null) " and $MENTIONS" else ""
        val params = buildList<Any> {
            add(tenantId)
            add(scanJobId)
            if (mentioning != null) {
                add(quoted(mentioning.primaryEmail))
                add(quoted(mentioning.googleUserId))
            }
            add(limit)
            add(offset)
        }
        return jdbc.sql(
            """select id, api, endpoint, request_params, response_body, http_status, fetched_at
               from scan_evidence
               where tenant_id = ? and scan_job_id = ? and $NOT_DAILY$mention
               order by fetched_at, id
               limit ? offset ?""",
        ).params(*params.toTypedArray()).query { rs, _ -> row(rs) }.list()
    }

    fun count(tenantId: UUID, scanJobId: UUID, mentioning: SeatRecord? = null): Int =
        if (mentioning == null) {
            jdbc.sql("select count(*) from scan_evidence where tenant_id = ? and scan_job_id = ? and $NOT_DAILY")
                .params(tenantId, scanJobId).query(Int::class.java).single()
        } else {
            jdbc.sql("select count(*) from scan_evidence where tenant_id = ? and scan_job_id = ? and $NOT_DAILY and $MENTIONS")
                .params(tenantId, scanJobId, quoted(mentioning.primaryEmail), quoted(mentioning.googleUserId))
                .query(Int::class.java).single()
        }

    private fun row(rs: ResultSet) = EvidenceRow(
        id = rs.getObject("id", UUID::class.java),
        api = rs.getString("api"),
        endpoint = rs.getString("endpoint"),
        requestParams = rs.getString("request_params"),
        responseBody = rs.getString("response_body"),
        httpStatus = rs.getInt("http_status"),
        fetchedAt = rs.getTimestamp("fetched_at").toInstant(),
    )

    private companion object {
        /**
         * Ruling 889: the daily admin-log read's responses are kept under the scan it was based on
         * (`ScanOrchestrator.POLL_EVIDENCE_PREFIX`), but they are not what that scan read: its evidence bundle leaves them out.
         */
        const val NOT_DAILY = "endpoint not like 'daily check %'"

        /** Shared by [page] and [count] so the page and its total can never disagree about
         *  which rows "mention" a seat. See [page]'s KDoc for why this is a text match. */
        const val MENTIONS =
            "(position(lower(?) in lower(response_body::text)) > 0" +
                " or position(lower(?) in lower(response_body::text)) > 0)"

        fun quoted(identifier: String) = "\"" + identifier + "\""
    }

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
