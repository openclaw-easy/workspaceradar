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
import com.licencereclaim.signedIn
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

/** `GET /api/v1/session`, and how every endpoint treats a session whose tenant no longer exists. Shared setup and helpers: [ApiTestBase]. */
class SessionApiTest : ApiTestBase() {

    @Test
    fun `session reports the current admin, tenant and plan`() {
        val tenant = tenants.create("C-session", "session.test")
        jdbc.sql(
            """insert into oauth_credential (tenant_id, admin_email, refresh_token_encrypted, granted_scopes)
               values (?, 'admin@session.test', ?, ARRAY['scope']::text[])""",
        ).params(tenant.id, ByteArray(16)).update()

        mockMvc.get("/api/v1/session") { signedIn(tenant.id) }
            .andExpect {
                status { isOk() }
                jsonPath("$.tenantId") { value(tenant.id.toString()) }
                jsonPath("$.adminEmail") { value("admin@session.test") }
                jsonPath("$.primaryDomain") { value("session.test") }
                jsonPath("$.currency") { value("EUR") }
                jsonPath("$.planType") { value("UNKNOWN") }
                // The agent is off unless the deployment turns it on.
                jsonPath("$.agentEnabled") { value(false) }
                jsonPath("$.agentName") { value(null) }
                // Settings audit spec §5: off unless the deployment turns it on or previews it for this customer.
                jsonPath("$.securityReadsEnabled") { value(false) }
            }
    }

    /** Retention (docs/decisions/2026-09-27-scan-history-retention.md): the idle clock that pauses
     *  monitoring and later disconnects an abandoned domain counts from here. Every app load and
     *  every sign-in lands on this endpoint. */
    @Test
    fun `opening the app records that an admin was here`() {
        val tenant = tenants.create("C-session-seen", "session-seen.test")
        val longAgo = Instant.now().minus(java.time.Duration.ofDays(100))
        tenants.backdateAdminSeen(tenant.id, longAgo)

        mockMvc.get("/api/v1/session") { signedIn(tenant.id) }
            .andExpect { status { isOk() } }

        assertThat(tenants.find(tenant.id)!!.lastAdminSeenAt).isAfter(Instant.now().minusSeconds(60))
    }

    /** B14: signing out used to mean deleting every row we hold (DELETE /tenant). */
    @Test
    fun `logout ends the session and keeps the tenant's data`() {
        val tenant = tenants.create("C-logout", "logout.test")
        val session = org.springframework.mock.web.MockHttpSession().apply {
            setAttribute(OAuthController.TENANT_ATTRIBUTE, tenant.id)
        }

        mockMvc.post("/api/v1/session/logout") { this.session = session }.andExpect { status { isNoContent() } }

        assertThat(storedSessions()).isZero() // ended in the store, not just on the mock
        assertThat(tenants.find(tenant.id)).isNotNull()
    }

    @Test
    fun `logout without a session is still a 204 -- a second click is not an error`() {
        mockMvc.post("/api/v1/session/logout").andExpect { status { isNoContent() } }
    }

    @Test
    fun `the session names the admin who signed in, not whoever consented last`() {
        val tenant = tenants.create("C-session-who", "session-who.test")
        jdbc.sql(
            """insert into oauth_credential (tenant_id, admin_email, refresh_token_encrypted, granted_scopes)
               values (?, 'last-consenter@session-who.test', ?, ARRAY['scope']::text[])""",
        ).params(tenant.id, ByteArray(16)).update()

        mockMvc.get("/api/v1/session") {
            signedIn(tenant.id)
            sessionAttr(OAuthController.ADMIN_EMAIL_ATTRIBUTE, "signed-in@session-who.test")
        }.andExpect { jsonPath("$.adminEmail") { value("signed-in@session-who.test") } }
    }

    @Test
    fun `session is 401 with no authenticated tenant`() {
        mockMvc.get("/api/v1/session").andExpect { status { isUnauthorized() } }
    }

    /**
     * Fix round 2, finding 4: before this fix, a session whose tenant no longer exists in the
     * database got 401 from `/session` but 404 from every one of these three -- the identical
     * condition, reported two different ways. All four now agree: 401, the honest "your session
     * is stale" answer, never 404 (which would at least suggest the resource might exist under
     * a valid session).
     *
     * Task 18 tidy-up: `evidenceForSeat` was the one holdout still returning 404 for a stale
     * session -- see [SeatController.evidenceForSeat], now brought in line with the other
     * three by checking `tenants.find` before `seats.find`.
     */
    @Test
    fun `a stale session -- tenant no longer exists -- gets 401 consistently across scan, savings, seat-list and evidence reads`() {
        val ghostTenantId = UUID.randomUUID()
        val randomJobId = UUID.randomUUID()
        val randomSeatId = UUID.randomUUID()

        mockMvc.get("/api/v1/scans/$randomJobId") { signedIn(ghostTenantId) }
            .andExpect { status { isUnauthorized() } }
        mockMvc.get("/api/v1/scans/$randomJobId/savings") { signedIn(ghostTenantId) }
            .andExpect { status { isUnauthorized() } }
        mockMvc.get("/api/v1/scans/$randomJobId/seats") { signedIn(ghostTenantId) }
            .andExpect { status { isUnauthorized() } }
        mockMvc.get("/api/v1/seats/$randomSeatId/evidence") { signedIn(ghostTenantId) }
            .andExpect { status { isUnauthorized() } }
        mockMvc.get("/api/v1/seats/$randomSeatId/signals") { signedIn(ghostTenantId) }
            .andExpect { status { isUnauthorized() } }
    }

    // ---- session lifetime and creation ----

    @Test
    fun `a session older than its maximum age is ended and answers 401, however active`() {
        val tenant = tenants.create("C-session-old", "session-old.test")
        val old = org.springframework.mock.web.MockHttpSession().apply {
            com.licencereclaim.signedInAttributes(tenant.id, Instant.now().minus(MAX_SESSION_AGE).minusSeconds(60))
                .forEach(::setAttribute)
        }

        mockMvc.get("/api/v1/session") { session = old }.andExpect { status { isUnauthorized() } }

        assertThat(storedSessions()).isZero() // ended in the store, not just on the mock
    }

    @Test
    fun `a session just inside its maximum age still works`() {
        val tenant = tenants.create("C-session-young", "session-young.test")
        mockMvc.get("/api/v1/session") {
            signedIn(tenant.id, at = Instant.now().minus(MAX_SESSION_AGE).plusSeconds(60))
        }.andExpect { status { isOk() } }
    }

    /** Only the OAuth callback authenticates a session, and it always records when. */
    @Test
    fun `a tenant attribute without a sign-in time does not authenticate`() {
        val tenant = tenants.create("C-session-no-time", "session-no-time.test")
        mockMvc.get("/api/v1/session") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
            .andExpect { status { isUnauthorized() } }
    }

    /** An anonymous API request used to allocate a server-side session for nothing. */
    @Test
    fun `an anonymous API request never creates a session`() {
        val tenant = tenants.create("C-session-anon", "session-anon.test")
        listOf(
            mockMvc.get("/api/v1/session"),
            mockMvc.get("/api/v1/history"),
            mockMvc.get("/api/v1/scans/${UUID.randomUUID()}/seats?page=3"),
            mockMvc.post("/api/v1/scans"),
        ).forEach { action ->
            val result = action.andExpect { status { isUnauthorized() } }.andReturn()
            assertThat(result.request.getSession(false)).isNull()
        }
        assertThat(tenants.find(tenant.id)).isNotNull()
    }

    private fun storedSessions(): Int = jdbc.sql("select count(*) from spring_session").query(Int::class.java).single()
}
