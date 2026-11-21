package com.licencereclaim.persistence

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.google.AdminLogGroup
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** Spec 2026-11-19 (admin log) §1.3: what one scan's read of the log could see. */
data class AdminLogScanRecord(
    val fetched: Boolean,
    val unavailableReason: String?,
    val windowEnd: Instant,
    val readEvents: Set<String>,
    val unreadEvents: Set<String>,
    val notReadableEvents: Set<String>,
    val unmatchedTargets: Int,
) {
    /** Ruling 207: nothing of the log is known on this scan. */
    val wholeLogUnread: Boolean get() = !fetched || readEvents.isEmpty()

    /**
     * Ruling 402: this read as the admin log's consumers see it, the `admin` names alone, so a login warning is never an admin
     * change and an unread login name never makes the admin log partly unread. [unmatchedTargets] already counts admin names only.
     */
    val admin: AdminLogScanRecord get() = only(AdminLogEvents.ADMIN_NAMES)

    /** Spec 2026-11-20 §4: the `login` warnings alone. [unmatchedTargets] is not theirs, so it is 0 here. */
    val login: AdminLogScanRecord get() = only(AdminLogEvents.LOGIN_NAMES).copy(unmatchedTargets = 0)

    private fun only(names: Set<String>) = copy(
        readEvents = readEvents intersect names, unreadEvents = unreadEvents intersect names, notReadableEvents = notReadableEvents intersect names,
    )

    fun windowStart(group: AdminLogGroup): Instant = windowEnd.minus(group.window)

    /**
     * Rulings 255, 269, 286: where this read of every one of [names] begins, as a date in [zone]: the latest window start of
     * their groups, never earlier than [today] minus the group's window (pruning has dropped what is older). Null for no known name.
     */
    fun readSince(names: Set<String>, zone: ZoneId, today: LocalDate): LocalDate? =
        names.mapNotNull(AdminLogEvents::group).maxOfOrNull { g -> maxOf(windowStart(g).atZone(zone).toLocalDate(), today.minusDays(g.window.toDays())) }
}

enum class AdminLogActorKind { SEAT, OUTSIDE, SYSTEM, UNKNOWN }
enum class AdminLogTargetKind { SEAT, UNMATCHED, NONE }

/** One stored event. [actorDomain] is set only for OUTSIDE; [targetSeatId] only when matched. */
data class AdminLogEventRow(
    val key: String,
    val name: String,
    val group: AdminLogGroup,
    val occurredAt: Instant,
    val actorKind: AdminLogActorKind,
    val actorSeatId: UUID?,
    val actorDomain: String?,
    val targetKind: AdminLogTargetKind,
    val targetSeatId: UUID?,
    val details: Map<String, Any?>,
    val firstScanJobId: UUID,
    val firstSeenAt: Instant,
    /**
     * Admin-log poll spec (2026-11-21), ruling 881: stored by the daily read without matching every address it names. The next
     * scan's read of the event replaces who, whom and details with its own. Always false for a row a scan stored first.
     */
    val provisional: Boolean = false,
)

/** A finished earlier scan's read: what "new on S" is measured against (spec §2.1, ruling 199). */
data class EarlierAdminLogRead(val scanJobId: UUID, val windowEnd: Instant, val readEvents: Set<String>)

@Repository
class AdminLogRepository(private val jdbc: JdbcClient, private val jdbcTemplate: JdbcTemplate, private val mapper: ObjectMapper) {

    /**
     * The scan row, replacing the job's earlier one, and every event: inserted once per tenant, and on a repeat only a seat
     * this scan can match where none was is filled in (spec §1.3). Only while the job is in flight, under its row lock.
     */
    @Transactional
    fun save(tenantId: UUID, jobId: UUID, scan: AdminLogScanRecord, events: List<AdminLogEventRow>) {
        jdbc.lockJobInFlight(tenantId, jobId)
        jdbc.sql("delete from admin_log_scan where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
        jdbc.sql(
            """insert into admin_log_scan (scan_job_id, tenant_id, fetched, unavailable_reason, window_end, read_events, unread_events,
                                           not_readable_events, unmatched_targets)
               values (?, ?, ?, ?, ?, ?::text[], ?::text[], ?::text[], ?)""",
        ).params(
            jobId, tenantId, scan.fetched, scan.unavailableReason, Timestamp.from(scan.windowEnd),
            scan.readEvents.sorted().toTypedArray(), scan.unreadEvents.sorted().toTypedArray(), scan.notReadableEvents.sorted().toTypedArray(),
            scan.unmatchedTargets,
        ).update()
        // In key order: two in-flight jobs of one tenant then take the rows' locks in the same order and cannot deadlock.
        val rows = events.distinctBy { it.key }.sortedBy { it.key }
        if (rows.isEmpty()) return
        jdbcTemplate.batchUpdate(UPSERT, rows.map {
            val details = mapper.writeValueAsString(it.details)
            arrayOf<Any?>(
                tenantId, it.key, it.name, it.group.name, Timestamp.from(it.occurredAt), it.actorKind.name, it.actorSeatId, it.actorDomain,
                it.targetSeatId, it.targetKind.name, details, details, it.firstScanJobId, Timestamp.from(it.firstSeenAt), it.provisional,
            )
        })
        // A row a scan stores first is never provisional (ruling 881): the flag above only told the conflict clause whether this
        // scan matched (ruling 899). Same transaction, so no reader sees it set.
        jdbc.sql("update admin_log_event set provisional = false where tenant_id = ? and first_scan_job_id = ? and provisional")
            .params(tenantId, jobId).update()
    }

    /**
     * Admin-log poll spec (2026-11-21) §2.3, ruling 858: the daily read's events, inserted only where none is stored. A stored
     * row is never changed by a poll, so a scan's view and matches stay its own. Call inside the poll's save transaction.
     * Returns the keys inserted.
     */
    fun insertNew(tenantId: UUID, events: List<AdminLogEventRow>): Set<String> {
        val rows = events.distinctBy { it.key }.sortedBy { it.key }
        if (rows.isEmpty()) return emptySet()
        val counts = jdbcTemplate.batchUpdate(INSERT_NEW, rows.map {
            val details = mapper.writeValueAsString(it.details)
            arrayOf<Any?>(
                tenantId, it.key, it.name, it.group.name, Timestamp.from(it.occurredAt), it.actorKind.name, it.actorSeatId, it.actorDomain,
                it.targetSeatId, it.targetKind.name, details, details, it.firstScanJobId, Timestamp.from(it.firstSeenAt), it.provisional,
            )
        })
        return rows.zip(counts.toList()).filter { (_, n) -> n > 0 }.map { it.first.key }.toSet()
    }

    /**
     * Ruling 873: the same-day alert's candidates, events of [names] that occurred after [after] and at or before [until] and
     * were never in an alert, whoever stored them. Newest first.
     */
    fun alertCandidates(tenantId: UUID, names: Set<String>, after: Instant, until: Instant): List<AdminLogEventRow> =
        jdbc.sql(
            """$SELECT where tenant_id = ? and event_name = any(?::text[]) and occurred_at > ? and occurred_at <= ? and alerted_on is null
               order by occurred_at desc, event_key""",
        ).params(tenantId, names.sorted().toTypedArray(), Timestamp.from(after), Timestamp.from(until)).query { rs, _ -> map(rs) }.list()

    /** Ruling 874: [keys] were counted by the alert of [day]; only a key never alerted is marked. Returns how many were marked. */
    fun markAlerted(tenantId: UUID, keys: Collection<String>, day: LocalDate): Int =
        if (keys.isEmpty()) 0
        else jdbc.sql("update admin_log_event set alerted_on = ? where tenant_id = ? and event_key = any(?::text[]) and alerted_on is null")
            .params(day, tenantId, keys.sorted().toTypedArray()).update()

    fun scan(tenantId: UUID, jobId: UUID): AdminLogScanRecord? =
        jdbc.sql(
            """select fetched, unavailable_reason, window_end, read_events, unread_events, not_readable_events, unmatched_targets
               from admin_log_scan where tenant_id = ? and scan_job_id = ?""",
        ).params(tenantId, jobId).query { rs, _ ->
            AdminLogScanRecord(
                rs.getBoolean("fetched"), rs.getString("unavailable_reason"), rs.getTimestamp("window_end").toInstant(),
                texts(rs, "read_events"), texts(rs, "unread_events"), texts(rs, "not_readable_events"), rs.getInt("unmatched_targets"),
            )
        }.optional().orElse(null)

    /**
     * Spec §1.3, "a scan's view": events of a name [scan] read, at or before its read, after [nonSettingsFrom] (settings after
     * [settingsFrom]). Newest first. Nothing when the scan read nothing. With [targetSeats], only the events matched to one of
     * those seats (the leaver checklist of a few seats need not read the whole 180 days).
     */
    fun view(
        tenantId: UUID, scan: AdminLogScanRecord,
        nonSettingsFrom: Instant = scan.windowStart(AdminLogGroup.ACCOUNTS),
        settingsFrom: Instant = scan.windowStart(AdminLogGroup.SETTINGS),
        targetSeats: Set<UUID>? = null,
    ): List<AdminLogEventRow> {
        if (scan.wholeLogUnread || targetSeats?.isEmpty() == true) return emptyList()
        val bySeat = if (targetSeats == null) "" else " and target_kind = 'SEAT' and target_seat_id = any(?::uuid[])"
        val params = listOfNotNull<Any>(
            tenantId, scan.readEvents.sorted().toTypedArray(), Timestamp.from(scan.windowEnd), Timestamp.from(settingsFrom), Timestamp.from(nonSettingsFrom),
            targetSeats?.sorted()?.toTypedArray(),
        )
        return jdbc.sql(
            """$SELECT where tenant_id = ? and event_name = any(?::text[]) and occurred_at <= ?
                 and occurred_at > case when event_group = 'SETTINGS' then ?::timestamptz else ?::timestamptz end$bySeat
               order by occurred_at desc, event_key""",
        ).params(params)
            .query { rs, _ -> map(rs) }.list()
    }

    /** Finished scans' reads (COMPLETE or PARTIAL) whose read ran before [before], newest first. */
    fun earlierReads(tenantId: UUID, before: Instant): List<EarlierAdminLogRead> =
        jdbc.sql(
            """select s.scan_job_id, s.window_end, s.read_events from admin_log_scan s
               join scan_job j on j.tenant_id = s.tenant_id and j.id = s.scan_job_id
               where s.tenant_id = ? and s.fetched and s.window_end < ? and j.status in ('COMPLETE', 'PARTIAL')
               order by s.window_end desc limit 400""",
        ).params(tenantId, Timestamp.from(before)).query { rs, _ ->
            EarlierAdminLogRead(rs.getObject("scan_job_id", UUID::class.java), rs.getTimestamp("window_end").toInstant(), texts(rs, "read_events"))
        }.list()

    /** Spec §1.3 retention: an event goes once it is older than its group's window, never kept longer than Radar reads it. */
    fun pruneOutsideWindows(now: Instant): Int =
        jdbc.sql("delete from admin_log_event where occurred_at < case when event_group = 'SETTINGS' then ?::timestamptz else ?::timestamptz end")
            .params(Timestamp.from(now.minus(AdminLogGroup.SETTINGS.window)), Timestamp.from(now.minus(AdminLogGroup.ACCOUNTS.window)))
            .update()

    private fun map(rs: ResultSet): AdminLogEventRow {
        @Suppress("UNCHECKED_CAST")
        val details = mapper.readValue(rs.getString("details"), Map::class.java) as Map<String, Any?>
        return AdminLogEventRow(
            key = rs.getString("event_key"), name = rs.getString("event_name"), group = AdminLogGroup.valueOf(rs.getString("event_group")),
            occurredAt = rs.getTimestamp("occurred_at").toInstant(), actorKind = AdminLogActorKind.valueOf(rs.getString("actor_kind")),
            actorSeatId = rs.getObject("actor_seat_id", UUID::class.java), actorDomain = rs.getString("actor_domain"),
            targetKind = AdminLogTargetKind.valueOf(rs.getString("target_kind")), targetSeatId = rs.getObject("target_seat_id", UUID::class.java),
            details = details, firstScanJobId = rs.getObject("first_scan_job_id", UUID::class.java),
            firstSeenAt = rs.getTimestamp("first_seen_at").toInstant(),
            provisional = rs.getBoolean("provisional"),
        )
    }

    private fun texts(rs: ResultSet, column: String): Set<String> =
        (rs.getArray(column)?.array as? Array<*>)?.map { it as String }?.toSet().orEmpty()

    companion object {
        /**
         * The column's own check is 4000 bytes of `details::text`; above it the event is kept with no details (ruling 204). Measured
         * in SQL on the jsonb's own text, which prints ": " and ", " and so runs longer than Jackson's compact form (ruling 241).
         */
        const val MAX_DETAILS_BYTES = 4000
        private const val OMITTED = """{"omitted":true}"""
        private const val SELECT = """select event_key, event_name, event_group, occurred_at, actor_kind, actor_seat_id, actor_domain,
                                             target_kind, target_seat_id, details, first_scan_job_id, first_seen_at, provisional from admin_log_event"""
        private const val INSERT_NEW = """insert into admin_log_event (tenant_id, event_key, event_name, event_group, occurred_at, actor_kind, actor_seat_id,
                                                       actor_domain, target_seat_id, target_kind, details, first_scan_job_id, first_seen_at, provisional)
               values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?,
                       case when octet_length(?::jsonb::text) <= $MAX_DETAILS_BYTES then ?::jsonb else '$OMITTED'::jsonb end, ?, ?, ?)
               on conflict (tenant_id, event_key) do nothing"""
        private const val UPSERT = """insert into admin_log_event (tenant_id, event_key, event_name, event_group, occurred_at, actor_kind, actor_seat_id,
                                                       actor_domain, target_seat_id, target_kind, details, first_scan_job_id, first_seen_at, provisional)
               values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?,
                       case when octet_length(?::jsonb::text) <= $MAX_DETAILS_BYTES then ?::jsonb else '$OMITTED'::jsonb end, ?, ?, ?)
               on conflict (tenant_id, event_key) do update set
                 target_seat_id = case when admin_log_event.provisional and not excluded.provisional then excluded.target_seat_id else coalesce(admin_log_event.target_seat_id, excluded.target_seat_id) end,
                 target_kind = case when admin_log_event.provisional and not excluded.provisional then excluded.target_kind
                                    when admin_log_event.target_seat_id is null and excluded.target_seat_id is not null then 'SEAT' else admin_log_event.target_kind end,
                 actor_seat_id = case when admin_log_event.provisional and not excluded.provisional then excluded.actor_seat_id else coalesce(admin_log_event.actor_seat_id, excluded.actor_seat_id) end,
                 actor_kind = case when admin_log_event.provisional and not excluded.provisional then excluded.actor_kind
                                   when admin_log_event.actor_seat_id is null and excluded.actor_seat_id is not null then 'SEAT' else admin_log_event.actor_kind end,
                 actor_domain = case when admin_log_event.provisional and not excluded.provisional then excluded.actor_domain
                                     when admin_log_event.actor_seat_id is null and excluded.actor_seat_id is not null then null else admin_log_event.actor_domain end,
                 -- Rulings 881, 899: what a scan that matched reads of a row the daily read could not match is the row, once; a scan
                 -- that matched nobody leaves it provisional. first_seen_at never moves.
                 details = case when admin_log_event.provisional and not excluded.provisional then excluded.details else admin_log_event.details end,
                 provisional = admin_log_event.provisional and excluded.provisional"""
    }
}
