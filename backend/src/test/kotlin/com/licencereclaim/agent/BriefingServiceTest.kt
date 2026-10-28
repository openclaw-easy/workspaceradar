package com.licencereclaim.agent

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.insight.AiProperties
import com.licencereclaim.insight.WrittenBy
import com.licencereclaim.persistence.AgentBriefingRepository
import com.licencereclaim.persistence.BriefRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.scan.ScanOrchestrator
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger

class BriefingServiceTest(
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val orchestrator: ScanOrchestrator,
    @Autowired val repo: AgentBriefingRepository,
    @Autowired val attempts: BriefRepository,
) : PostgresTestBase() {

    private var now = Instant.parse("2026-10-28T10:00:00Z")
    private val clock = object : Clock() {
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: java.time.ZoneId?) = this
        override fun instant() = now
    }
    private val calls = AtomicInteger()
    private val facts = BriefingFixtures.everything()

    private val goodAi = BriefingWriter { f -> calls.incrementAndGet(); BriefingTemplate.write(f).copy(headline = "AI headline") }
    private val lyingAi = BriefingWriter { f -> calls.incrementAndGet(); BriefingTemplate.write(f).let { t -> t.copy(leads = t.leads.mapValues { "999999 seats" }) } }
    private val failingAi = BriefingWriter { calls.incrementAndGet(); throw RuntimeException("bedrock down") }

    private fun service(ai: BriefingWriter?, enabled: Boolean = true, cap: Int = 20) =
        BriefingService(repo, attempts, ai, AiProperties(enabled, "anthropic.claude-opus-5", Duration.ofSeconds(8), cap), clock)

    private fun scanned(tag: String) = tenants.create("C-briefing-$tag", "briefing-$tag.test").let { t ->
        val job = orchestrator.runNow(t.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        tenants.find(t.id)!! to jobs.find(t.id, job.id)!!
    }

    @Test fun `with no writer bean the template is stored`() {
        val (t, j) = scanned("none")
        val s = service(null).textFor(t, j, facts)
        assertThat(s.writtenBy).isEqualTo(WrittenBy.TEMPLATE)
        assertThat(s.text).isEqualTo(BriefingTemplate.write(facts))
        assertThat(repo.find(t.id, j.id)!!.writtenBy).isEqualTo(WrittenBy.TEMPLATE)
    }

    @Test fun `a valid AI text is stored as AI and the same facts never call the model twice`() {
        val (t, j) = scanned("good")
        val first = service(goodAi).textFor(t, j, facts)
        val second = service(goodAi).textFor(t, j, facts)
        assertThat(first.writtenBy).isEqualTo(WrittenBy.AI)
        assertThat(first.promptVersion).isEqualTo("briefing-v2")
        assertThat(second.text.headline).isEqualTo("AI headline")
        assertThat(calls.get()).isEqualTo(1)
    }

    @Test fun `an invalid AI text becomes the template with a retry time`() {
        val (t, j) = scanned("lie")
        val s = service(lyingAi).textFor(t, j, facts)
        assertThat(s.writtenBy).isEqualTo(WrittenBy.TEMPLATE)
        assertThat(s.aiRetryAfter).isEqualTo(now.plus(Duration.ofMinutes(15)))
        assertThat(s.text.leads.values).noneMatch { it.contains("999999") }
        service(lyingAi).textFor(t, j, facts)
        assertThat(calls.get()).describedAs("no retry inside the back-off").isEqualTo(1)
    }

    @Test fun `a failing model falls back, and AI is retried after the back-off`() {
        val (t, j) = scanned("fail")
        assertThat(service(failingAi).textFor(t, j, facts).writtenBy).isEqualTo(WrittenBy.TEMPLATE)
        now = now.plus(Duration.ofMinutes(16))
        assertThat(service(goodAi).textFor(t, j, facts).writtenBy).isEqualTo(WrittenBy.AI)
    }

    @Test fun `changed facts regenerate`() {
        val (t, j) = scanned("changed")
        service(goodAi).textFor(t, j, facts)
        service(goodAi).textFor(t, j, facts.copy(thresholdDays = 30))
        assertThat(calls.get()).isEqualTo(2)
    }

    @Test fun `nothing to say never calls the model, and the cap and the off switch hold`() {
        val (t, j) = scanned("quiet")
        assertThat(service(goodAi).textFor(t, j, BriefingFixtures.empty()).text.headline).isEqualTo(BriefingTemplate.CLEAN_HEADLINE)
        assertThat(calls.get()).isZero()
        val (t2, j2) = scanned("cap")
        repeat(2) { attempts.recordAttempt(t2.id, now) }
        assertThat(service(goodAi, cap = 2).textFor(t2, j2, facts).writtenBy).isEqualTo(WrittenBy.TEMPLATE)
        val (t3, j3) = scanned("off")
        assertThat(service(goodAi, enabled = false).textFor(t3, j3, facts).writtenBy).isEqualTo(WrittenBy.TEMPLATE)
        assertThat(calls.get()).isZero()
    }

    @Test fun `a stored AI row is served as the template when AI is off, and the row is left intact`() {
        val (t, j) = scanned("aioff")
        service(goodAi).textFor(t, j, facts)
        val served = service(goodAi, enabled = false).textFor(t, j, facts)
        assertThat(served.writtenBy).isEqualTo(WrittenBy.TEMPLATE)
        assertThat(served.text).isEqualTo(BriefingTemplate.write(facts))
        assertThat(repo.find(t.id, j.id)!!.writtenBy).isEqualTo(WrittenBy.AI)
        assertThat(service(goodAi).textFor(t, j, facts).text.headline).isEqualTo("AI headline")
        assertThat(calls.get()).isEqualTo(1)
    }

    @Test fun `a template save that loses to a stored AI row for the same hash serves the AI row`() {
        val (t, j) = scanned("race")
        val ai = service(goodAi).textFor(t, j, facts)
        // A stale call that found no row (so it carries on to a template save) must not undo the AI text.
        val stale = ai.copy(text = BriefingTemplate.write(facts), writtenBy = WrittenBy.TEMPLATE, model = null, promptVersion = null)
        assertThat(repo.save(t.id, stale)).isFalse()
        val stored = repo.find(t.id, j.id)!!
        assertThat(stored.writtenBy).isEqualTo(WrittenBy.AI)
        assertThat(stored.text.headline).isEqualTo("AI headline")
    }
}
