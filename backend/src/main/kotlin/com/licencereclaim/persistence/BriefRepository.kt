package com.licencereclaim.persistence

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.licencereclaim.insight.BriefFacts
import com.licencereclaim.insight.BriefText
import com.licencereclaim.insight.WrittenBy
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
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
class BriefRepository(private val jdbc: JdbcClient, private val mapper: ObjectMapper) {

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

    fun save(tenantId: UUID, b: StoredBrief) {
        jdbc.sql(
            """insert into scan_brief (scan_job_id, tenant_id, facts_hash, facts_json, text_json, written_by, model_id, prompt_version, created_at, ai_retry_after)
               values (?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?, ?, ?)
               on conflict (scan_job_id) do update set facts_hash = excluded.facts_hash, facts_json = excluded.facts_json,
                 text_json = excluded.text_json, written_by = excluded.written_by, model_id = excluded.model_id,
                 prompt_version = excluded.prompt_version, created_at = excluded.created_at, ai_retry_after = excluded.ai_retry_after""",
        ).params(
            b.jobId, tenantId, b.factsHash, mapper.writeValueAsString(b.facts), mapper.writeValueAsString(b.text),
            b.writtenBy.name, b.modelId, b.promptVersion, Timestamp.from(b.createdAt), b.aiRetryAfter?.let(Timestamp::from),
        ).update()
    }

    fun recordAttempt(tenantId: UUID, at: Instant) {
        jdbc.sql("insert into brief_ai_attempt (tenant_id, attempted_at) values (?, ?)").params(tenantId, Timestamp.from(at)).update()
    }

    fun attemptsSince(tenantId: UUID, since: Instant): Int =
        jdbc.sql("select count(*) from brief_ai_attempt where tenant_id = ? and attempted_at >= ?")
            .params(tenantId, Timestamp.from(since)).query(Int::class.java).single()

    fun pruneAttempts(before: Instant): Int =
        jdbc.sql("delete from brief_ai_attempt where attempted_at < ?").param(Timestamp.from(before)).update()
}
