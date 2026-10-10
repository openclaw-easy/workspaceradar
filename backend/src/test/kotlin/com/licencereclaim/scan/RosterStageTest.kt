package com.licencereclaim.scan

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.PostgresTestBase
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.RecordingGoogleWorkspaceClient
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.SkuPriceRepository
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.LocalDate
import java.util.UUID

/**
 * Regression coverage for [RosterStage], which keeps the zero-friction promise (spec
 * section 4) honest: Directory + Licensing return in seconds, so this publishes a real,
 * priced roster figure -- not an estimate -- before any dormancy work begins.
 *
 * Arithmetic pinned to [FixtureDomain]'s 316-seat composition: 204 Business Standard at
 * 1380 minor, 80 Business Plus at 2200, 30 Enterprise Standard at 2530, and 2 Frontline
 * Starter with no price row at all.
 */
class RosterStageTest(
    @Autowired val rosterStage: RosterStage,
    @Autowired val orchestrator: ScanOrchestrator,
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val seats: SeatRepository,
    @Autowired val results: ScanResultRepository,
    @Autowired val prices: SkuPriceRepository,
    @Autowired val evidence: EvidenceRepository,
    @Autowired val objectMapper: ObjectMapper,
    @Autowired val jdbc: JdbcClient,
) : PostgresTestBase() {

    private fun seedPrices() {
        FixtureDomain.listPrices.forEach { price ->
            jdbc.sql(
                """insert into sku_price (sku_id, currency, monthly_list_price_minor, source, effective_from)
                   values (?, ?, ?, ?, ?)
                   on conflict (sku_id, currency, effective_from, source) do nothing""",
            ).params(
                price.skuId, price.monthlyPrice.currency.name, price.monthlyPrice.minorUnits,
                price.source, price.effectiveFrom,
            ).update()
        }
    }

    private fun countSeatLicences(jobId: UUID): Int =
        jdbc.sql("select count(*) from seat_licence where scan_job_id = ?")
            .param(jobId).query(Int::class.java).single()

    /** Reads the persisted column directly -- what the API and UI actually read -- rather
     *  than the in-memory value passed into [RosterStage.run], so a repository-layer bug in
     *  the write path would show up here too. */
    private fun realisableNowValues(tenantId: UUID, jobId: UUID): List<Boolean> =
        jdbc.sql("select distinct realisable_now from savings_line where tenant_id = ? and scan_job_id = ?")
            .params(tenantId, jobId).query(Boolean::class.java).list()

    @Test
    fun `publishes a real committed figure before any dormancy work`() {
        seedPrices()
        val tenant = tenants.create("C-roster-figure", "roster-figure.test")
        val job = jobs.create(tenant.id, FixtureDomain.THRESHOLD_DAYS)

        val result = rosterStage.run(tenant, job, FixtureDomain.client, FixtureDomain.TODAY)

        assertThat(result.seatCount).isEqualTo(FixtureDomain.EXPECTED_TOTAL_SEATS)
        assertThat(result.monthlyCommitted)
            .isEqualTo(Money(204 * 1380L + 80 * 2200L + 30 * 2530L, Currency.EUR))
        assertThat(result.unpricedSeats).isEqualTo(2)
        assertThat(jobs.find(tenant.id, job.id)!!.status).isEqualTo(ScanStatus.ROSTER_READY)
    }

    @Test
    fun `a rescan keeps one seat row per user and re-scopes licences to the new job`() {
        seedPrices()
        val tenant = tenants.create("C-roster-rescan", "roster-rescan.test")
        val job1 = jobs.create(tenant.id, FixtureDomain.THRESHOLD_DAYS)
        val job2 = jobs.create(tenant.id, FixtureDomain.THRESHOLD_DAYS)

        rosterStage.run(tenant, job1, FixtureDomain.client, FixtureDomain.TODAY)
        rosterStage.run(tenant, job2, FixtureDomain.client, FixtureDomain.TODAY)

        assertThat(seats.count(tenant.id)).isEqualTo(FixtureDomain.EXPECTED_TOTAL_SEATS)
        assertThat(countSeatLicences(job1.id)).isEqualTo(FixtureDomain.EXPECTED_TOTAL_SEATS)
        assertThat(countSeatLicences(job2.id)).isEqualTo(FixtureDomain.EXPECTED_TOTAL_SEATS)
    }

    @Test
    fun `records evidence for the directory and licensing calls`() {
        seedPrices()
        val tenant = tenants.create("C-roster-evidence", "roster-evidence.test")
        val job = jobs.create(tenant.id, FixtureDomain.THRESHOLD_DAYS)
        val recording = RecordingGoogleWorkspaceClient(FixtureDomain.client, evidence, tenant.id, job.id, objectMapper)

        rosterStage.run(tenant, job, recording, FixtureDomain.TODAY)

        val apis = evidence.all(tenant.id, job.id).map { it.api }
        assertThat(apis).contains("directory", "licensing")
    }

    /**
     * The structural fix for the two-meanings bug: `savings_line` is written solely by
     * [DormancyStage], never by [RosterStage]. After the roster stage alone, the table must
     * be empty for this job -- a reader hitting the window between `ROSTER_READY` and stage 2
     * finishing must never see every licensed seat listed as a "saving". The committed-spend
     * figures the roster stage DOES publish live on `scan_job` instead, and land in the same
     * UPDATE as the `ROSTER_READY` status transition.
     */
    @Test
    fun `the roster stage writes no savings lines`() {
        seedPrices()
        val tenant = tenants.create("C-roster-no-savings", "roster-no-savings.test")
        val job = jobs.create(tenant.id, FixtureDomain.THRESHOLD_DAYS)

        rosterStage.run(tenant, job, FixtureDomain.client, FixtureDomain.TODAY)

        assertThat(results.savingsLines(tenant.id, job.id)).isEmpty()

        val rosterReady = jobs.find(tenant.id, job.id)!!
        assertThat(rosterReady.status).isEqualTo(ScanStatus.ROSTER_READY)
        assertThat(rosterReady.seatCount).isEqualTo(FixtureDomain.EXPECTED_TOTAL_SEATS)
        assertThat(rosterReady.committedMonthlyMinor).isEqualTo(533_420L)
        assertThat(rosterReady.unpricedSeatCount).isEqualTo(2)
    }

    @Test
    fun `an unpriced seat contributes no money but is counted`() {
        seedPrices()
        val tenant = tenants.create("C-roster-unpriced", "roster-unpriced.test")
        val job = jobs.create(tenant.id, FixtureDomain.THRESHOLD_DAYS)

        val result = rosterStage.run(tenant, job, FixtureDomain.client, FixtureDomain.TODAY)

        assertThat(result.unpricedSeats).isEqualTo(2)
        // The committed figure equals exactly the priced-SKU sum -- the 2 Frontline seats
        // (no price row) add nothing, not a zero line item folded into the total.
        assertThat(result.monthlyCommitted)
            .isEqualTo(Money(204 * 1380L + 80 * 2200L + 30 * 2530L, Currency.EUR))
    }

    /**
     * CLAUDE.md Risk 1: "The UI must never promise savings that the customer's plan cannot
     * realise this month." `realisable_now` is the column that promise depends on, and it is
     * read back from the database -- not the in-memory value -- so a repository-layer mistake
     * would surface here too. UNKNOWN is the non-obvious branch (stores `true`, per the
     * batch's ruling that the column means "the plan permits realising now") and the one a
     * future reader is most likely to "correct" the wrong way, so it gets its own case rather
     * than being folded into the flexible/annual pair.
     *
     * Runs through [ScanOrchestrator.runNow] rather than [RosterStage] alone -- `realisable_now`
     * lives on `savings_line`, which only stage 2 (dormancy) ever writes now that the roster
     * stage's committed figures moved onto `scan_job`. Reading `savings_line` after roster
     * alone would find nothing to assert on.
     */
    @Test
    fun `realisable now reflects whether the tenant's plan permits releasing licences`() {
        seedPrices()
        val asOf = FixtureDomain.TODAY

        val flexible = tenants.create("C-flex", "flex.test")
        tenants.updatePlan(flexible.id, PlanType.FLEXIBLE, null)
        val flexJob = orchestrator.runNow(flexible.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, asOf)

        val committed = tenants.create("C-annual", "annual.test")
        tenants.updatePlan(committed.id, PlanType.ANNUAL_COMMITMENT, LocalDate.of(2027, 3, 31))
        val annualJob = orchestrator.runNow(committed.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, asOf)

        val unknown = tenants.create("C-unknown", "unknown.test")
        val unknownJob = orchestrator.runNow(unknown.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, asOf)

        assertThat(realisableNowValues(flexible.id, flexJob.id)).containsOnly(true)
        assertThat(realisableNowValues(committed.id, annualJob.id)).containsOnly(false)
        assertThat(realisableNowValues(unknown.id, unknownJob.id)).containsOnly(true)
    }

    /**
     * Proves the tenant-scoped seat id fix (`ReclamationCalculator.seatIdFor(tenantId,
     * googleUserId)`): two tenants scanning the exact same [FixtureDomain.client] -- same
     * Google user ids, same everything -- must not collide on `seat.id`. Before the fix, the
     * second `rosterStage.run` below would throw a `DuplicateKeyException` on `seat_pkey`,
     * because the seat id was derived from the Google user id alone.
     */
    @Test
    fun `two tenants scanning the same fixture keep separate, non-colliding seat rows`() {
        seedPrices()
        val tenantA = tenants.create("C-roster-multi-a", "roster-multi-a.test")
        val tenantB = tenants.create("C-roster-multi-b", "roster-multi-b.test")
        val jobA = jobs.create(tenantA.id, FixtureDomain.THRESHOLD_DAYS)
        val jobB = jobs.create(tenantB.id, FixtureDomain.THRESHOLD_DAYS)

        rosterStage.run(tenantA, jobA, FixtureDomain.client, FixtureDomain.TODAY)
        rosterStage.run(tenantB, jobB, FixtureDomain.client, FixtureDomain.TODAY)

        assertThat(seats.count(tenantA.id)).isEqualTo(FixtureDomain.EXPECTED_TOTAL_SEATS)
        assertThat(seats.count(tenantB.id)).isEqualTo(FixtureDomain.EXPECTED_TOTAL_SEATS)

        val totalSeats = jdbc.sql("select count(*) from seat").query(Int::class.java).single()
        assertThat(totalSeats).isEqualTo(2 * FixtureDomain.EXPECTED_TOTAL_SEATS)

        val distinctIds = jdbc.sql("select count(distinct id) from seat").query(Int::class.java).single()
        assertThat(distinctIds).isEqualTo(totalSeats)
    }

    /** Licensing can return one (user, SKU) twice, across pages while assignments change. The
     *  figure published at ROSTER_READY must count that licence once, as the final one does. */
    @Test
    fun `a licence the Licensing API lists twice is counted once in the committed figure`() {
        seedPrices()
        val tenant = tenants.create("C-roster-dup", "roster-dup.test")
        val job = jobs.create(tenant.id, FixtureDomain.THRESHOLD_DAYS)
        val repeated = object : GoogleWorkspaceClient by FixtureDomain.client {
            override fun listLicenceAssignments() =
                FixtureDomain.client.listLicenceAssignments().let { it + it.first() }
        }

        val result = rosterStage.run(tenant, job, repeated, FixtureDomain.TODAY)

        assertThat(result.monthlyCommitted)
            .isEqualTo(Money(204 * 1380L + 80 * 2200L + 30 * 2530L, Currency.EUR))
        assertThat(result.roster.licences).hasSize(FixtureDomain.EXPECTED_TOTAL_SEATS)
        assertThat(jobs.find(tenant.id, job.id)!!.committedMonthlyMinor).isEqualTo(204 * 1380L + 80 * 2200L + 30 * 2530L)
    }
}
