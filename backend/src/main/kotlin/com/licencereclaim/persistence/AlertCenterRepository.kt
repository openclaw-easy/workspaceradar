package com.licencereclaim.persistence

import com.licencereclaim.google.AlertCenterEvidence
import com.licencereclaim.google.AlertCenterRead
import com.licencereclaim.google.AlertRead
import com.licencereclaim.google.GoogleAlert
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/**
 * Alert center spec (2026-11-21) §4, one `alert_center_scan` row: what one scan's alert read could see. [read] READ is the only
 * state that lets "no alerts" be said; PARTIAL counts are "at least".
 */
data class AlertCenterScanRecord(
    val read: AlertRead,
    val reason: String?,
    val refused: String?,
    val windowStart: Instant,
    val windowEnd: Instant,
    val pages: Int,
    val alertsSeen: Int,
    val deletedSkipped: Int,
) {
    /** Whether the stored alerts are a read at all (READ or PARTIAL). */
    val fetched: Boolean get() = read == AlertRead.READ || read == AlertRead.PARTIAL
}

/** One stored alert (spec §4): never its `data`, never a person. */
data class AlertRow(
    val alertId: String,
    val type: String,
    val source: String,
    val createdAt: Instant,
    val status: String?,
    val severity: String?,
) {
    companion object {
        fun of(a: GoogleAlert) = AlertRow(a.alertId, a.type, a.source, a.createdAt, a.status, a.severity)
    }
}

@Repository
class AlertCenterRepository(private val jdbc: JdbcClient, private val jdbcTemplate: JdbcTemplate) : com.licencereclaim.auth.AlertReadDenied {

    /**
     * The scan row and its alerts, replacing the job's earlier ones; only while the job is in flight, under its row lock. A row that
     * would break the table's checks is cleaned (text cut and masked, an unknown status or severity dropped) or, without a usable
     * id, not written.
     */
    @Transactional
    fun save(tenantId: UUID, jobId: UUID, scan: AlertCenterScanRecord, alerts: List<AlertRow>) {
        jdbc.lockJobInFlight(tenantId, jobId)
        deleteRows(jdbc, tenantId, jobId)
        jdbc.sql(
            """insert into alert_center_scan (scan_job_id, tenant_id, read_state, reason, refused, window_start, window_end, pages,
                                              alerts_seen, deleted_skipped)
               values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
        ).params(
            jobId, tenantId, scan.read.name, code(scan.reason), code(scan.refused),
            Timestamp.from(minOf(scan.windowStart, scan.windowEnd)), Timestamp.from(scan.windowEnd),
            scan.pages.coerceAtLeast(0), scan.alertsSeen.coerceAtLeast(0), scan.deletedSkipped.coerceAtLeast(0),
        ).update()
        val kept = alerts.mapNotNull(::clean).distinctBy { it.alertId }.take(MAX_ALERTS)
        if (kept.isEmpty()) return
        jdbcTemplate.batchUpdate(
            """insert into alert_center_alert (tenant_id, scan_job_id, alert_id, type, source, created_at, status, severity)
               values (?, ?, ?, ?, ?, ?, ?, ?)""",
            kept.map { r ->
                arrayOf<Any?>(
                    tenantId, jobId, r.alertId, r.type, r.source, Timestamp.from(r.createdAt), r.status, r.severity,
                )
            },
        )
    }

    fun scan(tenantId: UUID, jobId: UUID): AlertCenterScanRecord? =
        jdbc.sql(
            """select read_state, reason, refused, window_start, window_end, pages, alerts_seen, deleted_skipped
               from alert_center_scan where tenant_id = ? and scan_job_id = ?""",
        ).params(tenantId, jobId).query { rs, _ ->
            AlertCenterScanRecord(
                read = runCatching { AlertRead.valueOf(rs.getString("read_state")) }.getOrDefault(AlertRead.UNREAD),
                reason = rs.getString("reason"), refused = rs.getString("refused"),
                windowStart = rs.getTimestamp("window_start").toInstant(), windowEnd = rs.getTimestamp("window_end").toInstant(),
                pages = rs.getInt("pages"), alertsSeen = rs.getInt("alerts_seen"), deletedSkipped = rs.getInt("deleted_skipped"),
            )
        }.optional().orElse(null)

    /** The scan's alerts, newest first, then by id (stable). */
    fun alerts(tenantId: UUID, jobId: UUID): List<AlertRow> =
        jdbc.sql(
            """select alert_id, type, source, created_at, status, severity
               from alert_center_alert where tenant_id = ? and scan_job_id = ? order by created_at desc, alert_id""",
        ).params(tenantId, jobId).query { rs, _ ->
            AlertRow(
                rs.getString("alert_id"), rs.getString("type"), rs.getString("source"), rs.getTimestamp("created_at").toInstant(),
                rs.getString("status"), rs.getString("severity"),
            )
        }.list()

    /**
     * Spec §5.2: the latest finished scan before [before] (started earlier) whose alert read was READ or PARTIAL: what "new since the
     * last scan" is judged against (ruling 925). Null: Radar has not read the alerts before (a first look).
     */
    fun previousRead(tenantId: UUID, jobId: UUID, before: Instant): Pair<UUID, AlertCenterScanRecord>? =
        jdbc.sql(
            """select s.scan_job_id from alert_center_scan s join scan_job j on j.tenant_id = s.tenant_id and j.id = s.scan_job_id
               where s.tenant_id = ? and s.scan_job_id <> ? and s.read_state in ('READ', 'PARTIAL') and j.status in ('COMPLETE', 'PARTIAL')
                 and j.started_at < ? order by j.started_at desc limit 1""",
        ).params(tenantId, jobId, Timestamp.from(before)).query(UUID::class.java).optional().orElse(null)
            ?.let { id -> scan(tenantId, id)?.let { id to it } }

    /**
     * Ruling 933 (re-review R-1): whether the tenant's latest finished scan asked Google and was told the token may not read alerts
     * (UNREAD `PERMISSION_DENIED`, ruling 924). Then a grant that adds no scope still starts a scan, so "Allow it again" is tried at once.
     */
    override fun latestReadDenied(tenantId: UUID): Boolean =
        jdbc.sql(
            """select s.read_state = 'UNREAD' and s.reason = ? from scan_job j
               left join alert_center_scan s on s.tenant_id = j.tenant_id and s.scan_job_id = j.id
               where j.tenant_id = ? and j.status in ('COMPLETE', 'PARTIAL') order by j.started_at desc limit 1""",
        ).params(AlertCenterRead.PERMISSION_DENIED, tenantId).query { rs, _ -> rs.getBoolean(1) }.optional().orElse(false)

    /** Ruling 925: the ids a scan's read saw. */
    fun alertIds(tenantId: UUID, jobId: UUID): Set<String> =
        jdbc.sql("select alert_id from alert_center_alert where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId)
            .query(String::class.java).set()

    /** Whether the latest finished scan before [before] read the alerts at all (READ or PARTIAL), for "not available this time". */
    fun previousScanRead(tenantId: UUID, jobId: UUID, before: Instant): Boolean =
        jdbc.sql(
            """select s.read_state from scan_job j left join alert_center_scan s on s.tenant_id = j.tenant_id and s.scan_job_id = j.id
               where j.tenant_id = ? and j.id <> ? and j.status in ('COMPLETE', 'PARTIAL') and j.started_at < ?
               order by j.started_at desc limit 1""",
        ).params(tenantId, jobId, Timestamp.from(before)).query { rs, _ -> rs.getString("read_state") }.optional()
            .map { it == AlertRead.READ.name || it == AlertRead.PARTIAL.name }.orElse(false)

    private fun clean(r: AlertRow): AlertRow? {
        if (!r.alertId.matches(AlertCenterRead.ALERT_ID_SHAPE)) return null
        return r.copy(
            type = AlertCenterEvidence.text(r.type) ?: AlertCenterEvidence.UNKNOWN_TYPE,
            source = AlertCenterEvidence.text(r.source) ?: AlertCenterEvidence.UNKNOWN_SOURCE,
            status = r.status?.takeIf { it in AlertCenterRead.STATUSES },
            severity = r.severity?.takeIf { it in AlertCenterRead.SEVERITIES },
        )
    }

    private fun code(raw: String?): String? = raw?.filter { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' || it == ':' }?.take(MAX_REASON)?.takeIf { it.isNotEmpty() }

    companion object {
        const val MAX_ALERTS = AlertCenterRead.MAX_PAGES * AlertCenterRead.PAGE_SIZE
        const val MAX_REASON = 120

        /** The two tables, children first: what [ScanResultRepository.deleteResults] clears for a failed scan. */
        val TABLES = listOf("alert_center_alert", "alert_center_scan")

        fun deleteRows(jdbc: JdbcClient, tenantId: UUID, jobId: UUID) {
            TABLES.forEach { table -> jdbc.sql("delete from $table where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update() }
        }
    }
}
