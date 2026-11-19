package com.licencereclaim.api

import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.agent.AgentTestBase
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.google.AdminLogEvent
import com.licencereclaim.google.AdminLogGroup
import com.licencereclaim.google.AdminLogListing
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get
import java.time.Duration
import java.time.Instant

/** Spec §3.1 as corrected (ruling 219): the leavers on the seat page, the one-line summary on their proposals. */
class LeaverApiTest : AgentTestBase() {
    @org.springframework.beans.factory.annotation.Autowired lateinit var proposals: com.licencereclaim.persistence.ProposalRepository
    private fun json(tenantId: java.util.UUID, path: String): JsonNode =
        objectMapper.readTree(mockMvc.get(path) { signedIn(tenantId) }.andExpect { status { isOk() } }.andReturn().response.contentAsString)

    @Test
    fun `a suspended, still licensed seat is a leaver with what the log shows, and its release says how many steps`() {
        seedPrices()
        val tenant = tenants.create("C-leaver-api", "leaver-api.test")
        val leaver = FixtureDomain.client.listUsers().first { it.primaryEmail.startsWith("bs-suspended-0@") }.primaryEmail
        val at = Instant.now().minus(Duration.ofDays(30))
        val suspend = AdminLogEvent("$at|q|SUSPEND_USER|0", "SUSPEND_USER", AdminLogGroup.ACCOUNTS, at, FixtureDomain.client.listUsers().first().primaryEmail, "USER", leaver, null, null)
        val client = object : GoogleWorkspaceClient by FixtureDomain.client {
            override fun getAdminLogEvents(since: Map<AdminLogGroup, Instant>) = AdminLogListing.allRead(listOf(suspend))
        }
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)

        val page = json(tenant.id, "/api/v1/scans/${job.id}/seats?size=1")
        val leavers = page["leavers"].toList()
        assertThat(leavers.map { it["email"].asText() }).hasSize(5).contains(leaver)
        val entry = leavers.single { it["email"].asText() == leaver }
        assertThat(entry["kind"].asText()).isEqualTo("SUSPENDED")
        assertThat(entry["steps"].single { it["step"].asText() == "SUSPENDED" }["status"].asText()).isEqualTo("SEEN")
        assertThat(entry["summary"]["seen"].asInt()).isEqualTo(1)
        assertThat(entry["summary"]["total"].asInt()).isEqualTo(4)

        fun releaseOf(prefix: String) = proposals.openForSeat(tenant.id, seatIdByEmailPrefix(tenant.id, prefix)).first { it.kind == ProposalKind.RELEASE_LICENCE }.id
        val release = json(tenant.id, "/api/v1/agent/proposals/${releaseOf("bs-suspended-0@")}")
        assertThat(release["leaver"]["seen"].asInt()).isEqualTo(1)
        assertThat(release["leaver"]["total"].asInt()).isEqualTo(4)
        assertThat(json(tenant.id, "/api/v1/agent/proposals/${releaseOf("bs-dormant-0@")}")["leaver"]?.isNull ?: true).isTrue()
    }

    @Test
    fun `an account deleted since the last scan is a leaver with its deletion and restore window, and its review carries the summary`() {
        seedPrices()
        val tenant = tenants.create("C-leaver-gone", "leaver-gone.test")
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        val gone = FixtureDomain.client.listUsers().first { it.primaryEmail.startsWith("bs-dormant-0@") }.primaryEmail
        val at = Instant.now().minus(Duration.ofDays(2))
        val delete = AdminLogEvent("$at|q|DELETE_USER|0", "DELETE_USER", AdminLogGroup.ACCOUNTS, at, FixtureDomain.client.listUsers().first().primaryEmail, "USER", gone, null, null)
        val client = object : GoogleWorkspaceClient by FixtureDomain.clientWithout("bs-dormant-0") {
            override fun getAdminLogEvents(since: Map<AdminLogGroup, Instant>) = AdminLogListing.allRead(listOf(delete))
        }
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)

        val leavers = json(tenant.id, "/api/v1/scans/${job.id}/seats?size=1")["leavers"].toList()
        assertThat(leavers).describedAs("the five suspended seats and the one gone").hasSize(6)
        val entry = leavers.single { it["email"].asText() == gone }
        assertThat(entry["kind"].asText()).isEqualTo("GONE")
        val steps = entry["steps"].associateBy { it["step"].asText() }
        assertThat(steps["DELETED"]!!["status"].asText()).isEqualTo("SEEN")
        assertThat(steps["RESTORE_WINDOW"]!!["lines"].map { it.asText() }).contains("Google lets you restore a deleted user for 20 days.")
        assertThat(steps).doesNotContainKeys("SUSPENDED", "STORAGE")
        assertThat(steps["NOT_VISIBLE"]!!["links"].single()["url"].asText()).isEqualTo("https://admin.google.com/ac/users")

        val review = proposals.openForSeat(tenant.id, seatIdByEmailPrefix(tenant.id, "bs-dormant-0@")).single { it.kind == ProposalKind.REVIEW }
        val dto = json(tenant.id, "/api/v1/agent/proposals/${review.id}")
        assertThat(dto["leaver"]["seen"].asInt()).isEqualTo(1)
        assertThat(dto["leaver"]["total"].asInt()).isEqualTo(4)
        assertThat(dto["leaver"]["logRead"].asBoolean()).isTrue()
    }
}
