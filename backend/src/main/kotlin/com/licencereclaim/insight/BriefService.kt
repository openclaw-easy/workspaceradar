package com.licencereclaim.insight

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.licencereclaim.persistence.BriefRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.StoredBrief
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.savings.PlanType
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/** Stable fingerprint of the facts: a price override or plan change changes it, and so regenerates the brief. */
fun BriefFacts.hash(): String {
    val json = ObjectMapper().findAndRegisterModules()
        .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)
        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
        .writeValueAsString(this)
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
        val facts = buildFacts(tenant, job)
        val hash = facts.hash()
        val now = clock.instant()
        val stored = repo.find(tenant.id, job.id)
        val canTryAi = props.enabled && aiWriter != null && facts.actions.isNotEmpty()
        if (stored != null && stored.factsHash == hash) {
            // Only a failed or rejected AI attempt sets a retry time. A template stored while AI was
            // off or capped has none, so it is upgraded as soon as AI can run.
            val waiting = stored.aiRetryAfter?.let { now.isBefore(it) } ?: false
            if (stored.writtenBy == WrittenBy.AI || !canTryAi || waiting) return stored
        }
        if (!canTryAi || underCap(tenant, now).not()) return save(tenant, job, facts, hash, TemplateBriefWriter.write(facts), WrittenBy.TEMPLATE, null, now)

        repo.recordAttempt(tenant.id, now)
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

    /**
     * [BriefFactsBuilder.build] is pure and normally cannot throw, but a deferred, not-yet-hit
     * edge case can: [com.licencereclaim.money.Money.plus] throws on a currency mismatch, and a
     * priced line whose stored currency somehow differs from the tenant's current currency would
     * take that path down through [BriefFactsBuilder]'s money folds. Nothing in this codebase
     * changes a tenant's currency once set, so this is believed unreachable today -- but the
     * dashboard card must never 500 because of it (Review Focus 3's spirit, extended from the AI
     * writer to the builder itself). A failure here is treated the same as "nothing to say":
     * the admin gets the clean-domain message, not a broken card, and the failure is logged loudly
     * so it is not silently mistaken for a genuinely clean scan.
     */
    private fun buildFacts(tenant: Tenant, job: ScanJob): BriefFacts = try {
        BriefFactsBuilder.build(loader.load(tenant, job))
    } catch (e: Exception) {
        log.error("brief facts could not be built for job {}; showing the clean-domain fallback", job.id, e)
        BriefFacts(
            currency = tenant.currency,
            planType = tenant.planType,
            renewalDate = tenant.renewalDate,
            realisableAtRenewalOnly = tenant.planType != PlanType.FLEXIBLE,
            actions = emptyList(),
        )
    }

    private fun underCap(tenant: Tenant, now: Instant): Boolean {
        val dayStart = now.atZone(ZoneOffset.UTC).toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant()
        return repo.attemptsSince(tenant.id, dayStart) < props.dailyGenerationsPerTenant
    }

    private fun save(
        tenant: Tenant, job: ScanJob, facts: BriefFacts, hash: String, text: BriefText,
        by: WrittenBy, retryAfter: Instant?, now: Instant,
    ): StoredBrief {
        val brief = StoredBrief(
            job.id, hash, facts, text, by,
            if (by == WrittenBy.AI) props.model else null,
            if (by == WrittenBy.AI) BriefPrompt.VERSION else null,
            now, retryAfter,
        )
        repo.save(tenant.id, brief)
        return brief
    }

    companion object {
        val RETRY_AFTER: Duration = Duration.ofMinutes(15)
    }
}
