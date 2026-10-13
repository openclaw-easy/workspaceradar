package com.licencereclaim.api

import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.google.UsageAvailability
import com.licencereclaim.google.UsageReport
import com.licencereclaim.google.UsageReportRow
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.savings.PlanType
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/**
 * Shared role mailboxes on paid seats (feature 16), end to end: the fixture domain plus three
 * extra accounts -- info@ receiving mail and creating nothing (a shared inbox), sales@ that also
 * creates Drive files (someone works in it), mia@ a person, and office@ shaped like info@ but
 * holding no licence (nothing to save) -- scanned for real, then read.
 */
class SharedMailboxApiTest : ApiTestBase() {

    private val sku = "1010020027"
    private val extra = listOf(
        Triple("info", mapOf("gmail:num_emails_received" to "14", "drive:num_items_created" to "0", "chat:num_28day_messages_and_reactions_sent" to "0"), true),
        Triple("sales", mapOf("gmail:num_emails_received" to "9", "drive:num_items_created" to "2", "chat:num_28day_messages_and_reactions_sent" to "0"), true),
        Triple("mia", mapOf("gmail:num_emails_received" to "20", "drive:num_items_created" to "0", "chat:num_28day_messages_and_reactions_sent" to "0"), true),
        Triple("office", mapOf("gmail:num_emails_received" to "5", "drive:num_items_created" to "0", "chat:num_28day_messages_and_reactions_sent" to "0"), false),
    )

    private val client = object : GoogleWorkspaceClient by FixtureDomain.client {
        private val loggedIn = FixtureDomain.SNAPSHOT_DATE.minusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)

        override fun listUsers(): List<GoogleUser> = FixtureDomain.client.listUsers() + extra.map { (id, _, _) ->
            GoogleUser(id, "$id@fixture.example", suspended = false, archived = false, orgUnitPath = "/",
                creationTime = loggedIn.minusSeconds(86_400L * 400), lastLoginTime = loggedIn)
        }

        override fun listLicenceAssignments(): List<LicenceAssignment> =
            FixtureDomain.client.listLicenceAssignments() +
                extra.filter { it.third }.map { (id, _, _) -> LicenceAssignment("$id@fixture.example", "Google-Apps", sku, sku) }

        override fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport {
            val base = FixtureDomain.client.getUserUsageReport(date, parameters)
            if (!base.hasData) return base
            val rows = extra.map { (id, counts, _) ->
                UsageReportRow(id, counts + ("accounts:last_login_time" to loggedIn.toEpochMilli().toString()))
            }
            return base.copy(rows = base.rows + rows)
        }
    }

    private fun scan(tag: String, with: GoogleWorkspaceClient = client): Pair<UUID, UUID> {
        seedPrices()
        val tenant = tenants.create("C-mailbox-$tag", "mailbox-$tag.test")
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, with, FixtureDomain.TODAY)
        return tenant.id to job.id
    }

    /** [client], with Google flagging every usage report as only partly landed. */
    private val allPartial = object : GoogleWorkspaceClient by client {
        override fun usageAvailability(date: LocalDate, parameters: List<String>) =
            client.usageAvailability(date, parameters).let { if (it == UsageAvailability.NONE) it else UsageAvailability.PARTIAL }
        override fun getUserUsageReport(date: LocalDate, parameters: List<String>) =
            client.getUserUsageReport(date, parameters).copy(incomplete = true)
    }

    /** 2026-10-13: a zero on a partly landed report may be data not yet published, so it is not
     *  evidence that the inbox creates nothing. Activity it shows would still count. */
    @Test
    fun `on partly landed reports a role inbox is not suggested, because its zeros prove nothing`() {
        val (tenantId, jobId) = scan("partial", allPartial)
        assertThat(jobs.find(tenantId, jobId)!!.status).describedAs("guard").isEqualTo(ScanStatus.PARTIAL)

        val m = mailboxes(tenantId, jobId)
        assertThat(m["state"].asText()).isEqualTo("READY")
        assertThat(m["candidates"]).isEmpty()
    }

    private fun mailboxes(tenantId: UUID, jobId: UUID): JsonNode = objectMapper.readTree(
        mockMvc.get("/api/v1/scans/$jobId/shared-mailboxes") { signedIn(tenantId) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString,
    )

    @Test
    fun `an active role inbox that receives mail and creates nothing is the one candidate, priced at its licence`() {
        // office@ looks the same but holds no licence: there is nothing to save, so it is no candidate.
        val (tenantId, jobId) = scan("found")

        val m = mailboxes(tenantId, jobId)
        assertThat(m["state"].asText()).isEqualTo("READY")
        assertThat(m["candidates"].map { it["primaryEmail"].asText() }).containsExactly("info@fixture.example")
        // FixtureDomain prices 1010020027 at 13.80 EUR.
        assertThat(m["monthlyValue"]["minorUnits"].asLong()).isEqualTo(1380)
        assertThat(m["candidates"][0]["provenance"].asText()).isEqualTo("LIST_PRICE_ESTIMATE")
        assertThat(m["realisation"].asText()).isEqualTo("DEPENDS_ON_PLAN")
    }

    @Test
    fun `a declared price and plan apply at read time`() {
        val (tenantId, jobId) = scan("declared")
        mockMvc.put("/api/v1/tenant/prices/$sku") {
            signedIn(tenantId)
            contentType = MediaType.APPLICATION_JSON
            content = """{"monthlyPriceMinor":700,"currency":"EUR"}"""
        }.andExpect { status { isNoContent() } }
        tenants.updatePlan(tenantId, PlanType.FLEXIBLE, null)

        val m = mailboxes(tenantId, jobId)
        assertThat(m["monthlyValue"]["minorUnits"].asLong()).isEqualTo(700)
        assertThat(m["byProvenance"]["ADMIN_DECLARED"]["minorUnits"].asLong()).isEqualTo(700)
        assertThat(m["realisation"].asText()).isEqualTo("NOW")
    }

    @Test
    fun `needs a session and the tenant's own scan`() {
        val (_, jobId) = scan("auth")
        mockMvc.get("/api/v1/scans/$jobId/shared-mailboxes").andExpect { status { isUnauthorized() } }
        val other = tenants.create("C-mailbox-other", "mailbox-other.test")
        mockMvc.get("/api/v1/scans/$jobId/shared-mailboxes") { signedIn(other.id) }.andExpect { status { isNotFound() } }
    }
}
