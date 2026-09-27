package com.licencereclaim.api

import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.google.RetryableGoogleException
import com.licencereclaim.google.UsageReport
import com.licencereclaim.persistence.ScanStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * `GET /api/v1/history` and `PUT /api/v1/tenant/monitoring` (docs/FEATURES.md, Batch 4 feature
 * 2), end to end against real scans of the fixture domain.
 */
class HistoryApiTest : ApiTestBase() {

    /** The fixture domain after an admin removed the licences from two dormant Standard seats
     *  (fixture price 13.80 EUR each). They stay in the directory; only the licence is gone. */
    private val afterTwoReleased = object : GoogleWorkspaceClient by FixtureDomain.client {
        override fun listLicenceAssignments(): List<LicenceAssignment> =
            FixtureDomain.client.listLicenceAssignments().filterNot { it.userId.substringBefore("@") in setOf("bs-dormant-0", "bs-dormant-1") }
    }

    /** Every sampled usage report fails, so the scan FAILS as NO_USAGE_DATA -- after the roster
     *  already read a licence list with those two seats missing. */
    private val failingAfterRelease = object : GoogleWorkspaceClient by afterTwoReleased {
        override fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport =
            // The snapshot probe is hasUsageData, which still delegates, so the date resolves.
            throw RetryableGoogleException("simulated 5xx burst for $date")
    }

    private fun history(tenantId: UUID): JsonNode = objectMapper.readTree(
        mockMvc.get("/api/v1/history") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString,
    )

    private fun scan(tenantId: UUID, client: GoogleWorkspaceClient) =
        orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)

    @Test
    fun `a licence taken off a dormant seat between two complete scans is released, with its value`() {
        seedPrices()
        val tenant = tenants.create("C-hist-release", "hist-release.test")
        val first = scan(tenant.id, FixtureDomain.client)
        val second = scan(tenant.id, afterTwoReleased)
        assertThat(first.status).isEqualTo(ScanStatus.COMPLETE)
        assertThat(second.status).isEqualTo(ScanStatus.COMPLETE)

        val body = history(tenant.id)
        assertThat(body["completedScanCount"].asInt()).isEqualTo(2)

        val released = body["released"]
        assertThat(released["count"].asInt()).isEqualTo(2)
        assertThat(released["monthlyValue"]["minorUnits"].asLong()).isEqualTo(2 * 1380)
        assertThat(released["monthlyValue"]["currency"].asText()).isEqualTo("EUR")
        assertThat(released["unpricedCount"].asInt()).isZero()
        // B5: the total is broken down by where each price came from, as savings are (Rule 3).
        assertThat(released["byProvenance"]["LIST_PRICE_ESTIMATE"]["minorUnits"].asLong()).isEqualTo(2 * 1380)
        assertThat(released["byProvenance"].has("ADMIN_DECLARED")).isFalse()
        assertThat(Instant.parse(released["since"].asText())).isEqualTo(first.startedAt)
        assertThat(released["items"].map { it["primaryEmail"].asText() })
            .containsExactlyInAnyOrder("bs-dormant-0@fixture.example", "bs-dormant-1@fixture.example")
        released["items"].forEach {
            assertThat(it["provenance"].asText()).isEqualTo("LIST_PRICE_ESTIMATE")
            assertThat(Instant.parse(it["releasedBy"].asText())).isEqualTo(second.startedAt)
        }

        val change = body["latestChange"]
        assertThat(change["fromJobId"].asText()).isEqualTo(first.id.toString())
        assertThat(change["toJobId"].asText()).isEqualTo(second.id.toString())
        assertThat(change["released"]).hasSize(2)
        assertThat(change["thresholdChanged"].asBoolean()).isFalse()
        // Same domain, same day: nobody's activity moved.
        assertThat(change["becameDormant"]).isEmpty()
        assertThat(change["returnedToActivity"]).isEmpty()
    }

    @Test
    fun `a failed scan never produces a change, even when its roster already saw the licences go`() {
        seedPrices()
        val tenant = tenants.create("C-hist-failed", "hist-failed.test")
        scan(tenant.id, FixtureDomain.client)
        val failed = scan(tenant.id, failingAfterRelease)
        // Guard the guard: the second scan really failed, and really got as far as the roster.
        assertThat(failed.status).isEqualTo(ScanStatus.FAILED)

        val body = history(tenant.id)
        assertThat(body["completedScanCount"].asInt()).isEqualTo(1)
        assertThat(body["latestChange"].isNull).isTrue()
        assertThat(body["released"]["count"].asInt()).isZero()
        assertThat(body["released"]["monthlyValue"].isNull).describedAs("no figure, not zero").isTrue()
        // The failure is still listed, honestly, in the scan history.
        assertThat(body["scans"].map { it["status"].asText() }).containsExactly("FAILED", "COMPLETE")
    }

    @Test
    fun `a complete scan after a failed one is compared with the last complete scan, not the failure`() {
        seedPrices()
        val tenant = tenants.create("C-hist-skip", "hist-skip.test")
        val first = scan(tenant.id, FixtureDomain.client)
        scan(tenant.id, failingAfterRelease)
        val third = scan(tenant.id, afterTwoReleased)

        val body = history(tenant.id)
        assertThat(body["latestChange"]["fromJobId"].asText()).isEqualTo(first.id.toString())
        assertThat(body["latestChange"]["toJobId"].asText()).isEqualTo(third.id.toString())
        assertThat(body["released"]["count"].asInt()).isEqualTo(2)
    }

    @Test
    fun `the latest change is between the two newest scans, while releases accumulate from the first`() {
        seedPrices()
        val tenant = tenants.create("C-hist-three", "hist-three.test")
        scan(tenant.id, FixtureDomain.client)
        val second = scan(tenant.id, afterTwoReleased)
        val third = scan(tenant.id, afterTwoReleased)

        val body = history(tenant.id)
        assertThat(body["completedScanCount"].asInt()).isEqualTo(3)
        assertThat(body["latestChange"]["fromJobId"].asText()).isEqualTo(second.id.toString())
        assertThat(body["latestChange"]["toJobId"].asText()).isEqualTo(third.id.toString())
        // Nothing changed between the last two scans...
        assertThat(body["latestChange"]["released"]).isEmpty()
        // ...but the two releases before them still count, once each.
        assertThat(body["released"]["count"].asInt()).isEqualTo(2)
    }

    @Test
    fun `with one scan there is no change set and nothing released yet`() {
        val (tenantId, jobId) = runFixtureScan("hist-single")
        val body = history(tenantId)
        assertThat(body["completedScanCount"].asInt()).isEqualTo(1)
        assertThat(body["latestChange"].isNull).isTrue()
        assertThat(body["released"]["count"].asInt()).isZero()
        assertThat(body["scans"].single()["jobId"].asText()).isEqualTo(jobId.toString())
        assertThat(body["scans"].single()["trigger"].asText()).isEqualTo("MANUAL")
        assertThat(body["neverUsedLicenceCount"].asInt()).isZero()
    }

    @Test
    fun `monitoring is on by default, names the next rescan, and the admin can turn it off`() {
        val (tenantId, jobId) = runFixtureScan("hist-toggle")
        val started = jobs.find(tenantId, jobId)!!.startedAt!!

        val on = history(tenantId)
        assertThat(on["monitoringEnabled"].asBoolean()).isTrue()
        assertThat(on["intervalDays"].asLong()).isEqualTo(7)
        assertThat(Instant.parse(on["nextScanDueAfter"].asText())).isEqualTo(started.plus(Duration.ofDays(7)))

        mockMvc.put("/api/v1/tenant/monitoring") {
            sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId)
            contentType = MediaType.APPLICATION_JSON
            content = """{"enabled": false}"""
        }.andExpect { status { isNoContent() } }

        val off = history(tenantId)
        assertThat(off["monitoringEnabled"].asBoolean()).isFalse()
        assertThat(off["nextScanDueAfter"].isNull).isTrue()
        assertThat(tenants.find(tenantId)!!.monitoringEnabled).isFalse()
    }

    @Test
    fun `history is tenant-scoped, and both endpoints need a session`() {
        seedPrices()
        val tenant = tenants.create("C-hist-a", "hist-a.test")
        scan(tenant.id, FixtureDomain.client)
        scan(tenant.id, afterTwoReleased)
        val other = tenants.create("C-hist-b", "hist-b.test")

        val body = history(other.id)
        assertThat(body["scans"]).isEmpty()
        assertThat(body["released"]["count"].asInt()).isZero()

        mockMvc.get("/api/v1/history").andExpect { status { isUnauthorized() } }
        mockMvc.put("/api/v1/tenant/monitoring") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"enabled": false}"""
        }.andExpect { status { isUnauthorized() } }
        assertThat(tenants.find(tenant.id)!!.monitoringEnabled).isTrue()
    }
}
