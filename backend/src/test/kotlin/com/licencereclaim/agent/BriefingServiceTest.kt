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

    private val queued = java.util.concurrent.CopyOnWriteArrayList<Runnable>()
    private val later = org.springframework.core.task.TaskExecutor { queued += it }

    private fun service(ai: BriefingWriter?, enabled: Boolean = true, cap: Int = 20, exec: org.springframework.core.task.TaskExecutor = later) =
        BriefingService(repo, attempts, ai, AiProperties(enabled, "anthropic.claude-opus-5", Duration.ofSeconds(8), cap), clock, exec)

    private fun runQueued() { val jobs = queued.toList(); queued.clear(); jobs.forEach { it.run() } }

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
        assertThat(first.promptVersion).isEqualTo(com.licencereclaim.insight.BriefingPrompt.VERSION)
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

    @Test fun `Home gets the template at once, the model writes in the background, and the next load serves it`() {
        val (t, j) = scanned("home-async")
        val svc = service(goodAi)
        val first = svc.storedOrTemplate(t, j, facts)
        assertThat(first.writtenBy).isEqualTo(WrittenBy.TEMPLATE)
        assertThat(first.text).isEqualTo(BriefingTemplate.write(facts))
        assertThat(calls.get()).describedAs("Home never waits on the model").isZero()
        svc.storedOrTemplate(t, j, facts)
        assertThat(queued).describedAs("one generation per scan and facts at a time").hasSize(1)
        runQueued()
        assertThat(calls.get()).isEqualTo(1)
        assertThat(repo.find(t.id, j.id)!!.writtenBy).isEqualTo(WrittenBy.AI)
        val second = svc.storedOrTemplate(t, j, facts)
        assertThat(second.writtenBy).isEqualTo(WrittenBy.AI)
        assertThat(second.text.headline).isEqualTo("AI headline")
        assertThat(queued).isEmpty()
    }

    @Test fun `a decision between two Home loads does not call the model again, and the PROPOSE lead counts the cards`() {
        val (t, j) = scanned("home-decide")
        val svc = service(goodAi)
        svc.textFor(t, j, facts)
        assertThat(calls.get()).isEqualTo(1)
        // The admin declined a proposal and ignored a seat: proposals and the ignored count move, nothing else.
        val after = facts.copy(proposals = facts.proposals.drop(1), openProposalCount = facts.openProposalCount - 1, idleIgnored = facts.idleIgnored + 1)
        val served = svc.storedOrTemplate(t, j, after)
        assertThat(served.writtenBy).isEqualTo(WrittenBy.AI)
        assertThat(queued).isEmpty()
        assertThat(svc.textFor(t, j, after).writtenBy).isEqualTo(WrittenBy.AI)
        assertThat(calls.get()).isEqualTo(1)
        assertThat(served.text.leads.getValue(BriefingPart.PROPOSE)).startsWith("${after.openProposalCount} proposal")
        assertThat(served.text.leads.getValue(BriefingPart.NUMBER)).endsWith("You've asked me to ignore ${after.idleIgnored} of them.")
    }

    @Test fun `Home queues nothing with AI off, inside the back-off, or with nothing to say`() {
        val (t, j) = scanned("home-quiet")
        service(goodAi, enabled = false).storedOrTemplate(t, j, facts)
        service(null).storedOrTemplate(t, j, facts)
        service(goodAi).storedOrTemplate(t, j, BriefingFixtures.proposeOnly())
        assertThat(queued).isEmpty()
        service(lyingAi, exec = org.springframework.core.task.SyncTaskExecutor()).storedOrTemplate(t, j, facts)
        assertThat(calls.get()).isEqualTo(1)
        assertThat(service(goodAi).storedOrTemplate(t, j, facts).writtenBy).isEqualTo(WrittenBy.TEMPLATE)
        assertThat(queued).describedAs("the rejected text's back-off holds").isEmpty()
        // A failing executor never fails Home.
        val refusing = org.springframework.core.task.TaskExecutor { throw org.springframework.core.task.TaskRejectedException("full") }
        now = now.plus(Duration.ofMinutes(16))
        assertThat(service(goodAi, exec = refusing).storedOrTemplate(t, j, facts).writtenBy).isEqualTo(WrittenBy.TEMPLATE)
    }
}
