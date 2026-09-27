package com.licencereclaim.insight

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.licencereclaim.persistence.BriefRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.StoredBrief
import com.licencereclaim.persistence.Tenant
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/** Built once, not per call: a fresh `ObjectMapper` per [BriefFacts.hash] call was needless
 *  per-call allocation for a mapper whose configuration never varies. */
private val HASH_MAPPER: ObjectMapper = ObjectMapper().findAndRegisterModules()
    .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)
    .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)

/** Stable fingerprint of the facts and the prompt version: a price override, a plan change or a
 *  new prompt changes it, and so regenerates the brief. */
fun BriefFacts.hash(promptVersion: String = BriefPrompt.VERSION): String {
    val json = promptVersion + "\n" + HASH_MAPPER.writeValueAsString(this)
    return MessageDigest.getInstance("SHA-256").digest(json.toByteArray()).joinToString("") { "%02x".format(it) }
}

/**
 * Returns the brief for a finished scan (AI insights spec §3.3, §4). Never throws because of the
 * model: any failure, rejection, cap or disabled setting yields the template.
 */
@Service
class BriefService(
    private val loader: BriefInputsLoader,
    private val repo: BriefRepository,
    @Autowired(required = false) private val aiWriter: BriefWriter?,
    private val props: AiProperties,
    // A Kotlin default, as BusinessCalendar does: there is no Clock bean, and tests pass their own.
    private val clock: Clock = Clock.systemUTC(),
) {
    private val log = LoggerFactory.getLogger(BriefService::class.java)

    fun briefFor(tenant: Tenant, job: ScanJob): StoredBrief {
        val facts = BriefFactsBuilder.build(loader.load(tenant, job))
        val hash = facts.hash()
        val now = clock.instant()
        val stored = repo.find(tenant.id, job.id)
        val aiOn = props.enabled && aiWriter != null
        val canTryAi = aiOn && facts.actions.isNotEmpty()
        val current = stored?.takeIf { it.factsHash == hash }
        if (current?.writtenBy == WrittenBy.AI && !aiOn) {
            // AI turned off: its stored text is not served. The row is left alone, not replaced, so
            // turning AI back on reuses it while the facts still match.
            return brief(job, facts, hash, TemplateBriefWriter.write(facts), WrittenBy.TEMPLATE, null, now)
        }
        if (current != null) {
            // Only a failed or rejected AI attempt sets a retry time. A template stored while AI was
            // off or capped has none, so it is upgraded as soon as AI can run.
            val waiting = current.aiRetryAfter?.let { now.isBefore(it) } ?: false
            if (current.writtenBy == WrittenBy.AI || !canTryAi || waiting) return current
        }
        if (!canTryAi) return save(tenant, job, facts, hash, TemplateBriefWriter.write(facts), WrittenBy.TEMPLATE, null, now)
        // Capped: a stored template for these facts is already the answer, so it is not re-saved.
        if (!repo.tryRecordAttempt(tenant.id, now, dayStart(now), props.dailyGenerationsPerTenant)) {
            return current ?: save(tenant, job, facts, hash, TemplateBriefWriter.write(facts), WrittenBy.TEMPLATE, null, now)
        }

        // No transaction or lock is open here: the model call can take up to ai.timeout.
        val text = try {
            aiWriter!!.write(facts)
        } catch (e: Exception) {
            log.warn("brief AI call failed for job {}: {}", job.id, e.javaClass.simpleName)
            null
        }
        val rejection = text?.let { BriefValidator.validate(facts, it) }
        if (text != null && rejection == null) return save(tenant, job, facts, hash, text, WrittenBy.AI, null, now)
        if (rejection != null) log.warn("brief rejected for job {}: {}", job.id, rejection)
        return save(tenant, job, facts, hash, TemplateBriefWriter.write(facts), WrittenBy.TEMPLATE, now.plus(RETRY_AFTER), now)
    }

    private fun dayStart(now: Instant): Instant =
        now.atZone(ZoneOffset.UTC).toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant()

    private fun save(
        tenant: Tenant, job: ScanJob, facts: BriefFacts, hash: String, text: BriefText,
        by: WrittenBy, retryAfter: Instant?, now: Instant,
    ): StoredBrief {
        val brief = brief(job, facts, hash, text, by, retryAfter, now)
        // Not written only when this template lost to an AI brief for the same facts: serve that one.
        return if (repo.save(tenant.id, brief)) brief else repo.find(tenant.id, job.id) ?: brief
    }

    private fun brief(job: ScanJob, facts: BriefFacts, hash: String, text: BriefText, by: WrittenBy, retryAfter: Instant?, now: Instant) =
        StoredBrief(
            job.id, hash, facts, text, by,
            if (by == WrittenBy.AI) props.model else null,
            if (by == WrittenBy.AI) BriefPrompt.VERSION else null,
            now, retryAfter,
        )

    companion object {
        val RETRY_AFTER: Duration = Duration.ofMinutes(15)
    }
}
