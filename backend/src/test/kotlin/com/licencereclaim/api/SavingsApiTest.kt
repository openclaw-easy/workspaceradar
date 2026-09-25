package com.licencereclaim.api

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.PostgresTestBase
import com.licencereclaim.api.dto.ScanCreateRequestDto
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.google.ActivitySignalMapper
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.dormancy.DormancyEngine
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.savings.PlanType
import com.licencereclaim.scan.RosterStage
import com.licencereclaim.scan.ScanOrchestrator
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** `GET /api/v1/scans/{id}/savings`: the realisable figures, the job-state variants, `pricedAt`, and the last-login divergence count. Shared setup and helpers: [ApiTestBase]. */
class SavingsApiTest : ApiTestBase() {

    @Test
    fun `the savings response counts the seats a last-login tool would get wrong`() {
        val (tenantId, jobId) = runFixtureScan("lastlogin-divergence")

        mockMvc.get("/api/v1/scans/$jobId/savings") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId) }
            .andExpect { status { isOk() } }
            // The fixture plants exactly four ACTIVE seats whose entire evidence of use is a
            // non-accounts signal and which carry NO accounts:last_login_time at all -- the
            // three gmail-only seats and the one emails-sent-only seat (see FixtureDomain's
            // KDoc). A last-login tool sees nothing for any of them and calls all four dormant.
            // That is the product's whole differentiator, asserted as a number.
            .andExpect { jsonPath("$.lastLoginMisleadingCount") { value(4) } }
            // Not the same thing as the UNKNOWN seats, and the two must never be conflated:
            // UNKNOWN is absence of data, this is evidence of use that last-login misses.
            .andExpect { jsonPath("$.unknownSeatCount") { value(4) } }
    }

    @Test
    fun `an unknown seat is never counted as one a last-login tool would get wrong`() {
        val (tenantId, jobId) = runFixtureScan("lastlogin-unknown-excluded")
        val verdictStates = jdbc.sql(
            "select state, count(*) from dormancy_verdict where tenant_id = ? and scan_job_id = ? group by state",
        ).params(tenantId, jobId).query { rs, _ -> rs.getString("state") to rs.getInt("count") }.list().toMap()

        // Guard the guard: if the fixture ever stopped producing UNKNOWN verdicts, the
        // assertion below would pass for the wrong reason.
        assertThat(verdictStates["UNKNOWN"]).describedAs("fixture must still plant UNKNOWN seats").isNotNull()

        val misleading = results.lastLoginMisleadingCount(tenantId, jobId)
        assertThat(misleading)
            .describedAs("claiming a rival is wrong about a seat we cannot judge is the same dishonesty in reverse")
            .isLessThan(verdictStates.values.sum())
        assertThat(misleading).isEqualTo(4)
    }

    @Test
    fun `a job that has not reached dormancy claims no divergence at all`() {
        val tenant = tenants.create("C-lastlogin-early", "lastlogin-early.test")
        val job = jobs.create(tenant.id, 90)

        assertThat(results.lastLoginMisleadingCount(tenant.id, job.id))
            .describedAs("no snapshot date means no verdicts to compare -- say nothing, not zero divergence")
            .isZero()
    }

    @Test
    fun `a ROSTER_READY job exposes committed spend before dormancy has run, and no savings`() {
        seedPrices()
        val tenant = tenants.create("C-roster-ready", "roster-ready.test")
        val job = jobs.create(tenant.id, FixtureDomain.THRESHOLD_DAYS)
        rosterStage.run(tenants.find(tenant.id)!!, job, FixtureDomain.client, FixtureDomain.TODAY)

        mockMvc.get("/api/v1/scans/${job.id}") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
            .andExpect {
                status { isOk() }
                jsonPath("$.status") { value("ROSTER_READY") }
                jsonPath("$.committedMonthly.minorUnits") { value(533_420) }
                jsonPath("$.snapshotDate") { doesNotExist() }
            }

        mockMvc.get("/api/v1/scans/${job.id}/savings") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
            .andExpect {
                status { isOk() }
                jsonPath("$.status") { value("ROSTER_READY") }
                jsonPath("$.realisableNow") { doesNotExist() }
                jsonPath("$.realisableAtRenewal") { doesNotExist() }
            }
    }

    @Test
    fun `the fixture domain's savings figure is served over HTTP as 916_90 EUR`() {
        val (tenantId, jobId) = runFixtureScan("savings")

        mockMvc.get("/api/v1/scans/$jobId/savings") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId) }
            .andExpect {
                status { isOk() }
                jsonPath("$.status") { value("COMPLETE") }
                jsonPath("$.realisableNow.minorUnits") { value(FixtureDomain.EXPECTED_REALISABLE_MINOR.toInt()) }
                jsonPath("$.realisableNow.currency") { value("EUR") }
                jsonPath("$.dormantSeatCount") { value(FixtureDomain.EXPECTED_DORMANT_SEATS) }
                jsonPath("$.degradedVerdictCount") { value(0) }
                jsonPath("$.byProvenance.LIST_PRICE_ESTIMATE.minorUnits") { value(FixtureDomain.EXPECTED_REALISABLE_MINOR.toInt()) }
            }
    }

    @Test
    fun `a PARTIAL job's savings response carries the degraded signal, not a confident COMPLETE figure`() {
        seedPrices()
        val tenant = tenants.create("C-partial", "partial.test")

        val fullParameters = ActivitySignalMapper().parameterNames()
        val usageByDate = FixtureDomain.sampleDates.associateWith { date ->
            FixtureDomain.client.getUserUsageReport(date, fullParameters).rows
        }
        val missingDate = FixtureDomain.SNAPSHOT_DATE.minusDays(60)
        val available = FixtureDomain.sampleDates.toSet() - missingDate
        val degraded = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = usageByDate, availableDates = available,
        )

        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, degraded, FixtureDomain.TODAY)
        assertThat(job.status).isEqualTo(ScanStatus.PARTIAL)

        mockMvc.get("/api/v1/scans/${job.id}/savings") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
            .andExpect {
                status { isOk() }
                jsonPath("$.status") { value("PARTIAL") }
            }
            .andReturn().let { result ->
                val body = objectMapper.readTree(result.response.contentAsString)
                assertThat(body["degradedVerdictCount"].asInt()).isGreaterThan(0)
                // A real figure is still present -- PARTIAL does not mean empty, it means the
                // client must render status/degradedVerdictCount alongside it.
                assertThat(body.has("realisableNow")).isTrue()
            }
    }

    @Test
    fun `a FAILED job's savings request returns the failure, not a zero-looking figure`() {
        seedPrices()
        val tenant = tenants.create("C-failed", "failed.test")
        val empty = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = emptyMap(),
        )
        val job = orchestrator.runNow(tenant.id, 90, empty, FixtureDomain.TODAY)
        assertThat(job.status).isEqualTo(ScanStatus.FAILED)

        val result = mockMvc.get("/api/v1/scans/${job.id}/savings") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
            .andExpect { status { isEqualTo(409) } }
            .andReturn()

        val body = objectMapper.readTree(result.response.contentAsString)
        assertThat(body["status"].asText()).isEqualTo("FAILED")
        assertThat(body["errorCode"].asText()).isEqualTo("NO_USAGE_DATA")
        // The response has no money field at all -- there is no way to mistake this for a
        // real, if unlucky, zero-euro answer.
        assertThat(body.has("realisableNow")).isFalse()
    }

    @Test
    fun `tenant B gets 404 for tenant A's savings`() {
        val (_, jobId) = runFixtureScan("savings-cross-a")
        val tenantB = tenants.create("C-savings-cross-b", "savings-cross-b.test")

        mockMvc.get("/api/v1/scans/$jobId/savings") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantB.id) }
            .andExpect { status { isNotFound() } }
    }

    @Test
    fun `the savings response carries when it was priced`() {
        val (tenantId, jobId) = runFixtureScan("priced-at")

        mockMvc.get("/api/v1/scans/$jobId/savings") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId) }
            .andExpect {
                status { isOk() }
                jsonPath("$.pricedAt") { exists() }
            }
    }

    @Test
    fun `a price override moves pricedAt forward`() {
        val (tenantId, jobId) = runFixtureScan("priced-at-override")

        val before = mockMvc.get("/api/v1/scans/$jobId/savings") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId) }
            .andExpect { status { isOk() } }.andReturn()
        val beforePricedAt = Instant.parse(objectMapper.readTree(before.response.contentAsString)["pricedAt"].asText())

        mockMvc.put("/api/v1/tenant/prices/1010020027") {
            sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId)
            contentType = MediaType.APPLICATION_JSON
            content = """{"monthlyPriceMinor":1000,"currency":"EUR"}"""
        }.andExpect { status { isNoContent() } }

        val after = mockMvc.get("/api/v1/scans/$jobId/savings") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId) }
            .andExpect { status { isOk() } }.andReturn()
        val afterPricedAt = Instant.parse(objectMapper.readTree(after.response.contentAsString)["pricedAt"].asText())

        assertThat(afterPricedAt).isAfter(beforePricedAt)
    }
}
