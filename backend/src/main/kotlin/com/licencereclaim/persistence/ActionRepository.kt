package com.licencereclaim.persistence

import com.licencereclaim.agent.ActionOutcome
import com.licencereclaim.agent.ActionRecord
import com.licencereclaim.agent.ActionSchedule
import com.licencereclaim.agent.Proposal
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.agent.RecordedCall
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** One claim the reap marked UNKNOWN_OUTCOME; [held] is whether its proposal was still APPROVED and is now held. */
data class ReapedClaim(val tenantId: UUID, val proposalId: UUID, val held: Boolean)

/**
 * `action_evidence` (spec §2.3): the claim on an approval, then the Google calls verbatim. The
 * jsonb columns take a String cast with `?::jsonb` (Postgres keeps the content, normalising whitespace and key order); the writer already guarantees valid JSON
 * (the writer in `google/write/` wraps a non-JSON body as `{"raw": ...}`).
 */
/** One action as the CSV export reads it (ruling 491): Google's HTTP statuses, never its bodies. */
data class ActionExportRow(
    val id: UUID,
    val proposalId: UUID,
    val kind: ProposalKind,
    val subjectId: UUID?,
    val skuId: String?,
    val outcome: ActionOutcome,
    val reason: String?,
    val approvedBy: String?,
    val approvedAt: Instant?,
    val undoOfActionId: UUID?,
    val startedAt: Instant,
    val finishedAt: Instant?,
    val precheckStatus: Int?,
    val writeStatus: Int?,
    /** The date the approval was scheduled for (V47), kept on the evidence row; null for an immediate one. */
    val scheduledFor: LocalDate? = null,
)

@Repository
class ActionRepository(private val jdbc: JdbcClient) {

    /**
     * The claim: a RUNNING row. Null when the proposal already has one (the partial unique index), so a second runner stops.
     * `on conflict do nothing`, not a caught duplicate-key error: the claim runs inside the tenant-lock transaction, and a
     * failed insert would abort it, rolling back the checks made before it and failing the commit.
     * The proposal's schedule, if it has one, is copied onto the row (scheduled actions spec §3.2), so it outlives the proposal;
     * so is the moment of a Run now (ruling 657).
     */
    fun claim(tenantId: UUID, p: Proposal, productId: String?, approvedBy: String?, approvedAt: Instant?, now: Instant): UUID? {
        val s = p.schedule
        return jdbc.sql(
            """insert into action_evidence (id, tenant_id, proposal_id, kind, subject_id, sku_id, product_id, outcome, approved_by, approved_at, undo_of_action_id, started_at,
                                            scheduled_for, scheduled_zone, due_at, scheduled_at, run_now_at)
               values (?, ?, ?, ?, ?, ?, ?, 'RUNNING', ?, ?, ?, ?, ?, ?, ?, ?, ?)
               on conflict (tenant_id, proposal_id) where outcome = 'RUNNING' do nothing
               returning id""",
        ).params(
            UUID.randomUUID(), tenantId, p.id, p.kind.name, p.subjectId, p.skuId, productId, approvedBy, approvedAt?.let(Timestamp::from), p.undoOfActionId, Timestamp.from(now),
            s?.scheduledFor, s?.zone?.id, s?.dueAt?.let(Timestamp::from), s?.scheduledAt?.let(Timestamp::from), p.runNowAt?.let(Timestamp::from),
        ).query { rs, _ -> rs.getObject("id", UUID::class.java) }.optional().orElse(null)
    }

    /** The time on the clock `scan_job.started_at` is written by. */
    fun databaseNow(): Instant = jdbc.sql("select clock_timestamp()").query(Timestamp::class.java).single().toInstant()

    /**
     * Ends a claim with Google's calls verbatim. [moreCalls] are a data transfer's calls beyond the three slots (V54, data transfer
     * spec §5.2), kept as one jsonb array of `{endpoint, verb, request, status, response}` with each body as Google sent it; empty
     * leaves the column null, as on every other action.
     */
    fun finish(
        tenantId: UUID, id: UUID, precheck: RecordedCall?, write: RecordedCall?, outcome: ActionOutcome, reason: String?, now: Instant,
        identity: RecordedCall? = null, moreCalls: List<RecordedCall> = emptyList(),
    ): Boolean {
        require(outcome != ActionOutcome.RUNNING) { "finish ends a claim; it cannot leave it RUNNING" }
        return jdbc.sql(
            """update action_evidence set
                 precheck_endpoint = ?, precheck_verb = ?, precheck_request = ?::jsonb, precheck_status = ?, precheck_response = ?::jsonb,
                 write_endpoint = ?, write_verb = ?, write_request = ?::jsonb, write_status = ?, write_response = ?::jsonb,
                 identity_endpoint = ?, identity_verb = ?, identity_request = ?::jsonb, identity_status = ?, identity_response = ?::jsonb,
                 more_calls = ?::jsonb, outcome = ?, reason = ?, finished_at = ?
               where tenant_id = ? and id = ? and outcome = 'RUNNING'""",
        ).params(
            precheck?.endpoint, precheck?.verb, precheck?.requestJson, precheck?.status, precheck?.responseJson,
            write?.endpoint, write?.verb, write?.requestJson, write?.status, write?.responseJson,
            identity?.endpoint, identity?.verb, identity?.requestJson, identity?.status, identity?.responseJson,
            moreCallsJson(moreCalls), outcome.name, reason?.take(200), Timestamp.from(now), tenantId, id,
        ).update() > 0
    }

    /**
     * Data transfer spec §4.5, ruling 1066: an unknown transfer request settled by Google's transfer list. Only `outcome` and
     * `reason` change, as a scan's settlement does (ruling 24); Google's calls stay as recorded, and the list read that settled
     * it is added to [moreCalls]' end. False when the row is not this tenant's UNKNOWN_OUTCOME row.
     */
    fun settleUnknownTransfer(tenantId: UUID, id: UUID, outcome: ActionOutcome, reason: String, settledBy: RecordedCall): Boolean =
        jdbc.sql(
            """update action_evidence set outcome = ?, reason = ?, more_calls = coalesce(more_calls, '[]'::jsonb) || ?::jsonb
               where tenant_id = ? and id = ? and outcome = 'UNKNOWN_OUTCOME' and kind = 'TRANSFER_DATA'""",
        ).params(outcome.name, reason, moreCallsJson(listOf(settledBy)), tenantId, id).update() > 0

    /** Every unknown transfer request finished before [before], oldest first: what the transfer list may settle (ruling 1066). */
    fun unknownTransfers(tenantId: UUID, before: Instant): List<ActionRecord> =
        jdbc.sql("$SELECT where tenant_id = ? and kind = 'TRANSFER_DATA' and outcome = 'UNKNOWN_OUTCOME' and finished_at < ? and $STILL_OPEN order by started_at, id")
            .params(tenantId, Timestamp.from(before)).query { rs, _ -> map(rs) }.list()

    /** The tenants [unknownTransfers] has something for. */
    fun tenantsWithUnknownTransfers(before: Instant): List<UUID> =
        jdbc.sql("select distinct tenant_id from action_evidence where kind = 'TRANSFER_DATA' and outcome = 'UNKNOWN_OUTCOME' and finished_at < ? and $STILL_OPEN")
            .param(Timestamp.from(before)).query { rs, _ -> rs.getObject("tenant_id", UUID::class.java) }.list()

    private fun moreCallsJson(calls: List<RecordedCall>): String? {
        if (calls.isEmpty()) return null
        // Each body is already valid JSON (the writer guarantees it); it is embedded as JSON, not as a string, so it reads as sent.
        val nodes = calls.map { c ->
            MAPPER.createObjectNode().put("endpoint", c.endpoint).put("verb", c.verb).also { n ->
                n.set<com.fasterxml.jackson.databind.JsonNode>("request", MAPPER.readTree(c.requestJson))
                if (c.status == null) n.putNull("status") else n.put("status", c.status)
                n.set<com.fasterxml.jackson.databind.JsonNode>("response", c.responseJson?.let(MAPPER::readTree) ?: MAPPER.nullNode())
            }
        }
        return MAPPER.writeValueAsString(nodes)
    }

    private fun moreCallsOf(raw: String?): List<RecordedCall> {
        if (raw == null) return emptyList()
        val arr = MAPPER.readTree(raw)?.takeIf { it.isArray } ?: return emptyList()
        return arr.map { n ->
            RecordedCall(
                n.get("endpoint").asText(), n.get("verb").asText(), MAPPER.writeValueAsString(n.get("request")),
                n.get("status")?.takeIf { it.isInt }?.intValue(), n.get("response")?.takeIf { !it.isNull }?.let(MAPPER::writeValueAsString),
            )
        }
    }

    fun find(tenantId: UUID, id: UUID): ActionRecord? =
        jdbc.sql("$SELECT where tenant_id = ? and id = ?").params(tenantId, id).query { rs, _ -> map(rs) }.optional().orElse(null)

    /** Newest first; [page] is zero-based. */
    fun page(tenantId: UUID, page: Int, size: Int): List<ActionRecord> =
        jdbc.sql("$SELECT where tenant_id = ? order by started_at desc, id limit ? offset ?")
            .params(tenantId, size, page.toLong() * size).query { rs, _ -> map(rs) }.list()

    /**
     * Spec 2026-11-20 §5: every row of the tenant, newest first, at most [limit] (the CSV export). Ruling 491: only the columns the
     * file writes, so Google's request and response bodies (up to 10 000 rows of them) are never read for it.
     */
    fun export(tenantId: UUID, limit: Int): List<ActionExportRow> =
        jdbc.sql(
            """select id, proposal_id, kind, subject_id, sku_id, outcome, reason, approved_by, approved_at, undo_of_action_id,
                      started_at, finished_at, precheck_status, write_status, scheduled_for
               from action_evidence where tenant_id = ? order by started_at desc, id limit ?""",
        ).params(tenantId, limit).query { rs, _ ->
            fun status(col: String) = rs.getInt(col).let { if (rs.wasNull()) null else it }
            ActionExportRow(
                id = rs.getObject("id", UUID::class.java),
                proposalId = rs.getObject("proposal_id", UUID::class.java),
                kind = ProposalKind.valueOf(rs.getString("kind")),
                subjectId = rs.getObject("subject_id", UUID::class.java),
                skuId = rs.getString("sku_id"),
                outcome = ActionOutcome.valueOf(rs.getString("outcome")),
                reason = rs.getString("reason"),
                approvedBy = rs.getString("approved_by"),
                approvedAt = rs.getTimestamp("approved_at")?.toInstant(),
                undoOfActionId = rs.getObject("undo_of_action_id", UUID::class.java),
                startedAt = rs.getTimestamp("started_at").toInstant(),
                finishedAt = rs.getTimestamp("finished_at")?.toInstant(),
                precheckStatus = status("precheck_status"),
                writeStatus = status("write_status"),
                scheduledFor = rs.getObject("scheduled_for", LocalDate::class.java),
            )
        }.list()

    /** How many rows the tenant has, so the export can say when it kept only the newest. */
    fun count(tenantId: UUID): Int =
        jdbc.sql("select count(*) from action_evidence where tenant_id = ?").param(tenantId).query(Int::class.java).single()

    /** Finished actions since [since], newest first, for Home's "done recently". */
    fun recent(tenantId: UUID, since: Instant, limit: Int): List<ActionRecord> =
        jdbc.sql("$SELECT where tenant_id = ? and outcome <> 'RUNNING' and started_at >= ? order by started_at desc, id limit ?")
            .params(tenantId, Timestamp.from(since), limit).query { rs, _ -> map(rs) }.list()

    /** Actions that finished from [from] to [to], oldest first, however early they started. No limit: the executor runs at most 50 a day. */
    fun finishedBetween(tenantId: UUID, from: Instant, to: Instant): List<ActionRecord> =
        jdbc.sql("$SELECT where tenant_id = ? and outcome <> 'RUNNING' and finished_at >= ? and finished_at <= ? order by finished_at, id")
            .params(tenantId, Timestamp.from(from), Timestamp.from(to)).query { rs, _ -> map(rs) }.list()

    fun latestForProposal(tenantId: UUID, proposalId: UUID): ActionRecord? =
        jdbc.sql("$SELECT where tenant_id = ? and proposal_id = ? order by started_at desc, id limit 1")
            .params(tenantId, proposalId).query { rs, _ -> map(rs) }.optional().orElse(null)

    /** The newest action of each proposal in [proposalIds] that has one. */
    fun latestForProposals(tenantId: UUID, proposalIds: Collection<UUID>): Map<UUID, ActionRecord> {
        if (proposalIds.isEmpty()) return emptyMap()
        val out = LinkedHashMap<UUID, ActionRecord>()
        jdbc.sql("$SELECT where tenant_id = ? and proposal_id = any(?) order by started_at desc, id")
            .params(tenantId, proposalIds.toTypedArray()).query { rs, _ -> map(rs) }.list()
            .forEach { out.putIfAbsent(it.proposalId, it) }
        return out
    }

    /** For each action in [ids] that a DONE action undid: the action that undid it. */
    fun undoneBy(tenantId: UUID, ids: Collection<UUID>): Map<UUID, UUID> {
        if (ids.isEmpty()) return emptyMap()
        return jdbc.sql("select undo_of_action_id, id from action_evidence where tenant_id = ? and undo_of_action_id = any(?) and outcome = 'DONE'")
            .params(tenantId, ids.toTypedArray())
            .query { rs, _ -> rs.getObject("undo_of_action_id", UUID::class.java) to rs.getObject("id", UUID::class.java) }.list().toMap()
    }

    /** Attempts that reached, or may have reached, Google since [since]: what the daily rate counts (spec §4.3). */
    fun countSince(tenantId: UUID, since: Instant): Int =
        jdbc.sql("select count(*) from action_evidence where tenant_id = ? and started_at >= ? and outcome in ('RUNNING', 'DONE', 'FAILED', 'UNKNOWN_OUTCOME')")
            .params(tenantId, Timestamp.from(since)).query(Int::class.java).single()

    /** Whether any other action on [seatId] started after [after] and is running, done or of unknown outcome. */
    fun laterActionOnSeat(tenantId: UUID, seatId: UUID, after: Instant, excluding: UUID): Boolean =
        jdbc.sql(
            // Ruling 1069: a data transfer moves the leaver's files and changes nothing about the account, so it never stands in
            // the way of undoing a suspension.
            """select exists (select 1 from action_evidence where tenant_id = ? and subject_id = ? and id <> ? and kind <> 'TRANSFER_DATA'
                 and started_at > ? and outcome in ('RUNNING', 'DONE', 'UNKNOWN_OUTCOME'))""",
        ).params(tenantId, seatId, excluding, Timestamp.from(after)).query(Boolean::class.java).single()

    /** The same, for actions on that one licence of the seat. */
    fun laterActionOnLicence(tenantId: UUID, seatId: UUID, skuId: String?, after: Instant, excluding: UUID): Boolean =
        jdbc.sql(
            """select exists (select 1 from action_evidence where tenant_id = ? and subject_id = ? and sku_id is not distinct from ? and id <> ?
                 and started_at > ? and outcome in ('RUNNING', 'DONE', 'UNKNOWN_OUTCOME'))""",
        ).params(tenantId, seatId, skuId, excluding, Timestamp.from(after)).query(Boolean::class.java).single()

    /**
     * Whether a later action stands in the way of undoing [a], so the undo would not restore what the admin saw. For a release,
     * only on the same SKU: a suspension, or the release of another licence on the seat, does not touch the licence going back
     * (spec §4.4). For a suspension, anything on the seat. An action with no subject has nothing to undo on.
     */
    fun laterActionBlocksUndo(tenantId: UUID, a: ActionRecord): Boolean {
        val seat = a.subjectId ?: return true
        return if (a.kind == ProposalKind.RELEASE_LICENCE) laterActionOnLicence(tenantId, seat, a.skuId, a.startedAt, a.id)
        else laterActionOnSeat(tenantId, seat, a.startedAt, a.id)
    }

    /**
     * Closes the undo of every done suspension this scan shows unsuspended again (ruling 41). Only a scan that started after
     * the suspension finished: an earlier one may have read the seat before the write. Returns how many.
     */
    fun closeUndoOfUnsuspended(tenantId: UUID, jobId: UUID, scanStartedAt: Instant, now: Instant): Int =
        jdbc.sql(
            """update action_evidence a set undo_closed_at = ?
               where a.tenant_id = ? and a.kind = 'SUSPEND_USER' and a.outcome = 'DONE' and a.undo_closed_at is null and a.finished_at < ?
                 and exists (select 1 from dormancy_verdict v where v.tenant_id = a.tenant_id and v.scan_job_id = ? and v.seat_id = a.subject_id and not v.suspended)""",
        ).params(Timestamp.from(now), tenantId, Timestamp.from(scanStartedAt), jobId).update()

    /** Whether any attempt on [proposalId] ended UNKNOWN_OUTCOME: its write may have left, so it is never sent again (spec §4.3). */
    fun hasUnknownOutcome(tenantId: UUID, proposalId: UUID): Boolean =
        jdbc.sql("select exists (select 1 from action_evidence where tenant_id = ? and proposal_id = ? and outcome = 'UNKNOWN_OUTCOME')")
            .params(tenantId, proposalId).query(Boolean::class.java).single()

    /**
     * A claim older than [olderThan] belongs to a process that died mid-call: nobody knows whether the write left. The row
     * becomes UNKNOWN_OUTCOME and its proposal, if still APPROVED, is held for the next scan, in one statement: a reaper
     * that dies can leave neither half alone, so no unheld approval with an unknown outcome is left to run again (ruling 21).
     * Each reaped claim says whether its proposal was held (false: it had already left APPROVED, so there was nothing to hold).
     */
    fun reapStaleClaims(tenantId: UUID, olderThan: Instant, now: Instant, transferOlderThan: Instant = olderThan): List<ReapedClaim> =
        jdbc.sql(
            // Ruling 1087: a data transfer's claim is reaped only past its own, longer timeout.
            """with reaped as (
                 update action_evidence set outcome = 'UNKNOWN_OUTCOME', reason = 'CLAIM_TIMED_OUT', finished_at = ?
                 where tenant_id = ? and outcome = 'RUNNING'
                   and started_at < case when kind = 'TRANSFER_DATA' then ?::timestamptz else ?::timestamptz end
                 returning tenant_id, proposal_id
               ), held as (
                 update agent_proposal p set hold_reason = 'UNKNOWN_OUTCOME'
                 from reaped r where p.tenant_id = r.tenant_id and p.id = r.proposal_id and p.state = 'APPROVED'
                 returning p.tenant_id, p.id
               )
               select r.tenant_id, r.proposal_id, h.id is not null as held
               from reaped r left join held h on h.tenant_id = r.tenant_id and h.id = r.proposal_id""",
        ).params(Timestamp.from(now), tenantId, Timestamp.from(transferOlderThan), Timestamp.from(olderThan)).query { rs, _ ->
            ReapedClaim(rs.getObject("tenant_id", UUID::class.java), rs.getObject("proposal_id", UUID::class.java), rs.getBoolean("held"))
        }.list()

    /**
     * Ruling 1089 (M-7): whether [actionId] is still this run's live claim: RUNNING and started after [olderThan]. Read right before a
     * transfer's request, so a claim the reaper already gave up on (and the transfer list may already have settled) sends nothing.
     */
    fun stillClaimed(tenantId: UUID, actionId: UUID, olderThan: Instant): Boolean =
        jdbc.sql("select exists (select 1 from action_evidence where tenant_id = ? and id = ? and outcome = 'RUNNING' and started_at >= ?)")
            .params(tenantId, actionId, Timestamp.from(olderThan)).query(Boolean::class.java).single()

    /** The tenants [reapStaleClaims] has something to do for (at the shorter timeout: the reap itself applies each kind's own). */
    fun tenantsWithStaleClaims(olderThan: Instant): List<UUID> =
        jdbc.sql("select distinct tenant_id from action_evidence where outcome = 'RUNNING' and started_at < ?")
            .param(Timestamp.from(olderThan)).query { rs, _ -> rs.getObject("tenant_id", UUID::class.java) }.list()

    /** Retention: 365 days (spec §2.3). */
    fun pruneFinishedBefore(cutoff: Instant): Int =
        jdbc.sql("delete from action_evidence where outcome <> 'RUNNING' and finished_at < ?").param(Timestamp.from(cutoff)).update()

    private fun call(rs: ResultSet, prefix: String): RecordedCall? {
        val endpoint = rs.getString("${prefix}_endpoint") ?: return null
        return RecordedCall(endpoint, rs.getString("${prefix}_verb"), rs.getString("${prefix}_request"),
            rs.getInt("${prefix}_status").let { if (rs.wasNull()) null else it }, rs.getString("${prefix}_response"))
    }

    private fun map(rs: ResultSet) = ActionRecord(
        id = rs.getObject("id", UUID::class.java),
        tenantId = rs.getObject("tenant_id", UUID::class.java),
        proposalId = rs.getObject("proposal_id", UUID::class.java),
        kind = ProposalKind.valueOf(rs.getString("kind")),
        subjectId = rs.getObject("subject_id", UUID::class.java),
        skuId = rs.getString("sku_id"),
        productId = rs.getString("product_id"),
        precheck = call(rs, "precheck"),
        write = call(rs, "write"),
        outcome = ActionOutcome.valueOf(rs.getString("outcome")),
        reason = rs.getString("reason"),
        approvedBy = rs.getString("approved_by"),
        approvedAt = rs.getTimestamp("approved_at")?.toInstant(),
        undoOfActionId = rs.getObject("undo_of_action_id", UUID::class.java),
        startedAt = rs.getTimestamp("started_at").toInstant(),
        finishedAt = rs.getTimestamp("finished_at")?.toInstant(),
        identity = call(rs, "identity"),
        undoClosedAt = rs.getTimestamp("undo_closed_at")?.toInstant(),
        scheduled = rs.getDate("scheduled_for")?.let { date ->
            ActionSchedule(date.toLocalDate(), ZoneId.of(rs.getString("scheduled_zone")), rs.getTimestamp("due_at").toInstant(), rs.getTimestamp("scheduled_at").toInstant())
        },
        runNowAt = rs.getTimestamp("run_now_at")?.toInstant(),
        moreCalls = moreCallsOf(rs.getString("more_calls")),
    )

    private companion object {
        val MAPPER = com.fasterxml.jackson.databind.ObjectMapper()
        /** Ruling 1100: an unknown transfer whose approval is still open; one closed UNRESOLVED is never read for again. */
        const val STILL_OPEN = """exists (select 1 from agent_proposal p where p.tenant_id = action_evidence.tenant_id and p.id = action_evidence.proposal_id and p.state = 'APPROVED')"""
        const val SELECT = """select id, tenant_id, proposal_id, kind, subject_id, sku_id, product_id, more_calls,
            precheck_endpoint, precheck_verb, precheck_request, precheck_status, precheck_response,
            write_endpoint, write_verb, write_request, write_status, write_response,
            identity_endpoint, identity_verb, identity_request, identity_status, identity_response,
            outcome, reason, approved_by, approved_at, undo_of_action_id, started_at, finished_at, undo_closed_at,
            scheduled_for, scheduled_zone, due_at, scheduled_at, run_now_at from action_evidence"""
    }
}
