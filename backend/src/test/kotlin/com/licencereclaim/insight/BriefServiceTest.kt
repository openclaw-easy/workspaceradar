package com.licencereclaim.insight

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.BriefRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.scan.ScanOrchestrator
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger

class BriefServiceTest(
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val orchestrator: ScanOrchestrator,
    @Autowired val loader: BriefInputsLoader,
    @Autowired val repo: BriefRepository,
    @Autowired val jdbc: JdbcClient,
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

    private fun service(ai: BriefWriter?, enabled: Boolean = true, cap: Int = 20) =
        BriefService(loader, repo, ai, AiProperties(enabled, "anthropic.claude-opus-5", Duration.ofSeconds(8), cap), clock)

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
        jdbc.sql("update savings_line set monthly_amount_minor = monthly_amount_minor + 100 where scan_job_id = ? and monthly_amount_minor is not null")
            .param(job.id).update()
        val after = service(goodAi).briefFor(tenant, job)
        assertThat(after.factsHash).isNotEqualTo(before.factsHash)
        assertThat(calls.get()).isEqualTo(2)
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
}
