package com.licencereclaim.insight

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.BriefRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.StoredBrief
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.scan.SavingsRecomputeService
import com.licencereclaim.scan.ScanOrchestrator
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.BrokenBarrierException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

class BriefServiceTest(
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val orchestrator: ScanOrchestrator,
    @Autowired val loader: BriefInputsLoader,
    @Autowired val repo: BriefRepository,
    @Autowired val jdbc: JdbcClient,
    @Autowired val mapper: com.fasterxml.jackson.databind.ObjectMapper,
    @Autowired val tx: TransactionTemplate,
    @Autowired val hygiene: com.licencereclaim.persistence.HygieneRepository,
    @Autowired val recompute: SavingsRecomputeService,
) : PostgresTestBase() {

    private var now = Instant.parse("2026-09-27T10:00:00Z")
    private val clock = object : Clock() {
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: java.time.ZoneId?) = this
        override fun instant() = now
    }
    private val calls = AtomicInteger()

    /** Echoes the template, so it always passes validation, and counts calls. */
    private val goodAi = BriefWriter { facts -> calls.incrementAndGet(); TemplateBriefWriter.write(facts).copy(headline = "AI headline") }
    private val failingAi = BriefWriter { calls.incrementAndGet(); throw RuntimeException("bedrock down") }
    private val lyingAi = BriefWriter { facts ->
        calls.incrementAndGet()
        val t = TemplateBriefWriter.write(facts)
        t.copy(actions = t.actions.map { it.copy(body = "999999 seats") })
    }

    private fun service(ai: BriefWriter?, enabled: Boolean = true, cap: Int = 20, briefs: BriefRepository = repo) =
        BriefService(loader, briefs, ai, AiProperties(enabled, "anthropic.claude-opus-5", Duration.ofSeconds(8), cap), clock)

    /** Without this, no `sku_price` rows exist (list-price seeding is off for the whole suite --
     *  see PostgresTestBase), so every licence resolves UNPRICED and no test here could ever
     *  observe a money figure change. Same fixture prices, same pattern as DisconnectTest. */
    private fun seedPrices() {
        FixtureDomain.listPrices.forEach { price ->
            jdbc.sql(
                """insert into sku_price (sku_id, currency, monthly_list_price_minor, source, effective_from)
                   values (?, ?, ?, ?, ?) on conflict do nothing""",
            ).params(price.skuId, price.monthlyPrice.currency.name, price.monthlyPrice.minorUnits, price.source, price.effectiveFrom)
                .update()
        }
    }

    private fun scanned(tag: String) =
        tenants.create("C-brief-$tag", "brief-$tag.test").let { t ->
            seedPrices()
            val job = orchestrator.runNow(t.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
            tenants.find(t.id)!! to jobs.find(t.id, job.id)!!
        }

    @Test fun `a good AI response is stored as AI and reused while the facts are unchanged`() {
        val (tenant, job) = scanned("good")
        val first = service(goodAi).briefFor(tenant, job)
        val second = service(goodAi).briefFor(tenant, job)
        assertThat(first.writtenBy).isEqualTo(WrittenBy.AI)
        assertThat(second.text.headline).isEqualTo("AI headline")
        assertThat(calls.get()).isEqualTo(1)
    }

    @Test fun `a Bedrock failure falls back to the template and retries only after 15 minutes`() {
        val (tenant, job) = scanned("fail")
        assertThat(service(failingAi).briefFor(tenant, job).writtenBy).isEqualTo(WrittenBy.TEMPLATE)
        now = now.plus(Duration.ofMinutes(14))
        service(failingAi).briefFor(tenant, job)
        assertThat(calls.get()).isEqualTo(1)
        now = now.plus(Duration.ofMinutes(2))
        assertThat(service(goodAi).briefFor(tenant, job).writtenBy).isEqualTo(WrittenBy.AI)
    }

    @Test fun `a rejected response falls back to the template`() {
        val (tenant, job) = scanned("reject")
        val brief = service(lyingAi).briefFor(tenant, job)
        assertThat(brief.writtenBy).isEqualTo(WrittenBy.TEMPLATE)
        assertThat(brief.text.actions.map { it.body }).noneMatch { it.contains("999999") }
    }

    @Test fun `the daily cap stops AI calls`() {
        val (tenant, job) = scanned("cap")
        repeat(2) { repo.recordAttempt(tenant.id, now) }
        assertThat(service(goodAi, cap = 2).briefFor(tenant, job).writtenBy).isEqualTo(WrittenBy.TEMPLATE)
        assertThat(calls.get()).isZero()
    }

    @Test fun `AI switched off never calls a writer`() {
        val (tenant, job) = scanned("off")
        assertThat(service(goodAi, enabled = false).briefFor(tenant, job).writtenBy).isEqualTo(WrittenBy.TEMPLATE)
        assertThat(calls.get()).isZero()
    }

    @Test fun `a price override changes the facts and regenerates the brief`() {
        val (tenant, job) = scanned("override")
        val before = service(goodAi).briefFor(tenant, job)
        // Through the Settings path itself: the override is stored and the scan repriced from it.
        val (skuId, listMinor) = jdbc.sql(
            "select sku_id, monthly_amount_minor from savings_line where scan_job_id = ? and monthly_amount_minor is not null limit 1",
        ).param(job.id).query { rs, _ -> rs.getString("sku_id") to rs.getLong("monthly_amount_minor") }.single()
        recompute.applyPriceOverride(tenant.id, skuId, Money(listMinor + 100, Currency.EUR), "admin@brief-override.test")
        assertThat(
            jdbc.sql("select count(*) from savings_line where scan_job_id = ? and sku_id = ? and monthly_amount_minor = ?")
                .params(job.id, skuId, listMinor + 100).query(Int::class.java).single(),
        ).describedAs("guard: the override reached the scan's savings lines").isPositive()

        val after = service(goodAi).briefFor(tenant, job)
        assertThat(after.factsHash).isNotEqualTo(before.factsHash)
        assertThat(calls.get()).isEqualTo(2)
    }

    @Test fun `a failure loading or building the facts propagates, and nothing is stored or called`() {
        val (tenant, job) = scanned("load-fails")
        val broken = mock<BriefInputsLoader> { on { load(any(), any()) } doThrow IllegalStateException("database gone") }
        val failing = BriefService(broken, repo, goodAi, AiProperties(true, "anthropic.claude-opus-5", Duration.ofSeconds(8), 20), clock)

        // Only the model is guarded by a fallback: without facts there is no template to fall back to.
        assertThatThrownBy { failing.briefFor(tenant, job) }.isInstanceOf(IllegalStateException::class.java).hasMessage("database gone")
        assertThat(repo.find(tenant.id, job.id)).isNull()
        assertThat(repo.attemptsSince(tenant.id, Instant.EPOCH)).isZero()
        assertThat(calls.get()).isZero()
    }

    @Test fun `admins without 2-step verification leave out suspended and archived accounts, as the security list does`() {
        val (tenant, job) = scanned("archived-admin")
        jdbc.sql("update seat_hygiene set admin_roles = 0, two_sv_enrolled = true, suspended = false, archived = false where scan_job_id = ?")
            .param(job.id).update()
        val (active, suspended, archived) = jdbc.sql("select seat_id from seat_hygiene where scan_job_id = ? order by seat_id limit 3")
            .param(job.id).query(java.util.UUID::class.java).list()
        fun admin(seat: java.util.UUID, set: String) =
            jdbc.sql("update seat_hygiene set admin_roles = 1, two_sv_enrolled = false$set where scan_job_id = ? and seat_id = ?")
                .params(job.id, seat).update()
        admin(active, "")
        admin(suspended, ", suspended = true")
        admin(archived, ", archived = true")

        val summary = com.licencereclaim.hygiene.HygieneEngine().summarise(
            hygiene.seats(tenant.id, job.id),
        )
        assertThat(loader.load(tenant, job).adminsWithout2sv).isEqualTo(1).isEqualTo(summary.adminsTwoSvEnrolled.no)
    }

    @Test fun `a clean domain gets the fixed message and no model call`() {
        val (tenant, job) = scanned("clean")
        jdbc.sql("delete from savings_line where scan_job_id = ?").param(job.id).update()
        jdbc.sql("update dormancy_verdict set state = 'ACTIVE' where scan_job_id = ?").param(job.id).update()
        jdbc.sql("delete from ai_seat where scan_job_id = ?").param(job.id).update()
        jdbc.sql("delete from seat_hygiene where scan_job_id = ?").param(job.id).update()
        tenants.updatePlan(tenant.id, com.licencereclaim.savings.PlanType.FLEXIBLE, null)
        jdbc.sql("update scan_job set unpriced_seat_count = 0 where id = ?").param(job.id).update()
        val brief = service(goodAi).briefFor(tenants.find(tenant.id)!!, jobs.find(tenant.id, job.id)!!)
        assertThat(brief.text.headline).isEqualTo(TemplateBriefWriter.CLEAN_HEADLINE)
        assertThat(calls.get()).isZero()
    }

    @Test fun `two concurrent loads under a cap of one make exactly one model call`() {
        val (tenant, job) = scanned("race")
        // Holds each in-lock count until both loads have counted. Without the advisory lock both
        // get here, both count zero, and both call the model. With it the second load waits on the
        // lock, the first times out here and commits, and the second then sees the cap reached.
        val barrier = CyclicBarrier(2)
        val racing = object : BriefRepository(jdbc, mapper, tx) {
            override fun countAttempts(tenantId: java.util.UUID, since: Instant): Int {
                try { barrier.await(1, TimeUnit.SECONDS) } catch (_: TimeoutException) {} catch (_: BrokenBarrierException) {}
                return super.countAttempts(tenantId, since)
            }
        }
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        val results = (1..2).map { pool.submit<StoredBrief> { start.await(); service(goodAi, cap = 1, briefs = racing).briefFor(tenant, job) } }
        start.countDown()
        results.forEach { it.get(10, TimeUnit.SECONDS) }
        pool.shutdown()
        assertThat(calls.get()).isEqualTo(1)
        assertThat(repo.attemptsSince(tenant.id, Instant.EPOCH)).isEqualTo(1)
        assertThat(repo.find(tenant.id, job.id)!!.writtenBy).isEqualTo(WrittenBy.AI)
    }

    @Test fun `a template never replaces a stored AI brief with the same facts`() {
        val (tenant, job) = scanned("keep-ai")
        val ai = service(goodAi).briefFor(tenant, job)
        repo.save(tenant.id, ai.copy(text = TemplateBriefWriter.write(ai.facts), writtenBy = WrittenBy.TEMPLATE, modelId = null, promptVersion = null))
        assertThat(repo.find(tenant.id, job.id)!!.writtenBy).isEqualTo(WrittenBy.AI)
        // A template for different facts still replaces it: the AI text describes stale figures.
        repo.save(tenant.id, ai.copy(factsHash = "other", writtenBy = WrittenBy.TEMPLATE))
        assertThat(repo.find(tenant.id, job.id)!!.writtenBy).isEqualTo(WrittenBy.TEMPLATE)
    }

    @Test fun `a failed attempt racing a success returns the stored AI brief, not its template`() {
        val (tenant, job) = scanned("race-fail")
        val winner = service(goodAi).briefFor(tenant, job)
        jdbc.sql("delete from scan_brief").update()
        // While this load waits on the model, a concurrent load stores its AI brief, then this one fails.
        val racingFailure = BriefWriter { calls.incrementAndGet(); repo.save(tenant.id, winner); throw RuntimeException("timeout") }
        val served = service(racingFailure).briefFor(tenant, job)
        assertThat(served.writtenBy).isEqualTo(WrittenBy.AI)
        assertThat(repo.find(tenant.id, job.id)!!.writtenBy).isEqualTo(WrittenBy.AI)
    }

    @Test fun `a capped tenant with a matching stored template gets it back without a re-save`() {
        val (tenant, job) = scanned("cap-stored")
        val stored = service(null).briefFor(tenant, job)
        repeat(2) { repo.recordAttempt(tenant.id, now) }
        now = now.plus(Duration.ofMinutes(5))
        val served = service(goodAi, cap = 2).briefFor(tenant, job)
        assertThat(served).isEqualTo(stored)
        assertThat(repo.find(tenant.id, job.id)!!.createdAt).isEqualTo(stored.createdAt)
        assertThat(calls.get()).isZero()
    }

    @Test fun `with AI turned off a stored AI brief is not served, but kept for when AI returns`() {
        val (tenant, job) = scanned("turned-off")
        assertThat(service(goodAi).briefFor(tenant, job).writtenBy).isEqualTo(WrittenBy.AI)
        val off = service(null).briefFor(tenant, job)
        assertThat(off.writtenBy).isEqualTo(WrittenBy.TEMPLATE)
        assertThat(off.text).isEqualTo(TemplateBriefWriter.write(off.facts))
        assertThat(service(goodAi, enabled = false).briefFor(tenant, job).writtenBy).isEqualTo(WrittenBy.TEMPLATE)
        assertThat(repo.find(tenant.id, job.id)!!.writtenBy).isEqualTo(WrittenBy.AI)
        assertThat(service(goodAi).briefFor(tenant, job).text.headline).isEqualTo("AI headline")
        assertThat(calls.get()).isEqualTo(1)
    }
}
