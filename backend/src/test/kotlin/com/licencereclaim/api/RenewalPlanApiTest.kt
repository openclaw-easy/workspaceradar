package com.licencereclaim.api

import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.SkuPriceRepository
import com.licencereclaim.savings.PlanType
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.get
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

/** `GET /api/v1/scans/{id}/renewal-plan` and its CSV (docs/FEATURES.md, Batch 4 feature 3). */
class RenewalPlanApiTest : ApiTestBase() {

    @Autowired private lateinit var prices: SkuPriceRepository

    private val renewal = LocalDate.now(java.time.ZoneId.of("Europe/Berlin")).plusDays(100)

    private fun plan(tenantId: UUID, jobId: UUID): JsonNode = objectMapper.readTree(
        mockMvc.get("/api/v1/scans/$jobId/renewal-plan") { signedIn(tenantId) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString,
    )

    private fun savings(tenantId: UUID, jobId: UUID): JsonNode = objectMapper.readTree(
        mockMvc.get("/api/v1/scans/$jobId/savings") { signedIn(tenantId) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString,
    )

    private fun annualScan(tag: String, date: LocalDate? = renewal): Pair<UUID, UUID> {
        val (tenantId, jobId) = runFixtureScan(tag)
        tenants.updatePlan(tenantId, PlanType.ANNUAL_COMMITMENT, date)
        return tenantId to jobId
    }

    @Test
    fun `an annual tenant gets every dormant seat, biggest saving first, totalling the savings envelope`() {
        val (tenantId, jobId) = annualScan("renewal-ready")
        val body = plan(tenantId, jobId)

        assertThat(body["state"].asText()).isEqualTo("READY")
        assertThat(body["renewalDate"].asText()).isEqualTo(renewal.toString())
        assertThat(body["daysToRenewal"].asLong())
            .isEqualTo(ChronoUnit.DAYS.between(LocalDate.now(java.time.ZoneId.of("Europe/Berlin")), renewal))

        // No figure that is not already in the savings envelope.
        val envelope = savings(tenantId, jobId)["realisableAtRenewal"]
        assertThat(body["atRenewalTotal"]).isEqualTo(envelope)
        assertThat(body["atRenewalTotal"]["minorUnits"].asLong()).isEqualTo(FixtureDomain.EXPECTED_REALISABLE_MINOR)

        val seats = body["seats"].toList()
        assertThat(seats).hasSize(FixtureDomain.EXPECTED_DORMANT_SEATS)
        assertThat(seats.sumOf { it["monthlyAtRenewal"]?.get("minorUnits")?.asLong() ?: 0L })
            .isEqualTo(FixtureDomain.EXPECTED_REALISABLE_MINOR)
        // Enterprise (25.30) first, then Plus (22.00), then Standard (13.80); unpriced Frontline last.
        assertThat(seats.take(3).map { it["primaryEmail"].asText() }).allMatch { it.startsWith("ent-dormant-") }
        assertThat(seats.subList(3, 13).map { it["primaryEmail"].asText() }).allMatch { it.startsWith("bp-dormant-") }
        assertThat(seats.takeLast(2).map { it["primaryEmail"].asText() }).allMatch { it.startsWith("fl-dormant-") }
        seats.takeLast(2).forEach {
            assertThat(it["monthlyAtRenewal"].isNull).isTrue()
            assertThat(it["unpricedLicenceCount"].asInt()).isEqualTo(1)
        }
        // Each seat says how sure the verdict is.
        assertThat(seats).allMatch { it["confidence"].asText() in setOf("HIGH", "DEGRADED") }
        // Fixture prices are list prices, and the screen must say which plan's list price they are.
        assertThat(body["listPriceOnAnnualPlan"].asBoolean()).isTrue()
    }

    @Test
    fun `no plan is shown to a tenant who is not on an annual commitment`() {
        val (tenantId, jobId) = runFixtureScan("renewal-unknown")
        assertThat(plan(tenantId, jobId)["state"].asText()).isEqualTo("NOT_ANNUAL")

        tenants.updatePlan(tenantId, PlanType.FLEXIBLE, renewal)
        val body = plan(tenantId, jobId)
        assertThat(body["state"].asText()).isEqualTo("NOT_ANNUAL")
        assertThat(body["seats"]).isEmpty()
        assertThat(body["atRenewalTotal"].isNull).isTrue()
    }

    @Test
    fun `an annual tenant without a renewal date is asked for one, and a past date asks for the next`() {
        val (tenantId, jobId) = annualScan("renewal-nodate", date = null)
        assertThat(plan(tenantId, jobId)["state"].asText()).isEqualTo("NEEDS_RENEWAL_DATE")

        tenants.updatePlan(tenantId, PlanType.ANNUAL_COMMITMENT, LocalDate.now(java.time.ZoneId.of("Europe/Berlin")).minusDays(3))
        val passed = plan(tenantId, jobId)
        assertThat(passed["state"].asText()).isEqualTo("RENEWAL_PASSED")
        assertThat(passed["seats"]).isEmpty()
    }

    @Test
    fun `the CSV carries the plan in the same order, with its qualifiers on the first line`() {
        val (tenantId, jobId) = annualScan("renewal-csv")
        val response = mockMvc.get("/api/v1/scans/$jobId/renewal-plan.csv") { signedIn(tenantId) }
            .andExpect {
                status { isOk() }
                header { string("Content-Disposition", "attachment; filename=\"renewal-plan-$jobId.csv\"") }
            }.andReturn().response
        val lines = response.contentAsString.trimEnd().lines()

        assertThat(lines[0]).startsWith("# status=COMPLETE")
            .contains("renewal_date=$renewal")
            .contains("at_renewal_total_minor=${FixtureDomain.EXPECTED_REALISABLE_MINOR}")
            .contains("note=list_prices_are_annual_plan_rates")
            .doesNotContain("flexible")
        assertThat(lines[1]).startsWith("rank,primary_email,")
        assertThat(lines).hasSize(2 + FixtureDomain.EXPECTED_DORMANT_SEATS)
        assertThat(lines[2]).startsWith("1,ent-dormant-")
        // Unpriced rows leave the amount empty, never 0.
        assertThat(lines.last()).contains("fl-dormant-").contains(",,,")
    }

    @Test
    fun `there is no CSV when there is no plan`() {
        val (tenantId, jobId) = runFixtureScan("renewal-csv-none")
        mockMvc.get("/api/v1/scans/$jobId/renewal-plan.csv") { signedIn(tenantId) }
            .andExpect { status { isConflict() } }
    }

    @Test
    fun `a running scan is PENDING, a failed one is 409, and the usual session and tenant guards hold`() {
        val tenant = tenants.create("C-renewal-guards", "renewal-guards.test")
        tenants.updatePlan(tenant.id, PlanType.ANNUAL_COMMITMENT, renewal)
        val running = jobs.create(tenant.id, FixtureDomain.THRESHOLD_DAYS)
        assertThat(plan(tenant.id, running.id)["state"].asText()).isEqualTo("PENDING")

        jobs.markFailed(tenant.id, running.id, "NO_USAGE_DATA", null)
        mockMvc.get("/api/v1/scans/${running.id}/renewal-plan") { signedIn(tenant.id) }
            .andExpect { status { isEqualTo(409) } }
        mockMvc.get("/api/v1/scans/${running.id}/renewal-plan.csv") { signedIn(tenant.id) }
            .andExpect { status { isEqualTo(409) } }

        val (_, otherJob) = annualScan("renewal-other")
        mockMvc.get("/api/v1/scans/$otherJob/renewal-plan") { signedIn(tenant.id) }
            .andExpect { status { isNotFound() } }
        mockMvc.get("/api/v1/scans/$otherJob/renewal-plan.csv") { signedIn(tenant.id) }
            .andExpect { status { isNotFound() } }
        mockMvc.get("/api/v1/scans/$otherJob/renewal-plan").andExpect { status { isUnauthorized() } }
        mockMvc.get("/api/v1/scans/$otherJob/renewal-plan.csv").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `there is no at-risk group unless the plan is READY, however many seats are at risk`() {
        val (tenantId, jobId) = runFixtureScan("renewal-at-risk-states")
        val today = LocalDate.now(java.time.ZoneId.of("Europe/Berlin"))
        val atRisk = seatIdByEmailPrefix(tenantId, "bs-active-0@")
        jdbc.sql(
            """update dormancy_verdict dv
               set last_activity_at = ((j.usage_snapshot_date - 45)::timestamp at time zone 'UTC')
               from scan_job j where j.id = dv.scan_job_id and dv.scan_job_id = ? and dv.seat_id = ?""",
        ).params(jobId, atRisk).update()
        fun group(type: PlanType, renewal: LocalDate?): Pair<String, JsonNode?> {
            tenants.updatePlan(tenantId, type, renewal)
            val body = plan(tenantId, jobId)
            return body["state"].asText() to body["atRiskBeforeRenewal"]?.takeIf { !it.isNull }
        }

        // Guard: with a READY plan this seat is in the group, so its absence below means something.
        val (readyState, ready) = group(PlanType.ANNUAL_COMMITMENT, today.plusDays(100))
        assertThat(readyState).isEqualTo("READY")
        assertThat(ready!!["seats"].map { UUID.fromString(it["seatId"].asText()) }).contains(atRisk)

        listOf(
            Triple(PlanType.FLEXIBLE, today.plusDays(100), "NOT_ANNUAL"),
            Triple(PlanType.UNKNOWN, today.plusDays(100), "NOT_ANNUAL"),
            Triple(PlanType.ANNUAL_COMMITMENT, null, "NEEDS_RENEWAL_DATE"),
            Triple(PlanType.ANNUAL_COMMITMENT, today.minusDays(3), "RENEWAL_PASSED"),
        ).forEach { (type, renewal, expected) ->
            val (state, atRiskGroup) = group(type, renewal)
            assertThat(state).isEqualTo(expected)
            assertThat(atRiskGroup).describedAs("$type / $renewal").isNull()
        }
    }

    @Test
    fun `seats likely unused by renewal are a separate group, never added to the releasable total`() {
        val (tenantId, jobId) = runFixtureScan("renewal-at-risk")
        val renewal = FixtureDomain.TODAY.plusDays(200)
        tenants.updatePlan(tenantId, PlanType.ANNUAL_COMMITMENT, renewal)
        // Deviation from the brief: the brief's version selects its two seats and asserts
        // seatCount == 2 in one step. Two things make that literal count unreliable against
        // the full FixtureDomain: (1) it already carries two ACTIVE/HIGH seats whose only
        // signal is a non-accounts one older than 30 days (bs-gmail-active-2,
        // bs-count-active-0), which are at risk with no manipulation at all; and (2) seat_id
        // is a fresh random UUID per run, so "order by seat_id limit 2" can occasionally
        // reselect one of those same two seats, making the total 3 instead of 4. Captured
        // ids and `containsAll`, not a literal count, is exactly the idiom
        // `SeatApiTest.makeAtRisk`'s own callers already use for this reason.
        val madeIds = jdbc.sql(
            """select seat_id from dormancy_verdict where scan_job_id = ? and state = 'ACTIVE'
               and confidence = 'HIGH' and last_activity_at is not null order by seat_id limit 2""",
        ).param(jobId).query(UUID::class.java).list()
        // One statement per seat: this codebase deliberately avoids binding array parameters.
        madeIds.forEach { seatId ->
            jdbc.sql(
                """update dormancy_verdict dv
                   set last_activity_at = ((j.usage_snapshot_date - 45)::timestamp at time zone 'UTC')
                   from scan_job j where j.id = dv.scan_job_id and dv.scan_job_id = ? and dv.seat_id = ?""",
            ).params(jobId, seatId).update()
        }
        val before = plan(tenantId, jobId)

        val flaggedIds = before["atRiskBeforeRenewal"]["seats"].map { UUID.fromString(it["seatId"].asText()) }
        assertThat(flaggedIds)
            .describedAs("guard: the two seats this test puts at risk must show up in the group")
            .containsAll(madeIds)
        assertThat(before["atRiskBeforeRenewal"]["seats"][0]["projectedDormantOn"].asText()).isNotBlank()
        val savingsTotal = savings(tenantId, jobId)["realisableAtRenewal"]["minorUnits"].asLong()
        assertThat(before["atRenewalTotal"]["minorUnits"].asLong()).isEqualTo(savingsTotal)
    }

    @Test
    fun `the at-risk group's total sums its priced licences, counts the unpriced ones, and says where prices came from`() {
        val (tenantId, jobId) = runFixtureScan("renewal-at-risk-money")
        tenants.updatePlan(tenantId, PlanType.ANNUAL_COMMITMENT, LocalDate.now(java.time.ZoneId.of("Europe/Berlin")).plusDays(100))
        val standard = seatIdByEmailPrefix(tenantId, "bs-active-0@")
        val plus = seatIdByEmailPrefix(tenantId, "bp-active-0@")
        listOf(standard, plus).forEach { seatId ->
            jdbc.sql(
                """update dormancy_verdict dv
                   set last_activity_at = ((j.usage_snapshot_date - 45)::timestamp at time zone 'UTC')
                   from scan_job j where j.id = dv.scan_job_id and dv.scan_job_id = ? and dv.seat_id = ?""",
            ).params(jobId, seatId).update()
        }
        // A second licence on the Plus seat with no price anywhere (Frontline has no list price).
        jdbc.sql(
            """insert into seat_licence (id, tenant_id, scan_job_id, seat_id, product_id, sku_id, sku_name)
               values (?, ?, ?, ?, 'Google-Apps', '1010020030', 'Frontline')""",
        ).params(UUID.randomUUID(), tenantId, jobId, plus).update()

        val group = plan(tenantId, jobId)["atRiskBeforeRenewal"]
        val seats = group["seats"].toList()
        assertThat(seats.map { UUID.fromString(it["seatId"].asText()) }).describedAs("guard").contains(standard, plus)
        // The oracle: every seat's own priced amount (list prices, no overrides), and one
        // Frontline licence per the insert above plus any the fixture already put at risk.
        val expectedTotal = seats.sumOf { it["monthly"]?.takeIf { m -> !m.isNull }?.get("minorUnits")?.asLong() ?: 0L }
        val unpricedInGroup = seats.sumOf { s ->
            jdbc.sql("select count(*) from seat_licence where scan_job_id = ? and seat_id = ? and sku_id = '1010020030'")
                .params(jobId, UUID.fromString(s["seatId"].asText())).query(Int::class.java).single()
        }
        assertThat(seats.first { it["seatId"].asText() == plus.toString() }["monthly"]["minorUnits"].asLong()).isEqualTo(2200)
        assertThat(seats.first { it["seatId"].asText() == standard.toString() }["monthly"]["minorUnits"].asLong()).isEqualTo(1380)
        assertThat(group["monthlyTotal"]["minorUnits"].asLong()).isEqualTo(expectedTotal)
        assertThat(group["unpricedLicenceCount"].asInt()).isEqualTo(unpricedInGroup).isGreaterThanOrEqualTo(1)
        assertThat(group["provenance"].asText()).isEqualTo("LIST_PRICE_ESTIMATE")

        // Once the admin has declared every priced SKU, the total is theirs, not an estimate.
        listOf("1010020027", "1010020020", "1010020025").forEach {
            prices.upsertOverride(tenantId, it, Money(1000, Currency.EUR), "test")
        }
        assertThat(plan(tenantId, jobId)["atRiskBeforeRenewal"]["provenance"].asText()).isEqualTo("ADMIN_DECLARED")
    }
}
