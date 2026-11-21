package com.licencereclaim.scan

import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.google.AdminLogListing
import com.licencereclaim.google.AdminLogRead
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import java.util.UUID

/** Admin-log poll spec (2026-11-21) §4.1 to §4.3 through the HTTP layer, the flag on. */
class AdminLogPollApiTest : AdminLogPollTestBase() {
    private fun json(url: String, t: UUID) = objectMapper.readTree(mockMvc.get(url) { signedIn(t) }.andExpect { status { isOk() } }.andReturn().response.contentAsString)

    @Test
    fun `the latest scan's Security sections and Home show what the daily read found since it, until the next scan`() {
        val (t, j) = connectedScan("poll-api")
        val now = tomorrowAt(9)
        pollClients.listings[t] = AdminLogListing(
            listOf(
                event("ASSIGN_ROLE", now.minusSeconds(900), user = "bs-active-1@fixture.example"),
                event("SUSPEND_USER", now.minusSeconds(800), user = "nobody@fixture.example"),
                event("account_disabled_hijacked", now.minusSeconds(700), user = "bs-active-2@fixture.example", actor = "bs-active-2@fixture.example")
                    .copy(userEmail = "bs-active-2@fixture.example"),
            ),
            AdminLogEvents.NAMES.associateWith { if (it == "CHANGE_GMAIL_SETTING") AdminLogRead.UNREAD else AdminLogRead.READ },
        )
        assertThat(runPoll(now)[t]).isEqualTo(PollResult.STORED)

        val log = json("/api/v1/scans/$j/admin-log", t)
        val since = log["sinceScan"]
        assertThat(since["checkedTime"].asText()).isEqualTo("09:00")
        assertThat(since["unreadGroups"].map { it.asText() }).containsExactly("SETTINGS")
        val sentences = since["days"].flatMap { d -> d["rows"].map { it["sentence"].asText() } }
        assertThat(sentences).containsExactlyInAnyOrder(
            "an admin at fixture.example assigned bs-active-1@fixture.example an admin role",
            "an admin at fixture.example suspended an account Radar matches at the next scan",
        )
        assertThat(since["days"].flatMap { d -> d["rows"].map { it["evidenceUrl"] } }).allMatch { it.isNull }
        assertThat(log["days"].flatMap { d -> d["rows"].map { it["sentence"].asText() } }).describedAs("the scan's own list is unchanged").noneMatch { "bs-active-1" in it }

        val flagged = json("/api/v1/scans/$j/google-flagged", t)
        assertThat(flagged["sinceScan"]["rows"].map { it["sentence"].asText() }).containsExactly("Google disabled bs-active-2@fixture.example as hijacked")
        assertThat(flagged["sinceScan"]["incomplete"].asBoolean()).isFalse()

        val home = json("/api/v1/agent/home", t)
        assertThat(home["dailyCheckLine"].asText()).startsWith("Since the scan on ").contains(
            "Radar's daily check found in Google's admin log: 1 account given admin rights, 1 account suspended.",
            "Google flagged in its sign-in log: 1 account disabled as hijacked.",
            "Part of the log could not be read on the daily check.",
        ).doesNotContain("@")
        assertThat(home["dailyCheckAnchor"].asText()).isEqualTo("admin-changes")

        // A newer scan: the block and the line go; that scan reads everything itself.
        val next = orchestrator.runNow(t, com.licencereclaim.google.FixtureDomain.THRESHOLD_DAYS, com.licencereclaim.google.FixtureDomain.client, com.licencereclaim.google.FixtureDomain.TODAY)
        assertThat(json("/api/v1/scans/${next.id}/admin-log", t).has("sinceScan")).isFalse()
        assertThat(json("/api/v1/scans/$j/admin-log", t).has("sinceScan")).describedAs("an older scan's sections are its own").isFalse()
        assertThat(json("/api/v1/agent/home", t).has("dailyCheckLine")).isFalse()
        assertThat(json("/api/v1/agent/home", t).has("dailyCheckAnchor")).isFalse()
    }

    @Test
    fun `the same-day alert is offered, off by default, and switched on and off like the other routines`() {
        val (t, _) = connectedScan("poll-api-routine")
        val listed = json("/api/v1/agent/routines", t).map { it["kind"].asText() }
        assertThat(listed).contains("ADMIN_ALERT", "WEEKLY_BRIEFING")
        assertThat(json("/api/v1/agent/routines", t).single { it["kind"].asText() == "ADMIN_ALERT" }["enabled"].asBoolean()).isFalse()
        val on = mockMvc.put("/api/v1/agent/routines/ADMIN_ALERT") {
            signedIn(t); contentType = MediaType.APPLICATION_JSON; content = """{"enabled":true}"""
            sessionAttr(com.licencereclaim.auth.OAuthController.ADMIN_EMAIL_ATTRIBUTE, "admin@fixture.example")
        }.andExpect { status { isOk() } }.andReturn().response.contentAsString
        assertThat(objectMapper.readTree(on)["enabled"].asBoolean()).isTrue()
        assertThat(objectMapper.readTree(on)["nextRunAt"].isNull).describedAs("it follows the daily read, not the calendar").isTrue()
        assertThat(objectMapper.readTree(on)["recipient"].asText()).isEqualTo("admin@fixture.example")
    }

    @Test
    fun `I-7, the alert is not available, and cannot be switched on, where no daily read will run`() {
        val (off, _) = connectedScan("poll-api-rescans-off")
        tenants.setMonitoring(off, false)
        val (noScope, _) = connectedScan("poll-api-no-scope", com.licencereclaim.auth.OAuthScopes.SENSITIVE - com.licencereclaim.auth.OAuthScopes.AUDIT_READ)
        for ((t, reason) in listOf(off to "WEEKLY_RESCANS_OFF", noScope to "AUDIT_SCOPE_MISSING")) {
            val alert = json("/api/v1/agent/routines", t).single { it["kind"].asText() == "ADMIN_ALERT" }
            assertThat(alert["available"].asBoolean()).isFalse()
            assertThat(alert["unavailableReason"].asText()).isEqualTo(reason)
            val refused = mockMvc.put("/api/v1/agent/routines/ADMIN_ALERT") {
                signedIn(t); contentType = MediaType.APPLICATION_JSON; content = """{"enabled":true}"""
                sessionAttr(com.licencereclaim.auth.OAuthController.ADMIN_EMAIL_ATTRIBUTE, "admin@fixture.example")
            }.andExpect { status { isConflict() } }.andReturn().response.contentAsString
            assertThat(refused).contains(reason)
        }
    }
}
