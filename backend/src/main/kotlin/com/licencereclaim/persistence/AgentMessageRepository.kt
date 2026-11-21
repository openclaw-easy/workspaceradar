package com.licencereclaim.persistence

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.licencereclaim.agent.BriefingFacts
import com.licencereclaim.agent.RoutineKind
import com.licencereclaim.insight.WrittenBy
import com.licencereclaim.mail.SesMessageIds
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * One `agent_message` row. [factsJson] stays raw: it is parsed per row by [AgentMessageRepository.parseFacts]
 * inside the sender's own error handling, so one unreadable row cannot fail a claimed batch. Bodies are
 * empty strings from [AgentMessageRepository.page] and after [AgentMessageRepository.pruneBodiesOlderThan].
 */
data class QueuedMessage(
    val id: UUID, val tenantId: UUID, val routineKind: RoutineKind, val periodKey: String, val scanJobId: UUID?,
    val recipient: String, val messageId: String, val subject: String, val factsJson: String,
    val renderedText: String, val renderedHtml: String, val writtenBy: WrittenBy, val proposalIds: List<UUID>,
    val sample: Boolean, val createdAt: Instant, val attempts: Int, val sentAt: Instant?, val lastError: String?,
    /** The body names seats: the names-in-email setting was on when it was queued, and it had lines to name. */
    val namesSeats: Boolean = false,
    /** The release proposals the one "approve all" link in this message covers, frozen at queue time. */
    val batchProposalIds: List<UUID> = emptyList(),
    /** The Message-ID the recipient sees (SES replaces ours); set once sent. */
    val sentMessageId: String? = null,
)

/**
 * The agent's outbox (`agent_message`, V24). `(tenant, routine, period)` is unique, so a sweep that
 * runs twice for one period cannot queue two emails.
 */
@Repository
class AgentMessageRepository(private val jdbc: JdbcClient, private val mapper: ObjectMapper) {

    /** The new row's id, or null when this (tenant, routine, period) already has a message. */
    fun enqueue(
        tenantId: UUID, routineKind: RoutineKind, periodKey: String, scanJobId: UUID?, recipient: String,
        messageId: String, subject: String,
        /** A briefing's [BriefingFacts], or a same-day alert's own facts (admin-log poll spec §4.3): stored as JSON either way. */
        facts: Any, text: String, html: String,
        writtenBy: WrittenBy, proposalIds: List<UUID>, sample: Boolean, namesSeats: Boolean = false,
        id: UUID = UUID.randomUUID(), batchProposalIds: List<UUID> = emptyList(),
        /** When the message's facts were read; null for the database's now(). The weekly passes its DONE window's end. */
        createdAt: Instant? = null,
    ): UUID? {
        val written = jdbc.sql(
            """insert into agent_message (id, tenant_id, routine_kind, period_key, scan_job_id, recipient, message_id, subject,
                 facts, rendered_text, rendered_html, written_by, proposal_ids, sample, names_seats, batch_proposal_ids, created_at)
               values (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?, ?, ?, coalesce(?::timestamptz, now()))
               on conflict (tenant_id, routine_kind, period_key) do nothing""",
        ).params(
            id, tenantId, routineKind.name, periodKey, scanJobId, recipient, messageId, subject,
            mapper.writeValueAsString(facts), text, html, writtenBy.name, proposalIds.toTypedArray(), sample, namesSeats,
            batchProposalIds.toTypedArray(), createdAt?.let(Timestamp::from),
        ).update()
        return if (written > 0) id else null
    }

    /**
     * Claims up to [limit] due rows in one statement, raising `attempts` and stamping `last_attempt_at`
     * before returning them; `skip locked` keeps two instances off the same row. Due: unsent, under
     * [maxAttempts], queued within [maxAge], and not tried within the current wait -- [retryAfter]
     * after the first failure, doubled after each later one.
     */
    fun claimDue(limit: Int, maxAttempts: Int, maxAge: Duration, retryAfter: Duration): List<QueuedMessage> =
        jdbc.sql(
            """update agent_message set attempts = attempts + 1, last_attempt_at = now()
               where id in (
                 select id from agent_message
                 where sent_at is null and attempts < ?
                   and created_at > now() - make_interval(secs => ?)
                   and (last_attempt_at is null
                        or last_attempt_at < now() - make_interval(secs => ? * power(2, greatest(attempts - 1, 0))))
                 order by created_at
                 limit ?
                 for update skip locked)
               returning *""",
        ).params(maxAttempts, maxAge.seconds, retryAfter.seconds, limit).query { rs, _ -> map(rs, bodies = true) }.list()

    fun parseFacts(m: QueuedMessage): BriefingFacts = mapper.readValue(m.factsJson)

    fun markSent(id: UUID, providerMessageId: String?) {
        jdbc.sql("update agent_message set sent_at = now(), provider_message_id = ?, sent_message_id = ?, last_error = null where id = ?")
            .params(providerMessageId, providerMessageId?.let(SesMessageIds::header), id).update()
    }

    /** The template's version of a row about to be sent, naming no seat: what it holds stays what went out. */
    fun replaceBody(id: UUID, subject: String, text: String, html: String) {
        jdbc.sql("update agent_message set subject = ?, rendered_text = ?, rendered_html = ?, written_by = ?, names_seats = false where id = ?")
            .params(subject, text, html, WrittenBy.TEMPLATE.name, id).update()
    }

    fun markFailed(id: UUID, error: String) {
        jdbc.sql("update agent_message set last_error = ? where id = ?").params(error.take(500), id).update()
    }

    /** Closes a row for good without sending it: no further attempt will claim it. */
    fun markSkipped(id: UUID, reason: String) {
        jdbc.sql("update agent_message set last_error = ?, attempts = ? where id = ?")
            .params(reason.take(500), Int.MAX_VALUE, id).update()
    }

    fun lastSentAt(tenantId: UUID, kind: RoutineKind): Instant? =
        jdbc.sql("select max(sent_at) from agent_message where tenant_id = ? and routine_kind = ?")
            .params(tenantId, kind.name).query { rs, _ -> rs.getTimestamp(1)?.toInstant() }.single()

    /**
     * When the latest real weekly briefing that went out was composed (its `created_at`): where the next one's DONE window
     * starts and what a quiet week says nothing changed since. The same rows as [lastBriefingSentAt].
     */
    fun lastBriefingQueuedAt(tenantId: UUID): Instant? =
        jdbc.sql(
            """select max(created_at) from agent_message
               where tenant_id = ? and routine_kind = 'WEEKLY_BRIEFING' and not sample and period_key not like 'paused|%' and sent_at is not null""",
        ).param(tenantId).query { rs, _ -> rs.getTimestamp(1)?.toInstant() }.single()

    /** Latest real weekly briefing sent: not the sample, not the paused notice, not another routine. */
    fun lastBriefingSentAt(tenantId: UUID): Instant? =
        jdbc.sql(
            """select max(sent_at) from agent_message
               where tenant_id = ? and routine_kind = 'WEEKLY_BRIEFING' and not sample and period_key not like 'paused|%'""",
        ).param(tenantId).query { rs, _ -> rs.getTimestamp(1)?.toInstant() }.single()

    /** Newest first, without bodies. [page] is zero-based. */
    fun page(tenantId: UUID, page: Int, size: Int): List<QueuedMessage> =
        jdbc.sql(
            """select id, tenant_id, routine_kind, period_key, scan_job_id, recipient, message_id, subject, facts,
                      '' as rendered_text, '' as rendered_html, written_by, proposal_ids, sample, created_at, attempts, sent_at, last_error, names_seats, batch_proposal_ids, sent_message_id
               from agent_message where tenant_id = ? order by created_at desc, id limit ? offset ?""",
        ).params(tenantId, size, page.toLong() * size).query { rs, _ -> map(rs, bodies = false) }.list()

    /** By id alone: the link page knows the tenant only from the token, and compares. */
    fun findById(id: UUID): QueuedMessage? =
        jdbc.sql("select * from agent_message where id = ?").param(id)
            .query { rs, _ -> map(rs, bodies = true) }.optional().orElse(null)

    fun find(tenantId: UUID, id: UUID): QueuedMessage? =
        jdbc.sql("select * from agent_message where tenant_id = ? and id = ?").params(tenantId, id)
            .query { rs, _ -> map(rs, bodies = true) }.optional().orElse(null)

    /** Blanks the bodies of rows created more than [age] ago and keeps the rows (the history list stays). */
    fun pruneBodiesOlderThan(age: Duration): Int =
        jdbc.sql(
            """update agent_message set rendered_text = '', rendered_html = ''
               where created_at < now() - make_interval(secs => ?) and (rendered_text <> '' or rendered_html <> '')""",
        ).param(age.seconds).update()

    /** Deletes rows created more than [age] ago, sent or not. */
    fun pruneOlderThan(age: Duration): Int =
        jdbc.sql("delete from agent_message where created_at < now() - make_interval(secs => ?)").param(age.seconds).update()

    private fun map(rs: ResultSet, bodies: Boolean) = QueuedMessage(
        id = rs.getObject("id", UUID::class.java),
        tenantId = rs.getObject("tenant_id", UUID::class.java),
        routineKind = RoutineKind.valueOf(rs.getString("routine_kind")),
        periodKey = rs.getString("period_key"),
        scanJobId = rs.getObject("scan_job_id", UUID::class.java),
        recipient = rs.getString("recipient"),
        messageId = rs.getString("message_id"),
        subject = rs.getString("subject"),
        factsJson = rs.getString("facts"),
        renderedText = if (bodies) rs.getString("rendered_text") else "",
        renderedHtml = if (bodies) rs.getString("rendered_html") else "",
        writtenBy = WrittenBy.valueOf(rs.getString("written_by")),
        proposalIds = (rs.getArray("proposal_ids").array as Array<*>).map { it as UUID },
        sample = rs.getBoolean("sample"),
        createdAt = rs.getTimestamp("created_at").toInstant(),
        attempts = rs.getInt("attempts"),
        sentAt = rs.getTimestamp("sent_at")?.toInstant(),
        lastError = rs.getString("last_error"),
        namesSeats = rs.getBoolean("names_seats"),
        batchProposalIds = (rs.getArray("batch_proposal_ids").array as Array<*>).map { it as UUID },
        sentMessageId = rs.getString("sent_message_id"),
    )
}
