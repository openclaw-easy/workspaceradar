package com.licencereclaim.agent

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.licencereclaim.insight.AiProperties
import com.licencereclaim.insight.BriefingPrompt
import com.licencereclaim.insight.WrittenBy
import com.licencereclaim.persistence.AgentBriefingRepository
import com.licencereclaim.persistence.BriefRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.StoredBriefing
import com.licencereclaim.persistence.Tenant
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

private val HASH_MAPPER: ObjectMapper = ObjectMapper().findAndRegisterModules()
    .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)
    .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)

/** Fingerprint of the facts and the prompt version: changed facts or a new prompt regenerate the text. */
fun BriefingFacts.hash(promptVersion: String = BriefingPrompt.VERSION): String {
    val json = promptVersion + "\n" + HASH_MAPPER.writeValueAsString(this)
    return MessageDigest.getInstance("SHA-256").digest(json.toByteArray()).joinToString("") { "%02x".format(it) }
}

/**
 * The briefing's words for a finished scan (agent spec §3.1), cached per scan by facts hash. Mirrors
 * `BriefService`: never throws because of the model; any failure, rejection, cap or disabled setting
 * yields the template. The daily cap is shared with the dashboard brief.
 */
@Service
class BriefingService(
    private val repo: AgentBriefingRepository,
    private val attempts: BriefRepository,
    @Autowired(required = false) private val aiWriter: BriefingWriter?,
    private val props: AiProperties,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val log = LoggerFactory.getLogger(BriefingService::class.java)

    fun textFor(tenant: Tenant, job: ScanJob, facts: BriefingFacts): StoredBriefing {
        val hash = facts.hash()
        val now = clock.instant()
        val stored = repo.find(tenant.id, job.id)
        val aiOn = props.enabled && aiWriter != null
        val canTryAi = aiOn && facts.parts().isNotEmpty()
        val current = stored?.takeIf { it.factsHash == hash }
        if (current?.writtenBy == WrittenBy.AI && !aiOn) {
            // AI turned off: its text is not served, but the row stays so turning it on reuses it.
            return briefing(job, hash, BriefingTemplate.write(facts), WrittenBy.TEMPLATE, null, now)
        }
        if (current != null) {
            val waiting = current.aiRetryAfter?.let { now.isBefore(it) } ?: false
            if (current.writtenBy == WrittenBy.AI || !canTryAi || waiting) return current
        }
        if (!canTryAi) return save(tenant, job, hash, BriefingTemplate.write(facts), WrittenBy.TEMPLATE, null, now)
        if (!attempts.tryRecordAttempt(tenant.id, now, dayStart(now), props.dailyGenerationsPerTenant)) {
            return current ?: save(tenant, job, hash, BriefingTemplate.write(facts), WrittenBy.TEMPLATE, null, now)
        }
        // No transaction or lock is open here: the model call can take up to ai.timeout.
        val text = try {
            aiWriter.write(facts)
        } catch (e: Exception) {
            log.warn("briefing AI call failed for job {}: {}", job.id, e.javaClass.simpleName)
            null
        }
        val rejection = text?.let { BriefingValidator.validate(facts, it) }
        if (text != null && rejection == null) return save(tenant, job, hash, text, WrittenBy.AI, null, now)
        if (rejection != null) log.warn("briefing rejected for job {}: {}", job.id, rejection)
        return save(tenant, job, hash, BriefingTemplate.write(facts), WrittenBy.TEMPLATE, now.plus(RETRY_AFTER), now)
    }

    private fun dayStart(now: Instant): Instant =
        now.atZone(ZoneOffset.UTC).toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant()

    private fun save(tenant: Tenant, job: ScanJob, hash: String, text: BriefingText, by: WrittenBy, retryAfter: Instant?, now: Instant): StoredBriefing {
        val b = briefing(job, hash, text, by, retryAfter, now)
        // Not written only when this template lost to AI text for the same facts: serve that one.
        return if (repo.save(tenant.id, b)) b else repo.find(tenant.id, job.id) ?: b
    }

    private fun briefing(job: ScanJob, hash: String, text: BriefingText, by: WrittenBy, retryAfter: Instant?, now: Instant) =
        StoredBriefing(
            job.id, hash, text, by,
            if (by == WrittenBy.AI) props.model else null,
            if (by == WrittenBy.AI) BriefingPrompt.VERSION else null,
            now, retryAfter,
        )

    companion object {
        val RETRY_AFTER: Duration = Duration.ofMinutes(15)
    }
}
