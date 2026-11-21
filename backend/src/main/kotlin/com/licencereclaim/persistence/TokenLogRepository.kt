package com.licencereclaim.persistence

import com.licencereclaim.google.TokenLogEvents
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/**
 * Token log spec (2026-11-21) §2.2, one `token_log_app` row: what one scan's token read counted for one app. [clientId] only with
 * the shape of one (ruling 808); [requesters] and [granters] are distinct people, never anyone named (ruling 809); [revokes] has no
 * people count (ruling 810). Each date is set exactly when its count is above zero.
 */
data class TokenAppRow(
    val clientId: String?,
    val appName: String?,
    val requests: Int = 0,
    val requesters: Int = 0,
    val lastRequestedAt: Instant? = null,
    val grants: Int = 0,
    val granters: Int = 0,
    val lastGrantedAt: Instant? = null,
    val revokes: Int = 0,
    val lastRevokedAt: Instant? = null,
    /** Ruling 831: requests and grants whose event named nobody; above zero, the people count is "at least". */
    val unidentifiedRequests: Int = 0,
    val unidentifiedGrants: Int = 0,
) {
    /** The latest of the three dates, for ordering (ruling 815). */
    val latestAt: Instant? get() = listOfNotNull(lastRequestedAt, lastGrantedAt, lastRevokedAt).maxOrNull()
}

/**
 * Spec §3, one `token_log_scan` row: what one scan's read of the token log could see. A name in none of the four sets was not
 * asked. [fetched] false: refused, unread as a whole, or the stage threw; nothing is then claimed.
 */
data class TokenLogScanRecord(
    val fetched: Boolean,
    val unavailableReason: String?,
    val windowStart: Instant,
    val windowEnd: Instant,
    val read: Set<String>,
    val partial: Set<String>,
    val unread: Set<String>,
    val notReadable: Set<String>,
    val eventsSeen: Int,
    /** Rulings 821, 830: per event name, events that named no app. A part says "nobody" only when its own count is zero. */
    val unattributedRequests: Int,
    val unattributedGrants: Int,
    val unattributedRevokes: Int,
    val moreApps: Int,
) {
    val unattributedEvents: Int get() = unattributedRequests + unattributedGrants + unattributedRevokes
}

@Repository
class TokenLogRepository(private val jdbc: JdbcClient, private val jdbcTemplate: JdbcTemplate) {

    /**
     * The scan row and its app rows, replacing the job's earlier ones; only while the job is in flight, under its row lock. Rows
     * that would break the table's checks (no key, nothing counted, a malformed client ID) are not written; more than [MAX_APPS]
     * are counted in `more_apps`, never kept (ruling 815).
     */
    @Transactional
    fun save(tenantId: UUID, jobId: UUID, scan: TokenLogScanRecord, apps: List<TokenAppRow>) {
        jdbc.lockJobInFlight(tenantId, jobId)
        deleteRows(jdbc, tenantId, jobId)
        val valid = apps.map(::clean).filter { r ->
            (r.clientId != null || r.appName != null) && r.requests + r.grants + r.revokes > 0
        }.distinctBy { it.clientId to it.appName }
        val kept = valid.take(MAX_APPS)
        jdbc.sql(
            """insert into token_log_scan (scan_job_id, tenant_id, fetched, unavailable_reason, window_start, window_end, read_events,
                                           partial_events, unread_events, not_readable_events, events_seen, unattributed_requests,
                                           unattributed_grants, unattributed_revokes, more_apps)
               values (?, ?, ?, ?, ?, ?, ?::text[], ?::text[], ?::text[], ?::text[], ?, ?, ?, ?, ?)""",
        ).params(
            jobId, tenantId, scan.fetched, scan.unavailableReason?.take(MAX_REASON),
            Timestamp.from(minOf(scan.windowStart, scan.windowEnd)), Timestamp.from(scan.windowEnd),
            scan.read.sorted().toTypedArray(), scan.partial.sorted().toTypedArray(), scan.unread.sorted().toTypedArray(),
            scan.notReadable.sorted().toTypedArray(), scan.eventsSeen.coerceAtLeast(0), scan.unattributedRequests.coerceAtLeast(0),
            scan.unattributedGrants.coerceAtLeast(0), scan.unattributedRevokes.coerceAtLeast(0),
            scan.moreApps.coerceAtLeast(0) + (valid.size - kept.size),
        ).update()
        if (kept.isEmpty()) return
        jdbcTemplate.batchUpdate(
            """insert into token_log_app (tenant_id, scan_job_id, client_id, app_name, requests, requesters, unidentified_requests,
                                          last_requested_at, grants, granters, unidentified_grants, last_granted_at, revokes, last_revoked_at)
               values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            kept.map { r ->
                arrayOf<Any?>(
                    tenantId, jobId, r.clientId, r.appName,
                    r.requests, r.requesters, r.unidentifiedRequests, r.lastRequestedAt?.let(Timestamp::from),
                    r.grants, r.granters, r.unidentifiedGrants, r.lastGrantedAt?.let(Timestamp::from),
                    r.revokes, r.lastRevokedAt?.let(Timestamp::from),
                )
            },
        )
    }

    fun scan(tenantId: UUID, jobId: UUID): TokenLogScanRecord? =
        jdbc.sql(
            """select fetched, unavailable_reason, window_start, window_end, read_events, partial_events, unread_events,
                      not_readable_events, events_seen, unattributed_requests, unattributed_grants, unattributed_revokes, more_apps
               from token_log_scan where tenant_id = ? and scan_job_id = ?""",
        ).params(tenantId, jobId).query { rs, _ ->
            TokenLogScanRecord(
                fetched = rs.getBoolean("fetched"), unavailableReason = rs.getString("unavailable_reason"),
                windowStart = rs.getTimestamp("window_start").toInstant(), windowEnd = rs.getTimestamp("window_end").toInstant(),
                read = texts(rs, "read_events"), partial = texts(rs, "partial_events"), unread = texts(rs, "unread_events"),
                notReadable = texts(rs, "not_readable_events"), eventsSeen = rs.getInt("events_seen"),
                unattributedRequests = rs.getInt("unattributed_requests"), unattributedGrants = rs.getInt("unattributed_grants"),
                unattributedRevokes = rs.getInt("unattributed_revokes"), moreApps = rs.getInt("more_apps"),
            )
        }.optional().orElse(null)

    /** The scan's app rows, in a stable order (client ID, then name). The view orders them for the screen. */
    fun apps(tenantId: UUID, jobId: UUID): List<TokenAppRow> =
        jdbc.sql(
            """select client_id, app_name, requests, requesters, unidentified_requests, last_requested_at, grants, granters,
                      unidentified_grants, last_granted_at, revokes, last_revoked_at
               from token_log_app where tenant_id = ? and scan_job_id = ? order by client_id nulls last, app_name nulls last""",
        ).params(tenantId, jobId).query { rs, _ ->
            TokenAppRow(
                rs.getString("client_id"), rs.getString("app_name"),
                rs.getInt("requests"), rs.getInt("requesters"), rs.getTimestamp("last_requested_at")?.toInstant(),
                rs.getInt("grants"), rs.getInt("granters"), rs.getTimestamp("last_granted_at")?.toInstant(),
                rs.getInt("revokes"), rs.getTimestamp("last_revoked_at")?.toInstant(),
                unidentifiedRequests = rs.getInt("unidentified_requests"), unidentifiedGrants = rs.getInt("unidentified_grants"),
            )
        }.list()

    /** Ruling 816: app rows go 180 days after their scan's read ended. */
    fun pruneApps(olderThan: Instant): Int =
        jdbc.sql(
            """delete from token_log_app a using token_log_scan s
               where s.tenant_id = a.tenant_id and s.scan_job_id = a.scan_job_id and s.window_end < ?""",
        ).param(Timestamp.from(olderThan)).update()

    /** A row as the table accepts it: a client ID of the right shape or none, a non-blank name cut to 200, consistent dates. */
    private fun clean(r: TokenAppRow): TokenAppRow {
        val requests = r.requests.coerceAtLeast(0)
        val grants = r.grants.coerceAtLeast(0)
        val revokes = r.revokes.coerceAtLeast(0)
        return r.copy(
            clientId = r.clientId?.takeIf { it.matches(TokenLogEvents.CLIENT_ID_SHAPE) },
            appName = r.appName?.trim()?.takeIf { it.isNotEmpty() }?.let(com.licencereclaim.google.TokenLogEvidence::cut),
            requests = if (r.lastRequestedAt == null) 0 else requests, requesters = if (r.lastRequestedAt == null) 0 else r.requesters.coerceIn(0, requests),
            lastRequestedAt = r.lastRequestedAt?.takeIf { requests > 0 },
            unidentifiedRequests = if (r.lastRequestedAt == null) 0 else r.unidentifiedRequests.coerceIn(0, requests),
            unidentifiedGrants = if (r.lastGrantedAt == null) 0 else r.unidentifiedGrants.coerceIn(0, grants),
            grants = if (r.lastGrantedAt == null) 0 else grants, granters = if (r.lastGrantedAt == null) 0 else r.granters.coerceIn(0, grants),
            lastGrantedAt = r.lastGrantedAt?.takeIf { grants > 0 },
            revokes = if (r.lastRevokedAt == null) 0 else revokes, lastRevokedAt = r.lastRevokedAt?.takeIf { revokes > 0 },
        )
    }

    private fun texts(rs: ResultSet, column: String): Set<String> =
        (rs.getArray(column)?.array as? Array<*>)?.map { it as String }?.toCollection(LinkedHashSet()).orEmpty()

    companion object {
        const val MAX_APPS = 200
        const val MAX_REASON = 120

        /** The two tables, children first: what [ScanResultRepository.deleteResults] clears for a failed scan. */
        val TABLES = listOf("token_log_app", "token_log_scan")

        fun deleteRows(jdbc: JdbcClient, tenantId: UUID, jobId: UUID) {
            TABLES.forEach { table -> jdbc.sql("delete from $table where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update() }
        }
    }
}
