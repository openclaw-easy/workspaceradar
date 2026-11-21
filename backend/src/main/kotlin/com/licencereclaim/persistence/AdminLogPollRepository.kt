package com.licencereclaim.persistence

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** Admin-log poll spec (2026-11-21) §2.3: a tenant's latest daily read of the admin and login logs (`admin_log_poll`, V50). */
data class AdminLogPoll(
    val tenantId: UUID,
    val pollDate: LocalDate,
    val claimedAt: Instant,
    val baseScanJobId: UUID,
    val fetched: Boolean,
    val unavailableReason: String?,
    val readFrom: Instant?,
    val windowEnd: Instant?,
    val readEvents: Set<String>,
    val unreadEvents: Set<String>,
    val notReadableEvents: Set<String>,
) {
    /** The read as a scan's record reads, for the view and the counting; null until it was stored. */
    val record: AdminLogScanRecord?
        get() = if (fetched && windowEnd != null) AdminLogScanRecord(true, null, windowEnd, readEvents, unreadEvents, notReadableEvents, 0) else null
}

/** How [AdminLogPollRepository.store] ended. Only [STORED] wrote events. */
enum class PollStoreOutcome { STORED, SCAN_IN_FLIGHT, SCAN_FINISHED_MEANWHILE, NOT_CLAIMED }

@Repository
class AdminLogPollRepository(
    private val jdbc: JdbcClient,
    private val jobs: ScanJobRepository,
    private val adminLogs: AdminLogRepository,
) {
    /**
     * Ruling 854: claims [day] for the tenant before any request, and true only for the one caller that did. A row of an earlier
     * day is taken over (with its read lists emptied); a row of [day] or later is left as it is.
     */
    fun claim(tenantId: UUID, day: LocalDate, baseScanJobId: UUID, at: Instant): Boolean =
        jdbc.sql(
            """insert into admin_log_poll (tenant_id, poll_date, claimed_at, base_scan_job_id)
               values (?, ?, ?, ?)
               on conflict (tenant_id) do update set
                 poll_date = excluded.poll_date, claimed_at = excluded.claimed_at, base_scan_job_id = excluded.base_scan_job_id,
                 fetched = false, unavailable_reason = null, read_from = null, window_end = null,
                 read_events = '{}', unread_events = '{}', not_readable_events = '{}'
               where admin_log_poll.poll_date < excluded.poll_date""",
        ).params(tenantId, day, Timestamp.from(at), baseScanJobId).update() > 0

    fun find(tenantId: UUID): AdminLogPoll? =
        jdbc.sql("select * from admin_log_poll where tenant_id = ?").param(tenantId).query { rs, _ -> map(rs) }.optional().orElse(null)

    /**
     * Rulings 858, 859: the read and its new events, in one transaction under the tenant lock scan creation takes, only while no
     * scan is in flight, [baseScanJobId] is still the latest finished scan and this caller still holds [day]'s claim. Otherwise
     * nothing is written and the outcome says why (the reason is kept on the row).
     */
    @Transactional
    fun store(
        tenantId: UUID, day: LocalDate, baseScanJobId: UUID, readFrom: Instant, record: AdminLogScanRecord, events: List<AdminLogEventRow>,
    ): PollStoreOutcome {
        jobs.lockTenant(tenantId)
        val held = find(tenantId)?.takeIf { it.pollDate == day && it.baseScanJobId == baseScanJobId && !it.fetched }
            ?: return PollStoreOutcome.NOT_CLAIMED
        val outcome = when {
            jobs.inFlight(tenantId) != null -> PollStoreOutcome.SCAN_IN_FLIGHT
            jobs.latestFinished(tenantId)?.id != baseScanJobId -> PollStoreOutcome.SCAN_FINISHED_MEANWHILE
            else -> PollStoreOutcome.STORED
        }
        if (outcome != PollStoreOutcome.STORED) {
            markUnavailable(tenantId, held.pollDate, outcome.name)
            return outcome
        }
        adminLogs.insertNew(tenantId, events)
        jdbc.sql(
            """update admin_log_poll set fetched = true, unavailable_reason = null, read_from = ?, window_end = ?,
                 read_events = ?::text[], unread_events = ?::text[], not_readable_events = ?::text[]
               where tenant_id = ? and poll_date = ?""",
        ).params(
            Timestamp.from(readFrom), Timestamp.from(record.windowEnd), record.readEvents.sorted().toTypedArray(),
            record.unreadEvents.sorted().toTypedArray(), record.notReadableEvents.sorted().toTypedArray(), tenantId, day,
        ).update()
        return PollStoreOutcome.STORED
    }

    /** The claimed read of [day] did not run or was not stored: [reason] is a code, never Google's text. */
    fun markUnavailable(tenantId: UUID, day: LocalDate, reason: String) {
        jdbc.sql("update admin_log_poll set unavailable_reason = ? where tenant_id = ? and poll_date = ? and not fetched")
            .params(reason.take(MAX_REASON), tenantId, day).update()
    }

    /**
     * Ruling 855: tenants the daily read may run for, by everything a row can answer: connected, weekly monitoring on, an admin
     * seen since [adminSeenAfter], no scan in flight, a latest finished scan started after [finishedStartedAfter], and a latest
     * scan of any outcome that is not [authFailed]. The day, the hour, the scope and payment are the caller's.
     */
    fun candidates(adminSeenAfter: Instant, finishedStartedAfter: Instant, authFailed: String): List<UUID> =
        jdbc.sql(
            """select t.id from tenant t
               join oauth_credential c on c.tenant_id = t.id
               join lateral (select j.status, j.error_code from scan_job j
                             where j.tenant_id = t.id order by j.started_at desc limit 1) latest on true
               where t.monitoring_enabled
                 and t.last_admin_seen_at >= ?
                 and not (latest.status = 'FAILED' and latest.error_code is not distinct from ?)
                 and not exists (select 1 from scan_job j where j.tenant_id = t.id and j.status in ('QUEUED', 'ROSTER_READY'))
                 and exists (select 1 from scan_job j where j.tenant_id = t.id and j.status in ('COMPLETE', 'PARTIAL') and j.started_at >= ?)
               order by t.id""",
        ).params(Timestamp.from(adminSeenAfter), authFailed, Timestamp.from(finishedStartedAfter)).query(UUID::class.java).list()

    private fun map(rs: ResultSet) = AdminLogPoll(
        tenantId = rs.getObject("tenant_id", UUID::class.java),
        pollDate = rs.getObject("poll_date", LocalDate::class.java),
        claimedAt = rs.getTimestamp("claimed_at").toInstant(),
        baseScanJobId = rs.getObject("base_scan_job_id", UUID::class.java),
        fetched = rs.getBoolean("fetched"),
        unavailableReason = rs.getString("unavailable_reason"),
        readFrom = rs.getTimestamp("read_from")?.toInstant(),
        windowEnd = rs.getTimestamp("window_end")?.toInstant(),
        readEvents = texts(rs, "read_events"),
        unreadEvents = texts(rs, "unread_events"),
        notReadableEvents = texts(rs, "not_readable_events"),
    )

    private fun texts(rs: ResultSet, column: String): Set<String> =
        (rs.getArray(column)?.array as? Array<*>)?.map { it as String }?.toSet().orEmpty()

    private companion object {
        const val MAX_REASON = 120
    }
}
