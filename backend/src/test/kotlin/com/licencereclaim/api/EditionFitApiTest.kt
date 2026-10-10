package com.licencereclaim.api

import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.google.CustomerStorage
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.savings.PlanType
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * The edition check (feature 15), end to end: a scan records the domain's storage and Vault use,
 * and the endpoint joins them to the seats per edition and the prices at read time.
 */
class EditionFitApiTest : ApiTestBase() {

    private val standard = "1010020028"

    /** The fixture domain with every licence moved onto Business Standard, and the given facts. */
    private inner class StandardDomain(
        private val usedMb: Long?,
        private val vault: Boolean? = false,
        private val storageDays: Int = 0,
    ) : GoogleWorkspaceClient by FixtureDomain.client {
        val storageDates = mutableListOf<LocalDate>()
        override fun listLicenceAssignments(): List<LicenceAssignment> =
            FixtureDomain.client.listLicenceAssignments().map { it.copy(skuId = standard, skuName = "Google Workspace Business Standard") }
        override fun getCustomerStorage(date: LocalDate): CustomerStorage {
            storageDates += date
            // The first [storageDays] dates asked have no data yet, like a lagging customer report.
            return if (usedMb == null || storageDates.size <= storageDays) CustomerStorage(false, date, null, null, "NO_REPORT_DATA")
            else CustomerStorage(true, date, usedMb, null)
        }
        override fun hasVaultActivity(start: Instant, end: Instant): Boolean? = vault
    }

    private fun scan(tag: String, client: GoogleWorkspaceClient): Pair<UUID, UUID> {
        seedPrices()
        val tenant = tenants.create("C-edition-$tag", "edition-$tag.test")
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)
        return tenant.id to job.id
    }

    private fun declare(tenantId: UUID, sku: String, minor: Long) =
        mockMvc.put("/api/v1/tenant/prices/$sku") {
            signedIn(tenantId)
            contentType = MediaType.APPLICATION_JSON
            content = """{"monthlyPriceMinor":$minor,"currency":"EUR"}"""
        }.andExpect { status { isNoContent() } }

    private fun fit(tenantId: UUID, jobId: UUID): JsonNode = objectMapper.readTree(
        mockMvc.get("/api/v1/scans/$jobId/edition-fit") { signedIn(tenantId) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString,
    )

    @Test
    fun `a Standard domain using little storage is pointed at Starter, with the saving at the declared rates`() {
        val (tenantId, jobId) = scan("starter", StandardDomain(usedMb = 100L * 1024))
        declare(tenantId, standard, 1360)
        declare(tenantId, "1010020027", 680)
        tenants.updatePlan(tenantId, PlanType.ANNUAL_COMMITMENT, LocalDate.of(2027, 3, 31))

        val f = fit(tenantId, jobId)
        assertThat(f["state"].asText()).isEqualTo("RECOMMENDED")
        assertThat(f["current"].asText()).isEqualTo("STANDARD")
        assertThat(f["target"].asText()).isEqualTo("STARTER")
        val seats = f["seats"].asInt()
        assertThat(seats).isEqualTo(FixtureDomain.EXPECTED_TOTAL_SEATS)
        // Dormant seats and shared mailboxes are already in their own figures in full; the edition
        // saving is over the seats that remain, so the figures never count a seat twice.
        val counted = countedElsewhere(tenantId, jobId)
        assertThat(counted).isGreaterThanOrEqualTo(FixtureDomain.EXPECTED_DORMANT_SEATS)
        assertThat(f["monthlySaving"]["minorUnits"].asLong()).isEqualTo((seats - counted) * 680L)
        assertThat(f["keptSeats"].asInt()).isEqualTo(seats - counted)
        assertThat(f["provenance"].asText()).isEqualTo("ADMIN_DECLARED")
        assertThat(f["realisation"].asText()).isEqualTo("AT_RENEWAL")
        assertThat(f["renewalDate"].asText()).isEqualTo("2027-03-31")
        assertThat(f["caveats"].map { it.asText() }).contains("NO_MEET_RECORDING", "MEETINGS_OVER_100")
        assertThat(f["storageReportDate"].asText()).isEqualTo(FixtureDomain.SNAPSHOT_DATE.toString())
    }

    /** Seats the dormant figure and the shared-mailbox figure already count, from the scan itself. */
    private fun countedElsewhere(tenantId: UUID, jobId: UUID): Int {
        val dormant = results.verdicts(tenantId, jobId).filter { it.state == com.licencereclaim.dormancy.DormancyState.DORMANT }.map { it.seatId }
        val mailboxes = objectMapper.readTree(
            mockMvc.get("/api/v1/scans/$jobId/shared-mailboxes") { signedIn(tenantId) }.andReturn().response.contentAsString,
        )["candidates"].map { UUID.fromString(it["seatId"].asText()) }
        return (dormant + mailboxes).toSet().size
    }

    @Test
    fun `an older scan is judged on its own seat counts, not on a later scan's`() {
        val (tenantId, jobId) = scan("own-counts", StandardDomain(usedMb = 100L * 1024))
        val before = fit(tenantId, jobId)["seats"].asInt()
        // A later scan sees only half the licences; the first scan's storage was measured against its own seats.
        val half = object : GoogleWorkspaceClient by StandardDomain(usedMb = 100L * 1024) {
            override fun listLicenceAssignments(): List<LicenceAssignment> =
                FixtureDomain.client.listLicenceAssignments().map { it.copy(skuId = standard, skuName = "Google Workspace Business Standard") }
                    .let { it.take(it.size / 2) }
        }
        val tenant = tenants.find(tenantId)!!
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, half, FixtureDomain.TODAY)

        assertThat(fit(tenantId, jobId)["seats"].asInt()).isEqualTo(before).isEqualTo(FixtureDomain.EXPECTED_TOTAL_SEATS)
    }

    @Test
    fun `a lagging customer report is read up to two days earlier`() {
        val client = StandardDomain(usedMb = 100L * 1024, storageDays = 2)
        val (tenantId, jobId) = scan("lag", client)

        assertThat(client.storageDates).containsExactly(FixtureDomain.SNAPSHOT_DATE, FixtureDomain.SNAPSHOT_DATE.minusDays(1), FixtureDomain.SNAPSHOT_DATE.minusDays(2))
        assertThat(fit(tenantId, jobId)["storageReportDate"].asText()).isEqualTo(FixtureDomain.SNAPSHOT_DATE.minusDays(2).toString())
    }

    @Test
    fun `unknown storage is not judged, never a fit`() {
        val (tenantId, jobId) = scan("unknown", StandardDomain(usedMb = null))

        val f = fit(tenantId, jobId)
        assertThat(f["state"].asText()).isEqualTo("NOT_JUDGED")
        assertThat(f["reason"].asText()).isEqualTo("STORAGE_UNKNOWN")
        assertThat(f["monthlySaving"].isNull).isTrue()
    }

    @Test
    fun `the fixture domain's mixed editions are not judged`() {
        val (tenantId, jobId) = scan("mixed", object : GoogleWorkspaceClient by FixtureDomain.client {
            override fun getCustomerStorage(date: LocalDate) = CustomerStorage(true, date, 1024, null)
        })

        assertThat(fit(tenantId, jobId)["reason"].asText()).isEqualTo("MIXED_EDITIONS")
    }

    @Test
    fun `needs a session and the tenant's own scan`() {
        val (tenantId, jobId) = scan("auth", StandardDomain(usedMb = 1024))
        mockMvc.get("/api/v1/scans/$jobId/edition-fit").andExpect { status { isUnauthorized() } }
        val other = tenants.create("C-edition-other", "edition-other.test")
        mockMvc.get("/api/v1/scans/$jobId/edition-fit") { signedIn(other.id) }.andExpect { status { isNotFound() } }
        assertThat(tenantId).isNotNull()
    }
}
