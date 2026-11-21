package com.licencereclaim.scan

import com.licencereclaim.agent.AgentTestBase
import com.licencereclaim.agent.RoutineKind
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.persistence.AdminLogPollRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import java.time.LocalDate
import java.time.ZoneId

/**
 * Ruling 850: `ADMIN_LOG_POLL_ENABLED` off (the default) is byte-identical: no daily read, no row, no routine offered, no new
 * key in any answer, even with a poll row and an alert routine left from a time it was on.
 */
class AdminLogPollFlagOffTest : AgentTestBase() {
    @Autowired lateinit var poller: AdminLogPoller
    @Autowired lateinit var polls: AdminLogPollRepository
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var routines: com.licencereclaim.persistence.AgentRoutineRepository

    @Test
    fun `off, nothing is read or written, nothing new is offered, and no answer has a new key`() {
        val (t, j) = runFixtureScan("poll-off")
        credentials.save(t, "admin@fixture.example", "refresh", OAuthScopes.SENSITIVE)
        val berlin = ZoneId.of("Europe/Berlin")
        val tomorrow = LocalDate.now(berlin).plusDays(1)
        assertThat(poller.runDue(tomorrow.atTime(9, 0).atZone(berlin).toInstant())).isEmpty()
        assertThat(polls.find(t)).isNull()

        // Left over from a time it was on: still nothing shows.
        assertThat(polls.claim(t, tomorrow, j, java.time.Instant.now())).isTrue()
        routines.set(t, RoutineKind.ADMIN_ALERT, true, "admin@fixture.example", null, java.time.Instant.now())

        val home = objectMapper.readTree(mockMvc.get("/api/v1/agent/home") { signedIn(t) }.andReturn().response.contentAsString)
        assertThat(home.has("dailyCheckLine")).isFalse()
        assertThat(objectMapper.readTree(mockMvc.get("/api/v1/scans/$j/admin-log") { signedIn(t) }.andReturn().response.contentAsString).has("sinceScan")).isFalse()
        assertThat(objectMapper.readTree(mockMvc.get("/api/v1/scans/$j/google-flagged") { signedIn(t) }.andReturn().response.contentAsString).has("sinceScan")).isFalse()
        val listed = objectMapper.readTree(mockMvc.get("/api/v1/agent/routines") { signedIn(t) }.andReturn().response.contentAsString).map { it["kind"].asText() }
        assertThat(listed).containsExactlyInAnyOrder("WEEKLY_BRIEFING", "RENEWAL_COUNTDOWN", "CHANGES")
        mockMvc.put("/api/v1/agent/routines/ADMIN_ALERT") { signedIn(t); contentType = MediaType.APPLICATION_JSON; content = """{"enabled":true}""" }
            .andExpect { status { isNotFound() } }
        assertThat(jdbc.sql("select count(*) from admin_log_event where tenant_id = ?").param(t).query(Int::class.java).single()).isZero()
        assertThat(jdbc.sql("select count(*) from agent_message where tenant_id = ? and routine_kind = 'ADMIN_ALERT'").param(t).query(Int::class.java).single()).isZero()
    }
}
