package com.licencereclaim.api

import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.google.AdminLogEvent
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.google.AdminLogGroup
import com.licencereclaim.google.AdminLogListing
import com.licencereclaim.google.AdminLogRead
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** `GET /api/v1/scans/{id}/google-flagged` (spec 2026-11-20 §4.3): Google's warnings, apart from the admin changes. */
class GoogleFlaggedApiTest : ApiTestBase() {

    private fun client(listing: AdminLogListing): GoogleWorkspaceClient = object : GoogleWorkspaceClient by FixtureDomain.client {
        override fun getAdminLogEvents(since: Map<AdminLogGroup, Instant>) = listing.copy(events = listing.events.filter { e -> since[e.group]?.let { !e.at.isBefore(it) } ?: false })
    }

    private fun scan(tag: String, listing: AdminLogListing): Pair<UUID, UUID> {
        seedPrices()
        val tenant = tenants.create("C-gf-$tag", "gf-$tag.test")
        return tenant.id to orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client(listing), FixtureDomain.TODAY).id
    }

    private fun get(tenantId: UUID?, path: String, status: Int = 200): JsonNode? {
        val r = mockMvc.get(path) { if (tenantId != null) signedIn(tenantId) }.andReturn().response
        assertThat(r.status).isEqualTo(status)
        return if (status == 200) objectMapper.readTree(r.contentAsString) else null
    }

    private fun warning(name: String, daysAgo: Long, user: String?, actor: String? = null) = Instant.now().minus(Duration.ofDays(daysAgo)).let { at ->
        AdminLogEvent("$at|q-$name|$name|0", name, AdminLogEvents.group(name)!!, at, actor, null, user, null, null)
    }

    private val bob get() = FixtureDomain.client.listUsers().first { it.primaryEmail.startsWith("bs-active-0@") }.primaryEmail

    @Test
    fun `the warnings name the account, newest first, 30 days by default and six months when asked, never in the admin timeline`() {
        val (t, j) = scan("ready", AdminLogListing.allRead(listOf(
            warning("suspicious_login", 2, bob), warning("account_disabled_password_leak", 60, bob), warning("gov_attack_warning", 3, bob, actor = bob),
        )))

        val recent = get(t, "/api/v1/scans/$j/google-flagged")!!
        assertThat(recent["state"].asText()).isEqualTo("READY")
        assertThat(recent["months"].asInt()).isEqualTo(1)
        assertThat(recent["incomplete"].asBoolean()).isFalse()
        assertThat(recent["rows"].map { it["sentence"].asText() }).containsExactly(
            "Google flagged a suspicious sign-in to $bob",
            "Google warned that $bob might have been targeted by a government-backed attack",
        )
        assertThat(recent["rows"][0]["eventName"].asText()).isEqualTo("suspicious_login")
        assertThat(recent["rows"][0]["seatId"].isNull).isFalse()

        val six = get(t, "/api/v1/scans/$j/google-flagged?months=6")!!
        assertThat(six["rows"].map { it["eventName"].asText() }).containsExactly("suspicious_login", "gov_attack_warning", "account_disabled_password_leak")
        assertThat(six["rows"][2]["sentence"].asText()).isEqualTo("Google disabled $bob after a password leak")

        val admin = get(t, "/api/v1/scans/$j/admin-log?full=true")!!
        assertThat(admin["days"].flatMap { it["rows"] }).describedAs("a warning is never an admin change").isEmpty()
    }

    @Test
    fun `an unmatched warning keeps its own-domain address, an unread sign-in log is unavailable, and every guard holds`() {
        val (t, j) = scan("unmatched", AdminLogListing.allRead(listOf(warning("account_disabled_hijacked", 1, "former@fixture.example"))))
        assertThat(get(t, "/api/v1/scans/$j/google-flagged")!!["rows"].single()["sentence"].asText()).isEqualTo("Google disabled former@fixture.example as hijacked")

        val loginUnread = AdminLogEvents.NAMES.associateWith { if (it in AdminLogEvents.LOGIN_NAMES) AdminLogRead.UNREAD else AdminLogRead.READ }
        val (t2, j2) = scan("unread", AdminLogListing(emptyList(), loginUnread))
        assertThat(get(t2, "/api/v1/scans/$j2/google-flagged")!!["state"].asText()).describedAs("never \"no warnings\"").isEqualTo("UNAVAILABLE")
        assertThat(get(t2, "/api/v1/scans/$j2/admin-log")!!["state"].asText()).describedAs("the admin log is unaffected").isEqualTo("READY")

        val partly = AdminLogEvents.NAMES.associateWith { if (it == "gov_attack_warning") AdminLogRead.UNREAD else AdminLogRead.READ }
        val (t3, j3) = scan("partly", AdminLogListing(emptyList(), partly))
        val p = get(t3, "/api/v1/scans/$j3/google-flagged")!!
        assertThat(p["state"].asText()).isEqualTo("READY")
        assertThat(p["incomplete"].asBoolean()).isTrue()

        get(null, "/api/v1/scans/$j/google-flagged", status = 401)
        get(t2, "/api/v1/scans/$j/google-flagged", status = 404)
        get(t, "/api/v1/scans/$j/google-flagged?months=7", status = 400)
        get(t, "/api/v1/scans/$j/google-flagged?months=0", status = 400)
        val running = jobs.create(t, FixtureDomain.THRESHOLD_DAYS)
        assertThat(get(t, "/api/v1/scans/${running.id}/google-flagged")!!["state"].asText()).isEqualTo("PENDING")
    }
}
