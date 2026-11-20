package com.licencereclaim.api

import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.google.AdminLogEvent
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.google.AdminLogGroup
import com.licencereclaim.google.AdminLogListing
import com.licencereclaim.google.AdminLogRead
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.get
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** `GET /api/v1/scans/{id}/admin-log` and its evidence link (spec §2.3, ruling 218), tenant-scoped like every read. */
class AdminLogApiTest : ApiTestBase() {
    @Autowired private lateinit var evidence: EvidenceRepository

    private fun client(listing: AdminLogListing): GoogleWorkspaceClient = object : GoogleWorkspaceClient by FixtureDomain.client {
        override fun getAdminLogEvents(since: Map<AdminLogGroup, Instant>) = listing.copy(events = listing.events.filter { e -> since[e.group]?.let { !e.at.isBefore(it) } ?: false })
    }

    private fun scan(tag: String, listing: AdminLogListing): Pair<UUID, UUID> {
        seedPrices()
        val tenant = tenants.create("C-alapi-$tag", "alapi-$tag.test")
        return tenant.id to orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client(listing), FixtureDomain.TODAY).id
    }

    private fun get(tenantId: UUID, path: String, status: Int = 200): JsonNode? {
        val r = mockMvc.get(path) { signedIn(tenantId) }.andReturn().response
        assertThat(r.status).isEqualTo(status)
        return if (status == 200) objectMapper.readTree(r.contentAsString) else null
    }

    private fun event(name: String, daysAgo: Long, user: String?) = Instant.now().minus(Duration.ofDays(daysAgo)).let { at ->
        AdminLogEvent("$at|q-$name|$name|0", name, AdminLogEvents.group(name)!!, at, FixtureDomain.client.listUsers().first().primaryEmail, "USER", user, null, null)
    }

    @Test
    fun `the timeline names people, newest first, 30 days by default and each group's window when asked`() {
        val leaver = FixtureDomain.client.listUsers().first { it.primaryEmail.startsWith("bs-suspended-0@") }.primaryEmail
        val (t, j) = scan("ready", AdminLogListing.allRead(listOf(event("SUSPEND_USER", 40, leaver), event("TURN_OFF_2_STEP_VERIFICATION", 2, leaver))))

        val recent = get(t, "/api/v1/scans/$j/admin-log")!!
        assertThat(recent["state"].asText()).isEqualTo("READY")
        assertThat(recent["unreadGroups"].toList()).isEmpty()
        val rows = recent["days"].flatMap { it["rows"] }
        assertThat(rows.map { it["sentence"].asText() }).containsExactly("${FixtureDomain.client.listUsers().first().primaryEmail} turned off 2-step verification for $leaver")
        assertThat(rows.single()["evidenceUrl"]?.isNull ?: true).describedAs("a fake-driven scan records no per-name evidence").isTrue()

        val full = get(t, "/api/v1/scans/$j/admin-log?full=true")!!
        assertThat(full["days"].flatMap { it["rows"] }.map { it["eventNames"][0].asText() }).containsExactly("TURN_OFF_2_STEP_VERIFICATION", "SUSPEND_USER")
    }

    @Test
    fun `a partly read log names its groups, a refused one is unavailable, and another tenant gets nothing`() {
        val read = AdminLogEvents.NAMES.associateWith { AdminLogRead.READ } + ("CHANGE_APPLICATION_SETTING" to AdminLogRead.UNREAD)
        val (t, j) = scan("partial", AdminLogListing(emptyList(), read))
        assertThat(get(t, "/api/v1/scans/$j/admin-log")!!["unreadGroups"].map { it.asText() }).containsExactly("SETTINGS")

        val (t2, j2) = scan("refused", AdminLogListing.unavailable("PERMISSION_DENIED"))
        assertThat(get(t2, "/api/v1/scans/$j2/admin-log")!!["state"].asText()).isEqualTo("UNAVAILABLE")

        get(t2, "/api/v1/scans/$j/admin-log", status = 404)
        get(t, "/api/v1/scans/$j/admin-log/evidence/NOT_AN_EVENT", status = 404)
        assertThat(get(t, "/api/v1/scans/$j/admin-log/evidence/SUSPEND_USER")!!.toList()).isEmpty()
    }

    @Test
    fun `a row links its kept evidence, which only its own tenant can read`() {
        val leaver = FixtureDomain.client.listUsers().first { it.primaryEmail.startsWith("bs-suspended-0@") }.primaryEmail
        val (t, j) = scan("evidence", AdminLogListing.allRead(listOf(event("TURN_OFF_2_STEP_VERIFICATION", 2, leaver))))
        evidence.record(t, j, "reports", "activities.list admin TURN_OFF_2_STEP_VERIFICATION", """{"eventName":"TURN_OFF_2_STEP_VERIFICATION"}""", """{"items":[]}""", 200)

        val row = get(t, "/api/v1/scans/$j/admin-log")!!["days"].flatMap { it["rows"] }.single()
        assertThat(row["evidenceUrl"].asText()).isEqualTo("/api/v1/scans/$j/admin-log/evidence/TURN_OFF_2_STEP_VERIFICATION")
        val kept = get(t, row["evidenceUrl"].asText())!!.single()
        assertThat(kept["httpStatus"].asInt()).isEqualTo(200)
        assertThat(kept["requestParams"]["eventName"].asText()).isEqualTo("TURN_OFF_2_STEP_VERIFICATION")
        assertThat(kept["responseBody"]["items"].isArray).isTrue()

        // Another tenant, signed in, asking for this tenant's scan by its id: nothing, on either endpoint.
        val (other, otherJob) = scan("evidence-other", AdminLogListing.allRead(emptyList()))
        get(other, "/api/v1/scans/$j/admin-log", status = 404)
        get(other, "/api/v1/scans/$j/admin-log?full=true", status = 404)
        get(other, "/api/v1/scans/$j/admin-log/evidence/TURN_OFF_2_STEP_VERIFICATION", status = 404)
        assertThat(get(other, "/api/v1/scans/$otherJob/admin-log/evidence/TURN_OFF_2_STEP_VERIFICATION")!!.toList()).isEmpty()
        assertThat(get(other, "/api/v1/scans/$otherJob/admin-log")!!["days"].toList()).isEmpty()

        assertThat(mockMvc.get("/api/v1/scans/$j/admin-log").andReturn().response.status).isEqualTo(401)
        assertThat(mockMvc.get("/api/v1/scans/$j/admin-log/evidence/TURN_OFF_2_STEP_VERIFICATION").andReturn().response.status).isEqualTo(401)
    }
}
