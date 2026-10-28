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
import com.licencereclaim.config.AsyncConfig
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.core.task.SyncTaskExecutor
import org.springframework.core.task.TaskExecutor
import org.springframework.stereotype.Service
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap

private val HASH_MAPPER: ObjectMapper = ObjectMapper().findAndRegisterModules()
    .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)
    .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)

/** Fingerprint of the facts and the prompt version: changed facts or a new prompt regenerate the text. */
fun BriefingFacts.hash(promptVersion: String = BriefingPrompt.VERSION): String {
    val json = promptVersion + "\n" + HASH_MAPPER.writeValueAsString(this)
    return MessageDigest.getInstance("SHA-256").digest(json.toByteArray()).joinToString("") { "%02x".format(it) }
}

/**
 * The briefing's words for a finished scan (agent spec §3.1), cached per scan by the hash of the
 * facts' stable subset ([BriefingFacts.stable]), so a decision in the app (which changes the
 * proposals and the ignored count) never calls the model again. Mirrors `BriefService`: never
 * throws because of the model; any failure, rejection, cap or disabled setting yields the template.
 * The daily cap is shared with the dashboard brief.
 *
 * What is served is always [BriefingTemplate.complete]d for the full facts: the model's headline
 * and NUMBER, CHANGES and WATCH leads, the template's PROPOSE lead and ignored note.
 */
@Service
class BriefingService(
    private val repo: AgentBriefingRepository,
    private val attempts: BriefRepository,
    @Autowired(required = false) private val aiWriter: BriefingWriter?,
    private val props: AiProperties,
    private val clock: Clock = Clock.systemUTC(),
    /** Where Home's background generation runs: the app's shared async executor. */
    @Qualifier(AsyncConfig.BEAN_NAME) private val executor: TaskExecutor = SyncTaskExecutor(),
) {
    private val log = LoggerFactory.getLogger(BriefingService::class.java)

    /** (job, hash) pairs with a background generation queued or running: one at a time each. */
    private val generating = ConcurrentHashMap.newKeySet<String>()

    /** For the email: waits on the model when it has to (the composer runs off the request path). */
    fun textFor(tenant: Tenant, job: ScanJob, facts: BriefingFacts): StoredBriefing {
        val stored = modelText(tenant, job, facts.stable())
        return stored.copy(text = served(facts, stored))
    }

    /**
     * For Home, which never waits on the model: the stored AI text when it was written for these
     * stable facts, else the template at once. When AI is on, nothing matching is stored and no
     * retry back-off is pending, generation is queued in the background so the next load has it.
     */
    fun storedOrTemplate(tenant: Tenant, job: ScanJob, facts: BriefingFacts): StoredBriefing {
        val stable = facts.stable()
        val hash = stable.hash()
        val now = clock.instant()
        val aiOn = props.enabled && aiWriter != null
        val current = repo.find(tenant.id, job.id)?.takeIf { it.factsHash == hash }
        if (aiOn && current?.writtenBy == WrittenBy.AI) return current.copy(text = served(facts, current))
        val waiting = current?.aiRetryAfter?.let { now.isBefore(it) } ?: false
        if (aiOn && stable.parts().isNotEmpty() && !waiting) queue(tenant, job, stable, hash)
        return briefing(job, hash, BriefingTemplate.write(facts), WrittenBy.TEMPLATE, null, now)
    }

    private fun queue(tenant: Tenant, job: ScanJob, stable: BriefingFacts, hash: String) {
        val key = "${job.id}|$hash"
        if (!generating.add(key)) return
        runCatching {
            executor.execute {
                try {
                    runCatching { modelText(tenant, job, stable) }
                        .onFailure { log.warn("background briefing for job {} failed: {}", job.id, it.javaClass.simpleName) }
                } finally {
                    generating.remove(key)
                }
            }
        }.onFailure {
            generating.remove(key)
            log.warn("background briefing for job {} not queued: {}", job.id, it.javaClass.simpleName)
        }
    }

    /** The served text: the template's for template rows (always the current facts), else the model's completed. */
    private fun served(facts: BriefingFacts, stored: StoredBriefing): BriefingText =
        if (stored.writtenBy == WrittenBy.AI) BriefingTemplate.complete(facts, stored.text) else BriefingTemplate.write(facts)

    /** The stored words for [stable] facts, calling the model when needed. */
    private fun modelText(tenant: Tenant, job: ScanJob, stable: BriefingFacts): StoredBriefing {
        val hash = stable.hash()
        val now = clock.instant()
        val stored = repo.find(tenant.id, job.id)
        val aiOn = props.enabled && aiWriter != null
        val canTryAi = aiOn && stable.parts().isNotEmpty()
        val current = stored?.takeIf { it.factsHash == hash }
        if (current?.writtenBy == WrittenBy.AI && !aiOn) {
            // AI turned off: its text is not served, but the row stays so turning it on reuses it.
            return briefing(job, hash, BriefingTemplate.write(stable), WrittenBy.TEMPLATE, null, now)
        }
        if (current != null) {
            val waiting = current.aiRetryAfter?.let { now.isBefore(it) } ?: false
            if (current.writtenBy == WrittenBy.AI || !canTryAi || waiting) return current
        }
        if (!canTryAi) return save(tenant, job, hash, BriefingTemplate.write(stable), WrittenBy.TEMPLATE, null, now)
        if (!attempts.tryRecordAttempt(tenant.id, now, dayStart(now), props.dailyGenerationsPerTenant)) {
            return current ?: save(tenant, job, hash, BriefingTemplate.write(stable), WrittenBy.TEMPLATE, null, now)
        }
        // No transaction or lock is open here: the model call can take up to ai.timeout.
        val text = try {
            aiWriter.write(stable)
        } catch (e: Exception) {
            log.warn("briefing AI call failed for job {}: {}", job.id, e.javaClass.simpleName)
            null
        }
        val rejection = text?.let { BriefingValidator.validate(stable, it) }
        if (text != null && rejection == null) return save(tenant, job, hash, text, WrittenBy.AI, null, now)
        if (rejection != null) log.warn("briefing rejected for job {}: {}", job.id, rejection)
        return save(tenant, job, hash, BriefingTemplate.write(stable), WrittenBy.TEMPLATE, now.plus(RETRY_AFTER), now)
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
