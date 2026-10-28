package com.licencereclaim.persistence

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.licencereclaim.agent.BriefingText
import com.licencereclaim.insight.WrittenBy
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

data class StoredBriefing(
    val jobId: UUID, val factsHash: String, val text: BriefingText, val writtenBy: WrittenBy,
    val model: String?, val promptVersion: String?, val generatedAt: Instant, val aiRetryAfter: Instant?,
)

/**
 * The briefing's text, one per scan (`agent_briefing`, V24), cached by facts hash. The daily AI cap
 * is [BriefRepository.tryRecordAttempt]; it is deliberately not duplicated here.
 */
@Repository
class AgentBriefingRepository(private val jdbc: JdbcClient, private val mapper: ObjectMapper) {

    fun find(tenantId: UUID, jobId: UUID): StoredBriefing? =
        jdbc.sql("select * from agent_briefing where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).query { rs, _ ->
            StoredBriefing(
                jobId = rs.getObject("scan_job_id", UUID::class.java),
                factsHash = rs.getString("facts_hash"),
                text = mapper.readValue(rs.getString("text")),
                writtenBy = WrittenBy.valueOf(rs.getString("written_by")),
                model = rs.getString("model"),
                promptVersion = rs.getString("prompt_version"),
                generatedAt = rs.getTimestamp("generated_at").toInstant(),
                aiRetryAfter = rs.getTimestamp("ai_retry_after")?.toInstant(),
            )
        }.optional().orElse(null)

    /**
     * Upserts the scan's briefing; true when a row was written. A TEMPLATE never replaces AI text for
     * the same facts hash (a failed or capped load racing a good one must not undo it); for different
     * facts it does, since the AI text then describes stale figures.
     */
    fun save(tenantId: UUID, b: StoredBriefing): Boolean =
        jdbc.sql(
            """insert into agent_briefing (tenant_id, scan_job_id, facts_hash, text, written_by, model, prompt_version, generated_at, ai_retry_after)
               values (?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?)
               on conflict (tenant_id, scan_job_id) do update set facts_hash = excluded.facts_hash, text = excluded.text,
                 written_by = excluded.written_by, model = excluded.model, prompt_version = excluded.prompt_version,
                 generated_at = excluded.generated_at, ai_retry_after = excluded.ai_retry_after
               where not (excluded.written_by = 'TEMPLATE' and agent_briefing.written_by = 'AI'
                          and agent_briefing.facts_hash = excluded.facts_hash)""",
        ).params(
            tenantId, b.jobId, b.factsHash, mapper.writeValueAsString(b.text), b.writtenBy.name, b.model, b.promptVersion,
            Timestamp.from(b.generatedAt), b.aiRetryAfter?.let(Timestamp::from),
        ).update() > 0
}
