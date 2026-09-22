package com.licencereclaim.scan

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.PostgresTestBase
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.google.LicenceAssignment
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
import java.time.Instant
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

    /**
     * A single-seat client, distinct per [prefix]. `RosterStage`/`SeatRepository` derive a
     * seat's id deterministically from the Google user id alone (`ReclamationCalculator
     * .seatIdFor`), with no tenant component -- harmless in production, where Google user ids
     * are globally unique, but it means reusing [FixtureDomain.client] verbatim across several
     * *synthetic* tenants in one test collides on `seat.id`. A distinct prefix per tenant
     * keeps each tenant's seat ids disjoint, the same way every other test in this suite gives
     * each tenant its own user ids.
     */
    private fun singleUserClient(prefix: String): FakeGoogleWorkspaceClient {
        val user = GoogleUser(
            id = "$prefix-u1", primaryEmail = "$prefix-u1@t.test", suspended = false, archived = false,
            orgUnitPath = "/", creationTime = Instant.parse("2024-01-01T00:00:00Z"), lastLoginTime = null,
        )
        val licence = LicenceAssignment(user.id, "Google-Apps", STANDARD_SKU, STANDARD_SKU)
        return FakeGoogleWorkspaceClient(listOf(user), listOf(licence), emptyMap())
    }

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
     */
    @Test
    fun `realisable now reflects whether the tenant's plan permits releasing licences`() {
        seedPrices()
        val asOf = FixtureDomain.TODAY

        val flexible = tenants.create("C-flex", "flex.test")
        tenants.updatePlan(flexible.id, PlanType.FLEXIBLE, null)
        val flexJob = jobs.create(flexible.id, FixtureDomain.THRESHOLD_DAYS)
        rosterStage.run(tenants.find(flexible.id)!!, flexJob, singleUserClient("flex"), asOf)

        val committed = tenants.create("C-annual", "annual.test")
        tenants.updatePlan(committed.id, PlanType.ANNUAL_COMMITMENT, LocalDate.of(2027, 3, 31))
        val annualJob = jobs.create(committed.id, FixtureDomain.THRESHOLD_DAYS)
        rosterStage.run(tenants.find(committed.id)!!, annualJob, singleUserClient("annual"), asOf)

        val unknown = tenants.create("C-unknown", "unknown.test")
        val unknownJob = jobs.create(unknown.id, FixtureDomain.THRESHOLD_DAYS)
        rosterStage.run(tenants.find(unknown.id)!!, unknownJob, singleUserClient("unknown"), asOf)

        assertThat(realisableNowValues(flexible.id, flexJob.id)).containsOnly(true)
        assertThat(realisableNowValues(committed.id, annualJob.id)).containsOnly(false)
        assertThat(realisableNowValues(unknown.id, unknownJob.id)).containsOnly(true)
    }

    private companion object {
        const val STANDARD_SKU = "1010020027"
    }
}
