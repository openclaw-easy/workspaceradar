package com.licencereclaim.api

import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

/** `GET /api/v1/scans/{id}/renewal-plan` and its CSV (docs/FEATURES.md, Batch 4 feature 3). */
class RenewalPlanApiTest : ApiTestBase() {

    private val renewal = LocalDate.now(java.time.ZoneId.of("Europe/Berlin")).plusDays(100)

    private fun plan(tenantId: UUID, jobId: UUID): JsonNode = objectMapper.readTree(
        mockMvc.get("/api/v1/scans/$jobId/renewal-plan") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString,
    )

    private fun savings(tenantId: UUID, jobId: UUID): JsonNode = objectMapper.readTree(
        mockMvc.get("/api/v1/scans/$jobId/savings") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId) }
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
        // Fixture prices are list prices, and on an annual plan the screen must say they overstate.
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
        val response = mockMvc.get("/api/v1/scans/$jobId/renewal-plan.csv") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId) }
            .andExpect {
                status { isOk() }
                header { string("Content-Disposition", "attachment; filename=\"renewal-plan-$jobId.csv\"") }
            }.andReturn().response
        val lines = response.contentAsString.trimEnd().lines()

        assertThat(lines[0]).startsWith("# status=COMPLETE")
            .contains("renewal_date=$renewal")
            .contains("at_renewal_total_minor=${FixtureDomain.EXPECTED_REALISABLE_MINOR}")
            .contains("note=list_prices_are_flexible_plan_rates")
        assertThat(lines[1]).startsWith("rank,primary_email,")
        assertThat(lines).hasSize(2 + FixtureDomain.EXPECTED_DORMANT_SEATS)
        assertThat(lines[2]).startsWith("1,ent-dormant-")
        // Unpriced rows leave the amount empty, never 0.
        assertThat(lines.last()).contains("fl-dormant-").contains(",,,")
    }

    @Test
    fun `there is no CSV when there is no plan`() {
        val (tenantId, jobId) = runFixtureScan("renewal-csv-none")
        mockMvc.get("/api/v1/scans/$jobId/renewal-plan.csv") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId) }
            .andExpect { status { isConflict() } }
    }

    @Test
    fun `a running scan is PENDING, a failed one is 409, and the usual session and tenant guards hold`() {
        val tenant = tenants.create("C-renewal-guards", "renewal-guards.test")
        tenants.updatePlan(tenant.id, PlanType.ANNUAL_COMMITMENT, renewal)
        val running = jobs.create(tenant.id, FixtureDomain.THRESHOLD_DAYS)
        assertThat(plan(tenant.id, running.id)["state"].asText()).isEqualTo("PENDING")

        jobs.markFailed(tenant.id, running.id, "NO_USAGE_DATA", null)
        mockMvc.get("/api/v1/scans/${running.id}/renewal-plan") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
            .andExpect { status { isEqualTo(409) } }
        mockMvc.get("/api/v1/scans/${running.id}/renewal-plan.csv") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
            .andExpect { status { isEqualTo(409) } }

        val (_, otherJob) = annualScan("renewal-other")
        mockMvc.get("/api/v1/scans/$otherJob/renewal-plan") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
            .andExpect { status { isNotFound() } }
        mockMvc.get("/api/v1/scans/$otherJob/renewal-plan.csv") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
            .andExpect { status { isNotFound() } }
        mockMvc.get("/api/v1/scans/$otherJob/renewal-plan").andExpect { status { isUnauthorized() } }
        mockMvc.get("/api/v1/scans/$otherJob/renewal-plan.csv").andExpect { status { isUnauthorized() } }
    }
}
