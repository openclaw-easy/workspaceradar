package com.licencereclaim.persistence

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.licencereclaim.insight.BriefFacts
import com.licencereclaim.insight.BriefText
import com.licencereclaim.insight.WrittenBy
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.support.TransactionTemplate
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

data class StoredBrief(
    val jobId: UUID, val factsHash: String, val facts: BriefFacts, val text: BriefText,
    val writtenBy: WrittenBy, val modelId: String?, val promptVersion: String?,
    val createdAt: Instant, val aiRetryAfter: Instant?,
)

/**
 * Stores one brief per scan (`scan_brief`, V12) and the AI-attempt log the daily cap counts
 * against (`brief_ai_attempt`). [save] upserts on `scan_job_id`: a scan has exactly one current
 * brief, regenerated in place rather than accumulating history.
 */
@Repository
class BriefRepository(
    private val jdbc: JdbcClient,
    private val mapper: ObjectMapper,
    private val tx: TransactionTemplate,
) {

    fun find(tenantId: UUID, jobId: UUID): StoredBrief? =
        jdbc.sql("select * from scan_brief where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).query { rs, _ ->
            StoredBrief(
                jobId = rs.getObject("scan_job_id", UUID::class.java),
                factsHash = rs.getString("facts_hash"),
                facts = mapper.readValue(rs.getString("facts_json")),
                text = mapper.readValue(rs.getString("text_json")),
                writtenBy = WrittenBy.valueOf(rs.getString("written_by")),
                modelId = rs.getString("model_id"),
                promptVersion = rs.getString("prompt_version"),
                createdAt = rs.getTimestamp("created_at").toInstant(),
                aiRetryAfter = rs.getTimestamp("ai_retry_after")?.toInstant(),
            )
        }.optional().orElse(null)

    /**
     * Upserts the scan's brief and returns whether a row was written. A TEMPLATE never replaces an
     * AI brief for the same facts hash: a failed or capped load racing a successful one must not
     * overwrite the AI text it lost to. A template for different facts does replace it, since the
     * AI text then describes stale figures.
     */
    fun save(tenantId: UUID, b: StoredBrief): Boolean =
        jdbc.sql(
            """insert into scan_brief (scan_job_id, tenant_id, facts_hash, facts_json, text_json, written_by, model_id, prompt_version, created_at, ai_retry_after)
               values (?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?, ?, ?)
               on conflict (scan_job_id) do update set facts_hash = excluded.facts_hash, facts_json = excluded.facts_json,
                 text_json = excluded.text_json, written_by = excluded.written_by, model_id = excluded.model_id,
                 prompt_version = excluded.prompt_version, created_at = excluded.created_at, ai_retry_after = excluded.ai_retry_after
               where not (excluded.written_by = 'TEMPLATE' and scan_brief.written_by = 'AI'
                          and scan_brief.facts_hash = excluded.facts_hash)""",
        ).params(
            b.jobId, tenantId, b.factsHash, mapper.writeValueAsString(b.facts), mapper.writeValueAsString(b.text),
            b.writtenBy.name, b.modelId, b.promptVersion, Timestamp.from(b.createdAt), b.aiRetryAfter?.let(Timestamp::from),
        ).update() > 0

    /**
     * Records an AI attempt only while the tenant has made fewer than [cap] since [since]; true
     * when it recorded one, meaning the caller may call the model. The count and the insert run
     * under a per-tenant transaction advisory lock, so two concurrent loads cannot both take the
     * last slot. The transaction commits before this returns: no lock is held across the model call.
     *
     * Must not be called inside an outer transaction: it would join it, and the lock would then be
     * held until that transaction ends, e.g. across the Bedrock call.
     */
    fun tryRecordAttempt(tenantId: UUID, at: Instant, since: Instant, cap: Int): Boolean =
        tx.execute {
            // Two-key form: its lock space is separate from ScanJobRepository's single-key tenant lock.
            jdbc.sql("select pg_advisory_xact_lock(?, hashtext(?))").params(ATTEMPT_LOCK_NAMESPACE, tenantId.toString())
                .query { _, _ -> Unit }.list()
            if (countAttempts(tenantId, since) >= cap) {
                false
            } else {
                recordAttempt(tenantId, at)
                true
            }
        } == true

    fun recordAttempt(tenantId: UUID, at: Instant) {
        jdbc.sql("insert into brief_ai_attempt (tenant_id, attempted_at) values (?, ?)").params(tenantId, Timestamp.from(at)).update()
    }

    fun attemptsSince(tenantId: UUID, since: Instant): Int = countAttempts(tenantId, since)

    /** The count [tryRecordAttempt] makes once it holds the lock. Open so a test can widen the
     *  window between the count and the insert, which only the lock closes. */
    protected fun countAttempts(tenantId: UUID, since: Instant): Int =
        jdbc.sql("select count(*) from brief_ai_attempt where tenant_id = ? and attempted_at >= ?")
            .params(tenantId, Timestamp.from(since)).query(Int::class.java).single()

    fun pruneAttempts(before: Instant): Int =
        jdbc.sql("delete from brief_ai_attempt where attempted_at < ?").param(Timestamp.from(before)).update()

    private companion object {
        /** First key of the attempt-cap advisory lock; any constant unique to this lock. */
        const val ATTEMPT_LOCK_NAMESPACE = 0x42524946 // "BRIF"
    }
}
