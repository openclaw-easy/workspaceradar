package com.licencereclaim.persistence

import com.licencereclaim.agent.DataTransferRules.TransferStatus
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/** One approved data transfer (V54, data transfer spec §5.1): the leaver is [sourceSeatId], the new owner [recipientSeatId]. */
data class DataTransferRecord(
    val tenantId: UUID,
    val proposalId: UUID,
    val sourceSeatId: UUID,
    val recipientSeatId: UUID,
    val includeCalendar: Boolean,
    val status: TransferStatus,
    val actionId: UUID?,
    val googleTransferId: String?,
    val googleStatus: String?,
    val driveStatus: String?,
    val calendarStatus: String?,
    val requestedAt: Instant?,
    val checkedAt: Instant?,
    val nextCheckAt: Instant?,
    val finishedAt: Instant?,
    val createdAt: Instant,
)

/** What one status read learnt, to store (ruling 1063). */
data class TransferStatusUpdate(
    val status: TransferStatus,
    val googleStatus: String?,
    val driveStatus: String?,
    val calendarStatus: String?,
    val statusResponse: String?,
    val checkedAt: Instant,
    val nextCheckAt: Instant?,
    /** Set only when the row had none (found later in the transfer list); an id once kept is never replaced. */
    val googleTransferId: String? = null,
)

/** `data_transfer` (V54). Every statement is scoped by tenant. */
@Repository
class DataTransferRepository(private val jdbc: JdbcClient) {

    fun insert(tenantId: UUID, proposalId: UUID, sourceSeatId: UUID, recipientSeatId: UUID, includeCalendar: Boolean, now: Instant) {
        jdbc.sql(
            """insert into data_transfer (tenant_id, proposal_id, source_seat_id, recipient_seat_id, include_calendar, status, created_at)
               values (?, ?, ?, ?, ?, 'WAITING', ?)""",
        ).params(tenantId, proposalId, sourceSeatId, recipientSeatId, includeCalendar, Timestamp.from(now)).update()
    }

    fun find(tenantId: UUID, proposalId: UUID): DataTransferRecord? =
        jdbc.sql("$SELECT where tenant_id = ? and proposal_id = ?").params(tenantId, proposalId).query { rs, _ -> map(rs) }.optional().orElse(null)

    fun byProposals(tenantId: UUID, proposalIds: Collection<UUID>): Map<UUID, DataTransferRecord> =
        if (proposalIds.isEmpty()) emptyMap()
        else jdbc.sql("$SELECT where tenant_id = ? and proposal_id = any(?)").params(tenantId, proposalIds.toTypedArray())
            .query { rs, _ -> map(rs) }.list().associateBy { it.proposalId }

    /** The newest transfer of each leaver among [seatIds], whatever its state (the checklist shows it). */
    fun latestBySource(tenantId: UUID, seatIds: Collection<UUID>): Map<UUID, DataTransferRecord> =
        if (seatIds.isEmpty()) emptyMap()
        else jdbc.sql("$SELECT where tenant_id = ? and source_seat_id = any(?) order by created_at desc, proposal_id")
            .params(tenantId, seatIds.toTypedArray()).query { rs, _ -> map(rs) }.list()
            .groupBy { it.sourceSeatId }.mapValues { it.value.first() }

    /**
     * Ruling 1055: a transfer of [sourceSeatId] that is not over, other than [excluding]: waiting, asked for, under way, unconfirmed,
     * or with a status Radar does not know. While one exists, no other is approved or sent.
     */
    fun unfinishedForSource(tenantId: UUID, sourceSeatId: UUID, excluding: UUID? = null): DataTransferRecord? =
        jdbc.sql(
            """$SELECT d where tenant_id = ? and source_seat_id = ? and status not in ('COMPLETED', 'FAILED', 'NOT_SENT')
                 and (?::uuid is null or proposal_id <> ?::uuid)
                 and exists (select 1 from agent_proposal p where p.tenant_id = d.tenant_id and p.id = d.proposal_id
                             and (p.state in ('APPROVED', 'EXECUTED')))
               order by created_at desc limit 1""",
        ).params(tenantId, sourceSeatId, excluding, excluding).query { rs, _ -> map(rs) }.optional().orElse(null)

    /** Seats among [seatIds] with a transfer not yet over (an approved release warns about it, ruling 1071). */
    fun seatsWithUnfinished(tenantId: UUID, seatIds: Collection<UUID>): Set<UUID> =
        if (seatIds.isEmpty()) emptySet()
        else jdbc.sql(
            """select distinct d.source_seat_id from data_transfer d
               join agent_proposal p on p.tenant_id = d.tenant_id and p.id = d.proposal_id and p.state in ('APPROVED', 'EXECUTED')
               where d.tenant_id = ? and d.source_seat_id = any(?) and d.status not in ('COMPLETED', 'FAILED', 'NOT_SENT')""",
        ).params(tenantId, seatIds.toTypedArray()).query(UUID::class.java).list().toSet()

    /** Google accepted the request (the action is DONE): its id, its first answer, when to ask again. */
    fun markRequested(tenantId: UUID, proposalId: UUID, actionId: UUID, googleTransferId: String?, update: TransferStatusUpdate, requestedAt: Instant): Boolean =
        jdbc.sql(
            """update data_transfer set action_id = ?, google_transfer_id = ?, requested_at = ?,
                 status = ?, google_status = ?, drive_status = ?, calendar_status = ?, status_response = ?::jsonb, checked_at = ?, next_check_at = ?,
                 finished_at = case when ?::text in ('COMPLETED', 'FAILED') then ?::timestamptz else null end
               where tenant_id = ? and proposal_id = ?""",
        ).params(
            actionId, googleTransferId?.take(200), Timestamp.from(requestedAt),
            *statusParams(update), update.status.name, Timestamp.from(update.checkedAt), tenantId, proposalId,
        ).update() > 0

    /** The action ended without asking Google (failed or skipped before the request), or may have asked ([TransferStatus.UNCONFIRMED]). */
    fun markOutcome(tenantId: UUID, proposalId: UUID, actionId: UUID, status: TransferStatus): Boolean {
        require(status == TransferStatus.NOT_SENT || status == TransferStatus.UNCONFIRMED) { "an outcome without Google's acceptance is NOT_SENT or UNCONFIRMED, not $status" }
        return jdbc.sql("update data_transfer set action_id = ?, status = ?, next_check_at = null where tenant_id = ? and proposal_id = ?")
            .params(actionId, status.name, tenantId, proposalId).update() > 0
    }

    /** A later status read. A row already final is never moved back (a late answer cannot undo "completed"). */
    fun updateStatus(tenantId: UUID, proposalId: UUID, update: TransferStatusUpdate): Boolean =
        jdbc.sql(
            """update data_transfer set status = ?, google_status = ?, drive_status = ?, calendar_status = ?, status_response = ?::jsonb,
                 checked_at = ?, next_check_at = ?, finished_at = case when ?::text in ('COMPLETED', 'FAILED') then coalesce(finished_at, ?::timestamptz) else finished_at end,
                 google_transfer_id = coalesce(google_transfer_id, ?::text)
               where tenant_id = ? and proposal_id = ? and status not in ('COMPLETED', 'FAILED', 'NOT_SENT')""",
        ).params(*statusParams(update), update.status.name, Timestamp.from(update.checkedAt), update.googleTransferId?.take(200), tenantId, proposalId).update() > 0

    /** A read that did not answer: only when to try again changes. */
    fun deferCheck(tenantId: UUID, proposalId: UUID, nextCheckAt: Instant?): Boolean =
        jdbc.sql("update data_transfer set next_check_at = ? where tenant_id = ? and proposal_id = ? and status not in ('COMPLETED', 'FAILED', 'NOT_SENT')")
            .params(nextCheckAt?.let(Timestamp::from), tenantId, proposalId).update() > 0

    /** Every transfer of the tenant whose status is due to be read again at [now], oldest request first, at most [limit]. */
    fun due(tenantId: UUID, now: Instant, limit: Int): List<DataTransferRecord> =
        jdbc.sql("$SELECT where tenant_id = ? and next_check_at is not null and next_check_at <= ? order by requested_at, proposal_id limit ?")
            .params(tenantId, Timestamp.from(now), limit).query { rs, _ -> map(rs) }.list()

    /** The tenants [due] has something for. */
    fun tenantsDue(now: Instant): List<UUID> =
        jdbc.sql("select distinct tenant_id from data_transfer where next_check_at is not null and next_check_at <= ?")
            .param(Timestamp.from(now)).query(UUID::class.java).list()

    /**
     * Ruling 1053: whether each of [seatIds] was suspended on scan [jobId], from that scan's Directory read (`dormancy_verdict`); a
     * seat the scan did not list (gone, or archived: archived users have no verdict) is absent. A seat the Directory last listed as
     * archived is absent too.
     */
    fun suspendedOnScan(tenantId: UUID, jobId: UUID, seatIds: Collection<UUID>): Map<UUID, Boolean> =
        if (seatIds.isEmpty()) emptyMap()
        else jdbc.sql(
            """select v.seat_id, v.suspended from dormancy_verdict v join seat s on s.tenant_id = v.tenant_id and s.id = v.seat_id
               where v.tenant_id = ? and v.scan_job_id = ? and v.seat_id = any(?) and not s.archived""",
        ).params(tenantId, jobId, seatIds.toTypedArray()).query { rs, _ -> rs.getObject("seat_id", UUID::class.java) to rs.getBoolean("suspended") }.list().toMap()

    /** Ruling 1052: every account scan [jobId] listed as neither suspended nor archived, by address: who may receive the files. */
    fun activeOnScan(tenantId: UUID, jobId: UUID): List<Pair<UUID, String>> =
        jdbc.sql(
            """select s.id, s.primary_email from dormancy_verdict v join seat s on s.tenant_id = v.tenant_id and s.id = v.seat_id
               where v.tenant_id = ? and v.scan_job_id = ? and not v.suspended and not s.archived order by s.primary_email, s.id""",
        ).params(tenantId, jobId).query { rs, _ -> rs.getObject("id", UUID::class.java) to rs.getString("primary_email") }.list()

    private fun statusParams(u: TransferStatusUpdate): Array<Any?> = arrayOf(
        u.status.name, u.googleStatus?.take(60), u.driveStatus?.take(60), u.calendarStatus?.take(60), u.statusResponse,
        Timestamp.from(u.checkedAt), u.nextCheckAt?.let(Timestamp::from),
    )

    private fun map(rs: ResultSet) = DataTransferRecord(
        tenantId = rs.getObject("tenant_id", UUID::class.java),
        proposalId = rs.getObject("proposal_id", UUID::class.java),
        sourceSeatId = rs.getObject("source_seat_id", UUID::class.java),
        recipientSeatId = rs.getObject("recipient_seat_id", UUID::class.java),
        includeCalendar = rs.getBoolean("include_calendar"),
        status = TransferStatus.valueOf(rs.getString("status")),
        actionId = rs.getObject("action_id", UUID::class.java),
        googleTransferId = rs.getString("google_transfer_id"),
        googleStatus = rs.getString("google_status"),
        driveStatus = rs.getString("drive_status"),
        calendarStatus = rs.getString("calendar_status"),
        requestedAt = rs.getTimestamp("requested_at")?.toInstant(),
        checkedAt = rs.getTimestamp("checked_at")?.toInstant(),
        nextCheckAt = rs.getTimestamp("next_check_at")?.toInstant(),
        finishedAt = rs.getTimestamp("finished_at")?.toInstant(),
        createdAt = rs.getTimestamp("created_at").toInstant(),
    )

    private companion object {
        const val SELECT = """select tenant_id, proposal_id, source_seat_id, recipient_seat_id, include_calendar, status, action_id, google_transfer_id,
            google_status, drive_status, calendar_status, requested_at, checked_at, next_check_at, finished_at, created_at from data_transfer"""
    }
}
