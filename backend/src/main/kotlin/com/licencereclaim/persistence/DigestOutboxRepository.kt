package com.licencereclaim.persistence

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.licencereclaim.digest.DigestFacts
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.Duration
import java.util.UUID

/**
 * One claimed `digest_outbox` row, as [DigestOutboxRepository.claimDue] returns it. [factsJson]
 * stays raw here and is parsed by [DigestOutboxRepository.parseFacts] per row, inside the
 * sender's own error handling: one unreadable row must not fail the whole claimed batch.
 */
data class DigestOutboxRow(
    val id: UUID,
    val tenantId: UUID,
    val scanJobId: UUID,
    val recipient: String,
    val factsJson: String,
    val attempts: Int,
)

/**
 * The digest outbox (`digest_outbox`, V13). One row per scheduled scan at most: [enqueue] is a
 * no-op on a scan that already has one, so a retried enqueue can never queue a second email.
 */
@Repository
class DigestOutboxRepository(private val jdbc: JdbcClient, private val mapper: ObjectMapper) {

    /** True when a row was written; false when this scan already had one. */
    fun enqueue(tenantId: UUID, scanJobId: UUID, recipient: String, facts: DigestFacts): Boolean =
        jdbc.sql(
            """insert into digest_outbox (id, tenant_id, scan_job_id, recipient, facts)
               values (?, ?, ?, ?, ?::jsonb)
               on conflict (scan_job_id) do nothing""",
        ).params(UUID.randomUUID(), tenantId, scanJobId, recipient, mapper.writeValueAsString(facts)).update() > 0

    /**
     * Claims up to [limit] rows that are due, in one statement: each claimed row's `attempts` is
     * raised and `last_attempt_at` stamped before it is returned, and `skip locked` keeps two
     * instances from claiming the same row. Due means: unsent, fewer than [maxAttempts] tries,
     * queued within [maxAge], and not tried within the current wait -- [retryAfter] after the
     * first failure, doubled after each later one, so the attempts spread across days rather
     * than being spent in the first hours of a mail outage (2026-10-25 audit).
     */
    fun claimDue(limit: Int, maxAttempts: Int, maxAge: Duration, retryAfter: Duration): List<DigestOutboxRow> =
        jdbc.sql(
            """update digest_outbox set attempts = attempts + 1, last_attempt_at = now()
               where id in (
                 select id from digest_outbox
                 where sent_at is null and attempts < ?
                   and created_at > now() - make_interval(secs => ?)
                   and (last_attempt_at is null
                        or last_attempt_at < now() - make_interval(secs => ? * power(2, greatest(attempts - 1, 0))))
                 order by created_at
                 limit ?
                 for update skip locked)
               returning id, tenant_id, scan_job_id, recipient, facts, attempts""",
        ).params(maxAttempts, maxAge.seconds, retryAfter.seconds, limit).query { rs, _ ->
            DigestOutboxRow(
                id = rs.getObject("id", UUID::class.java),
                tenantId = rs.getObject("tenant_id", UUID::class.java),
                scanJobId = rs.getObject("scan_job_id", UUID::class.java),
                recipient = rs.getString("recipient"),
                factsJson = rs.getString("facts"),
                attempts = rs.getInt("attempts"),
            )
        }.list()

    fun parseFacts(row: DigestOutboxRow): DigestFacts = mapper.readValue(row.factsJson)

    fun markSent(id: UUID, providerMessageId: String?) {
        jdbc.sql("update digest_outbox set sent_at = now(), provider_message_id = ?, last_error = null where id = ?")
            .params(providerMessageId, id).update()
    }

    fun markFailed(id: UUID, error: String) {
        jdbc.sql("update digest_outbox set last_error = ? where id = ?").params(error.take(500), id).update()
    }

    /** Closes a row for good without sending it: no further attempt will claim it. */
    fun markSkipped(id: UUID, reason: String) {
        jdbc.sql("update digest_outbox set last_error = ?, attempts = ? where id = ?")
            .params(reason, Int.MAX_VALUE, id).update()
    }

    /** Deletes rows queued more than [age] ago, sent or not. */
    fun pruneOlderThan(age: Duration): Int =
        jdbc.sql("delete from digest_outbox where created_at < now() - make_interval(secs => ?)")
            .param(age.seconds).update()
}
