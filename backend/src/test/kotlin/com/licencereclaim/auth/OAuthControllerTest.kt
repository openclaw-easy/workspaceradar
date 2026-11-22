package com.licencereclaim.auth

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.licencereclaim.analytics.FunnelEvent
import com.licencereclaim.analytics.TrafficSource
import com.licencereclaim.google.NotSuperAdminException
import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.web.ServerProperties
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockHttpSession
import java.time.Duration
import java.util.UUID

/**
 * [OAuthController] wired against mocked collaborators -- no Spring context, no database.
 * The state check is the whole point of several of these tests: a callback the session did
 * not itself originate must never reach [GoogleOAuthService.exchange], because exchanging a
 * code is not something that can be safely retried against Google.
 */
class OAuthControllerTest {

    private val oauth: GoogleOAuthService = mock()
    private val provisioner: TenantProvisioner = mock()
    private val controller = OAuthController(oauth, provisioner)

    private fun requestWithSession(session: MockHttpSession) = MockHttpServletRequest().apply { setSession(session) }

    private fun fullyGrantedToken(
        googleCustomerId: String = "C01234567",
        primaryDomain: String = "example.com",
    ) = TokenResponse(
        accessToken = "ya29.token",
        refreshToken = "1//refresh",
        googleCustomerId = googleCustomerId,
        adminEmail = "admin@example.com",
        primaryDomain = primaryDomain,
        grantedScopes = GoogleOAuthService.SCOPES,
    )

    private fun tenantFor(token: TokenResponse, id: UUID) = Tenant(
        id = id,
        googleCustomerId = token.googleCustomerId,
        primaryDomain = token.primaryDomain,
        currency = Currency.EUR,
        planType = PlanType.UNKNOWN,
        renewalDate = null,
    )

    private fun pending(session: jakarta.servlet.http.HttpSession) =
        session.getAttribute(OAuthController.PENDING_CONNECTS_ATTRIBUTE) as PendingConnects?

    /** A session as [OAuthController.authorize] leaves it: a state and its PKCE verifier. */
    private fun pendingSession() = MockHttpSession().apply {
        setAttribute(OAuthController.PENDING_CONNECTS_ATTRIBUTE, PendingConnects().apply { add("the-real-state", "the-verifier", java.time.Instant.now()) })
    }

    private fun marks(vararg m: OAuthController.GrantMark) =
        OAuthController.GrantMarks().apply { m.forEach { put(it.state, it) } }

    private fun grantMarks(session: jakarta.servlet.http.HttpSession) =
        session.getAttribute(OAuthController.GRANT_MARKS_ATTRIBUTE) as OAuthController.GrantMarks?

    private fun signedInSession(tenantId: UUID) = MockHttpSession().apply {
        setAttribute(OAuthController.TENANT_ATTRIBUTE, tenantId)
        setAttribute(OAuthController.SIGNED_IN_AT_ATTRIBUTE, java.time.Instant.now())
        setAttribute(OAuthController.ADMIN_EMAIL_ATTRIBUTE, "admin@example.com")
    }

    @Test
    fun `grant needs a signed-in session and actions on, then sends Google the full scope set incrementally`() {
        val tenantId = UUID.randomUUID()
        whenever(oauth.grantUrl(any(), any(), eq("admin@example.com"), eq(GrantFeature.DIRECTORY_WRITE))).thenReturn("https://accounts.google.com/o/oauth2/v2/auth?scope=full&include_granted_scopes=true")
        val anon = MockHttpServletResponse()
        controller.grant("/home?proposal=p1", MockHttpServletRequest(), anon)
        assertThat(anon.redirectedUrl).describedAs("a page left open past the session's life lands on Connect, never a blank 401").isEqualTo("/?connect_error=invalid_state")

        val off = OAuthController(oauth, provisioner, grantEnabled = { _, _ -> false })
        val offResponse = MockHttpServletResponse()
        off.grant("/home", requestWithSession(signedInSession(tenantId)), offResponse)
        assertThat(offResponse.status).isEqualTo(404)

        val session = signedInSession(tenantId)
        val response = MockHttpServletResponse()
        controller.grant("/home?proposal=p1", requestWithSession(session), response)
        assertThat(response.redirectedUrl).contains("include_granted_scopes=true")
        val mark = grantMarks(session)!!.take(pending(session)!!.states.single())!!
        assertThat(mark.tenantId).isEqualTo(tenantId)
        assertThat(mark.returnPath).isEqualTo("/home?proposal=p1")
        assertThat(pending(session)!!.states).containsExactly(mark.state)
        assertThat(session.maxInactiveInterval).describedAs("a signed-in session keeps its lifetime").isNotEqualTo(OAuthController.PRE_AUTH_SESSION_TIMEOUT_SECONDS)
    }

    @Test
    fun `a grant names its feature to Google and in its mark, and an unknown or switched-off feature is 404`() {
        val tenantId = UUID.randomUUID()
        whenever(oauth.grantUrl(any(), any(), any(), any())).thenReturn("https://accounts.google.com/x")
        val asked = mutableListOf<Pair<UUID, GrantFeature>>()
        val gated = OAuthController(oauth, provisioner, grantEnabled = { id, f -> asked += id to f; f == GrantFeature.SECURITY_READ })

        val unknown = MockHttpServletResponse()
        gated.grant("/security", requestWithSession(signedInSession(tenantId)), unknown, "ARCHIVE")
        assertThat(unknown.status).isEqualTo(404)
        assertThat(asked).describedAs("an unknown feature is refused before any gate").isEmpty()

        val writeOff = MockHttpServletResponse()
        gated.grant("/home", requestWithSession(signedInSession(tenantId)), writeOff)
        assertThat(writeOff.status).describedAs("no feature is the write grant, gated off here").isEqualTo(404)
        assertThat(asked).containsExactly(tenantId to GrantFeature.DIRECTORY_WRITE)

        val session = signedInSession(tenantId)
        val ok = MockHttpServletResponse()
        gated.grant("/security#settings-audit", requestWithSession(session), ok, "SECURITY_READ")
        assertThat(ok.redirectedUrl).isEqualTo("https://accounts.google.com/x")
        verify(oauth).grantUrl(any(), any(), eq("admin@example.com"), eq(GrantFeature.SECURITY_READ))
        val mark = grantMarks(session)!!.take(pending(session)!!.states.single())!!
        assertThat(mark.feature).isEqualTo(GrantFeature.SECURITY_READ)
        assertThat(mark.returnPath).isEqualTo("/security#settings-audit")
        verify(provisioner, never()).extendGrant(any(), any(), any())
    }

    @Test
    fun `a security read grant callback extends the credential for that feature, and a partial one says so`() {
        val tenantId = UUID.randomUUID()
        fun session() = signedInSession(tenantId).apply {
            setAttribute(OAuthController.PENDING_CONNECTS_ATTRIBUTE, PendingConnects().apply { add("s1", "v1", java.time.Instant.now()) })
            setAttribute(OAuthController.GRANT_MARKS_ATTRIBUTE, marks(OAuthController.GrantMark(tenantId, "s1", "/security", GrantFeature.SECURITY_READ)))
        }
        val token = fullyGrantedToken().copy(grantedScopes = GoogleOAuthService.SCOPES + OAuthScopes.SECURITY_READ)
        whenever(oauth.exchange("code", "v1")).thenReturn(token)
        whenever(provisioner.extendGrant(tenantId, token, GrantFeature.SECURITY_READ)).thenReturn(GrantResult.EXTENDED, GrantResult.PARTIAL)
        val full = MockHttpServletResponse()
        controller.callback("s1", "code", null, requestWithSession(session()), full)
        assertThat(full.redirectedUrl).isEqualTo("/security?granted=1")
        val partial = MockHttpServletResponse()
        controller.callback("s1", "code", null, requestWithSession(session()), partial)
        assertThat(partial.redirectedUrl).isEqualTo("/security?grant_error=partial")
        verify(provisioner, never()).extendGrant(any(), any(), eq(GrantFeature.DIRECTORY_WRITE))
    }

    @Test
    fun `the grant's outcome goes in the return path's query, before its fragment, merged with a query already there (ruling 543)`() {
        assertThat(OAuthController.withQuery("/security#settings-audit", "granted=1")).isEqualTo("/security?granted=1#settings-audit")
        assertThat(OAuthController.withQuery("/security", "granted=1")).isEqualTo("/security?granted=1")
        assertThat(OAuthController.withQuery("/home?proposal=p1", "grant_error=partial")).isEqualTo("/home?proposal=p1&grant_error=partial")
        assertThat(OAuthController.withQuery("/home?proposal=p1#card", "granted=1")).isEqualTo("/home?proposal=p1&granted=1#card")
        assertThat(OAuthController.withQuery("/home?#x", "granted=1")).isEqualTo("/home?granted=1#x")
        assertThat(OAuthController.withQuery("/a#b?c", "granted=1")).describedAs("a ? inside the fragment is the fragment's").isEqualTo("/a?granted=1#b?c")

        val tenantId = UUID.randomUUID()
        fun session() = signedInSession(tenantId).apply {
            setAttribute(OAuthController.PENDING_CONNECTS_ATTRIBUTE, PendingConnects().apply { add("s1", "v1", java.time.Instant.now()) })
            setAttribute(OAuthController.GRANT_MARKS_ATTRIBUTE, marks(OAuthController.GrantMark(tenantId, "s1", "/security#settings-audit", GrantFeature.SECURITY_READ)))
        }
        val token = fullyGrantedToken().copy(grantedScopes = GoogleOAuthService.SCOPES + OAuthScopes.SECURITY_READ)
        whenever(oauth.exchange("code", "v1")).thenReturn(token)
        whenever(provisioner.extendGrant(tenantId, token, GrantFeature.SECURITY_READ)).thenReturn(GrantResult.EXTENDED, GrantResult.PARTIAL)
        val full = MockHttpServletResponse()
        controller.callback("s1", "code", null, requestWithSession(session()), full)
        assertThat(full.redirectedUrl).isEqualTo("/security?granted=1#settings-audit")
        val partial = MockHttpServletResponse()
        controller.callback("s1", "code", null, requestWithSession(session()), partial)
        assertThat(partial.redirectedUrl).isEqualTo("/security?grant_error=partial#settings-audit")
        val cancelled = MockHttpServletResponse()
        controller.callback("s1", null, "access_denied", requestWithSession(session()), cancelled)
        assertThat(cancelled.redirectedUrl).isEqualTo("/security?grant_error=cancelled#settings-audit")
        // Final review N-1: Google's own refusal (a permission not offered yet) is not the admin closing the screen.
        val notOffered = MockHttpServletResponse()
        controller.callback("s1", null, "invalid_scope", requestWithSession(session()), notOffered)
        assertThat(notOffered.redirectedUrl).isEqualTo("/security?grant_error=not_offered#settings-audit")
        val odd = MockHttpServletResponse()
        controller.callback("s1", null, "x\r\nforged", requestWithSession(session()), odd)
        assertThat(odd.redirectedUrl).isEqualTo("/security?grant_error=not_offered#settings-audit")
    }

    /** A mark serialised before marks carried a feature reads back with it null: it was a write grant. */
    @Test
    fun `a grant mark without a feature finishes as the write grant`() {
        val tenantId = UUID.randomUUID()
        val old = OAuthController.GrantMark(tenantId, "s1", "/home", null)
        assertThat(old.grantFeature).isEqualTo(GrantFeature.DIRECTORY_WRITE)
        val session = signedInSession(tenantId).apply {
            setAttribute(OAuthController.PENDING_CONNECTS_ATTRIBUTE, PendingConnects().apply { add("s1", "v1", java.time.Instant.now()) })
            setAttribute(OAuthController.GRANT_MARKS_ATTRIBUTE, marks(old))
        }
        val token = fullyGrantedToken().copy(grantedScopes = OAuthScopes.WITH_ACTIONS)
        whenever(oauth.exchange("code", "v1")).thenReturn(token)
        whenever(provisioner.extendGrant(tenantId, token, GrantFeature.DIRECTORY_WRITE)).thenReturn(GrantResult.EXTENDED)
        val response = MockHttpServletResponse()
        controller.callback("s1", "code", null, requestWithSession(session), response)
        assertThat(response.redirectedUrl).isEqualTo("/home?granted=1")
        val bytes = java.io.ByteArrayOutputStream().also { java.io.ObjectOutputStream(it).use { o -> o.writeObject(old) } }.toByteArray()
        val back = java.io.ObjectInputStream(bytes.inputStream()).use { it.readObject() } as OAuthController.GrantMark
        assertThat(back.grantFeature).isEqualTo(GrantFeature.DIRECTORY_WRITE)
    }

    @Test
    fun `an outside return path is replaced by home`() {
        val session = signedInSession(UUID.randomUUID())
        whenever(oauth.grantUrl(any(), any(), any(), any())).thenReturn("https://accounts.google.com/x")
        controller.grant("https://evil.example/x", requestWithSession(session), MockHttpServletResponse())
        val first = grantMarks(session)!!.take(pending(session)!!.states.single())!!
        assertThat(first.returnPath).isEqualTo("/home")
        controller.grant("//evil.example", requestWithSession(session), MockHttpServletResponse())
        val second = grantMarks(session)!!.take(pending(session)!!.states.last())!!
        assertThat(second.returnPath).isEqualTo("/home")
    }

    @Test
    fun `a grant callback extends the credential and returns to the proposal`() {
        val tenantId = UUID.randomUUID()
        val session = signedInSession(tenantId).apply {
            setAttribute(OAuthController.PENDING_CONNECTS_ATTRIBUTE, PendingConnects().apply { add("s1", "v1", java.time.Instant.now()) })
            setAttribute(OAuthController.GRANT_MARKS_ATTRIBUTE, marks(OAuthController.GrantMark(tenantId, "s1", "/home?proposal=p1")))
        }
        val token = fullyGrantedToken().copy(grantedScopes = OAuthScopes.WITH_ACTIONS)
        whenever(oauth.exchange("code", "v1")).thenReturn(token)
        whenever(provisioner.extendGrant(tenantId, token, GrantFeature.DIRECTORY_WRITE)).thenReturn(GrantResult.EXTENDED)
        val response = MockHttpServletResponse()
        controller.callback("s1", "code", null, requestWithSession(session), response)
        assertThat(response.redirectedUrl).isEqualTo("/home?proposal=p1&granted=1")
        verify(provisioner, never()).provision(any())
        assertThat(grantMarks(session)).isNull()
        assertThat(session.getAttribute(OAuthController.TENANT_ATTRIBUTE)).describedAs("still signed in as the same tenant").isEqualTo(tenantId)
    }

    @Test
    fun `a grant by a different account is refused and revoked`() {
        val tenantId = UUID.randomUUID()
        val session = signedInSession(tenantId).apply {
            setAttribute(OAuthController.PENDING_CONNECTS_ATTRIBUTE, PendingConnects().apply { add("s1", "v1", java.time.Instant.now()) })
            setAttribute(OAuthController.GRANT_MARKS_ATTRIBUTE, marks(OAuthController.GrantMark(tenantId, "s1", "/home")))
        }
        val token = fullyGrantedToken().copy(adminEmail = "someone-else@example.com")
        whenever(oauth.exchange("code", "v1")).thenReturn(token)
        whenever(provisioner.extendGrant(tenantId, token, GrantFeature.DIRECTORY_WRITE)).thenReturn(GrantResult.REFUSED) // the provisioner revoked it
        val response = MockHttpServletResponse()
        controller.callback("s1", "code", null, requestWithSession(session), response)
        assertThat(response.redirectedUrl).isEqualTo("/home?grant_error=wrong_account")
        verify(provisioner, never()).provision(any())
    }

    @Test
    fun `a grant the admin did not tick the write scope for goes back with grant_error partial, not granted`() {
        val tenantId = UUID.randomUUID()
        val session = signedInSession(tenantId).apply {
            setAttribute(OAuthController.PENDING_CONNECTS_ATTRIBUTE, PendingConnects().apply { add("s1", "v1", java.time.Instant.now()) })
            setAttribute(OAuthController.GRANT_MARKS_ATTRIBUTE, marks(OAuthController.GrantMark(tenantId, "s1", "/home?proposal=p1")))
        }
        val token = fullyGrantedToken()
        whenever(oauth.exchange("code", "v1")).thenReturn(token)
        whenever(provisioner.extendGrant(tenantId, token, GrantFeature.DIRECTORY_WRITE)).thenReturn(GrantResult.PARTIAL)
        val response = MockHttpServletResponse()
        controller.callback("s1", "code", null, requestWithSession(session), response)
        assertThat(response.redirectedUrl).describedAs("back to the proposal it was for").isEqualTo("/home?proposal=p1&grant_error=partial")
        verify(provisioner, never()).provision(any())
    }

    @Test
    fun `two grants in one session, the first tab's callback still finishes as a grant, and the second still works after`() {
        val tenantId = UUID.randomUUID()
        val session = signedInSession(tenantId)
        whenever(oauth.grantUrl(any(), any(), any(), any())).thenReturn("https://accounts.google.com/x")
        controller.grant("/home?proposal=p1", requestWithSession(session), MockHttpServletResponse())
        controller.grant("/people", requestWithSession(session), MockHttpServletResponse())
        val (first, second) = pending(session)!!.states
        val tokenA = fullyGrantedToken(googleCustomerId = "C-a")
        val tokenB = fullyGrantedToken(googleCustomerId = "C-b")
        whenever(oauth.exchange(eq("code-1"), any())).thenReturn(tokenA)
        whenever(oauth.exchange(eq("code-2"), any())).thenReturn(tokenB)
        whenever(provisioner.extendGrant(tenantId, tokenA, GrantFeature.DIRECTORY_WRITE)).thenReturn(GrantResult.EXTENDED)
        whenever(provisioner.extendGrant(tenantId, tokenB, GrantFeature.DIRECTORY_WRITE)).thenReturn(GrantResult.EXTENDED)

        val r1 = MockHttpServletResponse()
        controller.callback(first, "code-1", null, requestWithSession(session), r1)
        assertThat(r1.redirectedUrl).isEqualTo("/home?proposal=p1&granted=1")
        verify(provisioner).extendGrant(tenantId, tokenA, GrantFeature.DIRECTORY_WRITE)
        assertThat(grantMarks(session)).describedAs("the second tab's mark is kept").isNotNull()

        val r2 = MockHttpServletResponse()
        controller.callback(second, "code-2", null, requestWithSession(session), r2)
        assertThat(r2.redirectedUrl).isEqualTo("/people?granted=1")
        verify(provisioner).extendGrant(tenantId, tokenB, GrantFeature.DIRECTORY_WRITE)
        verify(provisioner, never()).provision(any())
        assertThat(session.getAttribute(OAuthController.TENANT_ATTRIBUTE)).isEqualTo(tenantId)
        assertThat(grantMarks(session)).isNull()
    }

    @Test
    fun `a cancelled grant for one proposal goes back to that proposal, where the permission can be tried again`() {
        val tenantId = UUID.randomUUID()
        val session = signedInSession(tenantId).apply {
            setAttribute(OAuthController.PENDING_CONNECTS_ATTRIBUTE, PendingConnects().apply { add("s1", "v1", java.time.Instant.now()) })
            setAttribute(OAuthController.GRANT_MARKS_ATTRIBUTE, marks(OAuthController.GrantMark(tenantId, "s1", "/home?proposal=p1")))
        }
        val response = MockHttpServletResponse()
        controller.callback("s1", null, "access_denied", requestWithSession(session), response)
        assertThat(response.redirectedUrl).isEqualTo("/home?proposal=p1&grant_error=cancelled")
    }

    @Test
    fun `a cancelled grant goes back to home with its own reason, and a grant mark for another state is ignored`() {
        val tenantId = UUID.randomUUID()
        val session = signedInSession(tenantId).apply {
            setAttribute(OAuthController.PENDING_CONNECTS_ATTRIBUTE, PendingConnects().apply { add("s1", "v1", java.time.Instant.now()) })
            setAttribute(OAuthController.GRANT_MARKS_ATTRIBUTE, marks(OAuthController.GrantMark(tenantId, "s1", "/home")))
        }
        val response = MockHttpServletResponse()
        controller.callback("s1", null, "access_denied", requestWithSession(session), response)
        assertThat(response.redirectedUrl).isEqualTo("/home?grant_error=cancelled")
        verify(oauth, never()).exchange(any(), any())
    }

    @Test
    fun `authorize stores a random state and a PKCE verifier, and sends Google only the verifier's hash`() {
        whenever(oauth.authorizationUrl(any(), any())).thenAnswer {
            "https://accounts.google.com/o/oauth2/v2/auth?state=${it.arguments[0]}&code_challenge=${it.arguments[1]}"
        }
        val request = MockHttpServletRequest()
        val response = MockHttpServletResponse()

        controller.authorize(request, response)

        val session = request.getSession(false)!!
        val storedState = pending(session)!!.states.single()
        val verifier = pending(session)!!.take(storedState, java.time.Instant.now())!!
        assertThat(storedState).isNotBlank()
        assertThat(response.redirectedUrl).contains(storedState)
        assertThat(response.redirectedUrl).contains("code_challenge=${GoogleOAuthService.codeChallenge(verifier)}")
        assertThat(response.redirectedUrl).doesNotContain(verifier)
        assertThat(response.redirectedUrl).startsWith("https://accounts.google.com/")
    }

    @Test
    fun `the callback rejects a mismatched state`() {
        val session = pendingSession()
        val response = MockHttpServletResponse()

        controller.callback("a-forged-state", "some-code", null, requestWithSession(session), response)

        verify(oauth, never()).exchange(any(), any())
        verify(provisioner, never()).provision(any())
        assertThat(response.redirectedUrl).isEqualTo("/?connect_error=invalid_state")
        assertThat(session.getAttribute(OAuthController.TENANT_ATTRIBUTE)).isNull()
    }

    @Test
    fun `the callback rejects a missing authorization code even with a matching state`() {
        val session = pendingSession()
        val response = MockHttpServletResponse()

        controller.callback("the-real-state", null, null, requestWithSession(session), response)

        verify(oauth, never()).exchange(any(), any())
        verify(provisioner, never()).provision(any())
        assertThat(response.redirectedUrl).isEqualTo("/?connect_error=invalid_state")
    }

    /** A callback with no session at all (a bookmarked or replayed URL) neither creates one nor exchanges. */
    @Test
    fun `a callback without a session is refused without creating one`() {
        val request = MockHttpServletRequest()
        val response = MockHttpServletResponse()

        controller.callback("any-state", "some-code", null, request, response)

        verify(oauth, never()).exchange(any(), any())
        assertThat(request.getSession(false)).isNull()
        assertThat(response.redirectedUrl).isEqualTo("/?connect_error=invalid_state")
    }

    /** PKCE: a state is only ever accepted together with the verifier this session stored for it. */
    @Test
    fun `a session with no pending connect is refused`() {
        val session = MockHttpSession()
        val response = MockHttpServletResponse()

        controller.callback("the-real-state", "some-code", null, requestWithSession(session), response)

        verify(oauth, never()).exchange(any(), any())
        assertThat(response.redirectedUrl).isEqualTo("/?connect_error=invalid_state")
    }

    /**
     * 2026-10-10 audit: the session held one state, so opening Connect in a second tab replaced
     * the first tab's -- and finishing the first tab then failed as an invalid state. Each tab's
     * state now keeps its own verifier.
     */
    @Test
    fun `with Connect opened in two tabs, finishing the first one still works, with its own verifier`() {
        whenever(oauth.authorizationUrl(any(), any())).thenReturn("https://accounts.google.com/o/oauth2/v2/auth")
        val session = MockHttpSession()
        controller.authorize(requestWithSession(session), MockHttpServletResponse())
        val (firstState) = pending(session)!!.states
        controller.authorize(requestWithSession(session), MockHttpServletResponse())
        assertThat(pending(session)!!.states).hasSize(2)
        val token = fullyGrantedToken()
        whenever(oauth.exchange(eq("code-1"), any())).thenReturn(token)
        whenever(provisioner.provision(token)).thenReturn(tenantFor(token, UUID.randomUUID()))
        val response = MockHttpServletResponse()

        controller.callback(firstState, "code-1", null, requestWithSession(session), response)

        assertThat(response.redirectedUrl).isEqualTo("/")
        assertThat(pending(session)!!.states).describedAs("single-use: only the second tab's is left").hasSize(1).doesNotContain(firstState)
    }

    /** Signing in would record an admin who holds no grant here, and the guard would refuse them every write, disconnect included. */
    @Test
    fun `another admin Google gave no refresh token is refused the sign-in, and the session stays signed out`() {
        whenever(oauth.authorizationUrl(any(), any())).thenReturn("https://accounts.google.com/o/oauth2/v2/auth")
        val session = MockHttpSession()
        controller.authorize(requestWithSession(session), MockHttpServletResponse())
        val token = fullyGrantedToken().copy(refreshToken = null)
        whenever(oauth.exchange(eq("code-1"), any())).thenReturn(token)
        whenever(provisioner.provision(token)).thenThrow(NoGrantToReplaceWithException())
        val response = MockHttpServletResponse()

        controller.callback(pending(session)!!.states.single(), "code-1", null, requestWithSession(session), response)

        assertThat(response.redirectedUrl).isEqualTo("/?connect_error=failed")
        assertThat(session.getAttribute(OAuthController.TENANT_ATTRIBUTE)).isNull()
        assertThat(session.getAttribute(OAuthController.ADMIN_EMAIL_ATTRIBUTE)).isNull()
    }

    @Test
    fun `only the last few Connect attempts are kept, and each expires like the pre-login session`() {
        val pending = PendingConnects()
        val t0 = java.time.Instant.parse("2026-10-10T10:00:00Z")
        (1..7).forEach { pending.add("s$it", "v$it", t0) }

        assertThat(pending.states).containsExactly("s3", "s4", "s5", "s6", "s7")
        assertThat(pending.take("s1", t0)).isNull()
        assertThat(pending.take("s7", t0)).isEqualTo("v7")
        assertThat(pending.take("s7", t0)).describedAs("single-use").isNull()
        val expired = t0.plusSeconds(OAuthController.PRE_AUTH_SESSION_TIMEOUT_SECONDS + 1L)
        assertThat(pending.take("s6", expired)).isNull()
        assertThat(pending.states).isEmpty()
    }

    @Test
    fun `the callback reports a declined consent distinctly rather than an invalid state`() {
        val session = pendingSession()
        val response = MockHttpServletResponse()

        // A real Cancel click: matching state, no code, an error param -- exactly the shape
        // that used to fall through to "invalid or expired OAuth state" (Finding 4).
        controller.callback("the-real-state", null, "access_denied", requestWithSession(session), response)

        verify(oauth, never()).exchange(any(), any())
        verify(provisioner, never()).provision(any())
        assertThat(response.redirectedUrl).isEqualTo("/?connect_error=cancelled")
    }

    /**
     * [GoogleOAuthService.exchange] is the one that detects a partial grant and throws
     * [PartialScopeGrantException] -- see that exception's KDoc for why the check has to live
     * there rather than out here on a returned [TokenResponse]. This test only exercises the
     * controller's own responsibility: catch that specific type and report it, without
     * provisioning. [GoogleOAuthServiceTest] covers the real detection path end to end.
     */
    @Test
    fun `the callback catches a partial scope grant and reports it rather than provisioning`() {
        val session = pendingSession()
        val response = MockHttpServletResponse()
        val missing = setOf("https://www.googleapis.com/auth/admin.directory.user.readonly")
        whenever(oauth.exchange("real-code", "the-verifier")).thenThrow(PartialScopeGrantException(missing))

        controller.callback("the-real-state", "real-code", null, requestWithSession(session), response)

        verify(oauth).exchange("real-code", "the-verifier")
        verify(provisioner, never()).provision(any())
        assertThat(response.redirectedUrl).isEqualTo("/?connect_error=partial_scopes")
        assertThat(session.getAttribute(OAuthController.TENANT_ATTRIBUTE)).isNull()
    }

    @Test
    fun `the callback refuses a signer who is not a super administrator, without provisioning`() {
        val session = pendingSession()
        val response = MockHttpServletResponse()
        whenever(oauth.exchange("real-code", "the-verifier")).thenThrow(NotSuperAdminException())

        controller.callback("the-real-state", "real-code", null, requestWithSession(session), response)

        verify(provisioner, never()).provision(any())
        assertThat(response.redirectedUrl).isEqualTo("/?connect_error=not_super_admin")
        assertThat(session.getAttribute(OAuthController.TENANT_ATTRIBUTE)).isNull()
    }

    @Test
    fun `a personal Google account is sent back with its own reason`() {
        val session = pendingSession()
        val response = MockHttpServletResponse()
        whenever(oauth.exchange("real-code", "the-verifier")).thenThrow(NotWorkspaceAccountException())

        controller.callback("the-real-state", "real-code", null, requestWithSession(session), response)

        verify(provisioner, never()).provision(any())
        assertThat(response.redirectedUrl).isEqualTo("/?connect_error=not_workspace")
    }

    /** A reloaded callback spends a used code: Google refuses it. That was an unhandled 500. */
    @Test
    fun `any other exchange failure is sent back to the app, never a 500`() {
        val session = pendingSession()
        val response = MockHttpServletResponse()
        whenever(oauth.exchange("spent-code", "the-verifier"))
            .thenThrow(com.licencereclaim.google.GoogleCredentialRejectedException("Google token endpoint returned HTTP 400"))

        controller.callback("the-real-state", "spent-code", null, requestWithSession(session), response)

        verify(provisioner, never()).provision(any())
        assertThat(response.redirectedUrl).isEqualTo("/?connect_error=failed")
        assertThat(session.getAttribute(OAuthController.TENANT_ATTRIBUTE)).isNull()
    }

    @Test
    fun `a matching state exchanges the code, provisions the tenant, and redirects home`() {
        val session = pendingSession()
        val response = MockHttpServletResponse()
        val token = fullyGrantedToken()
        val tenantId = UUID.randomUUID()
        whenever(oauth.exchange("real-code", "the-verifier")).thenReturn(token)
        whenever(provisioner.provision(token)).thenReturn(tenantFor(token, tenantId))

        controller.callback("the-real-state", "real-code", null, requestWithSession(session), response)

        verify(oauth).exchange("real-code", "the-verifier")
        verify(provisioner).provision(token)
        assertThat(session.getAttribute(OAuthController.TENANT_ATTRIBUTE)).isEqualTo(tenantId)
        // B15: who signed in, so what they change is attributed to them and not to whoever
        // consented last.
        assertThat(session.getAttribute(OAuthController.ADMIN_EMAIL_ATTRIBUTE)).isEqualTo(token.adminEmail)
        // The session's age starts here; SessionSupport ends it after MAX_SESSION_AGE.
        assertThat(session.getAttribute(OAuthController.SIGNED_IN_AT_ATTRIBUTE)).isNotNull()
        assertThat(response.redirectedUrl).isEqualTo("/")
        // The state and verifier are single-use: a replay of the same callback must not find them.
        assertThat(pending(session)?.states.orEmpty()).doesNotContain("the-real-state")
    }

    /**
     * Finding 1: without session-id rotation, a cookie planted before consent becomes
     * authenticated the instant the victim completes it. [MockHttpSession] starts with a
     * fixed test id, so a real rotation must change it -- this fails if `callback` ever stops
     * calling `request.changeSessionId()`.
     */
    @Test
    fun `a successful callback rotates the session id before marking it authenticated`() {
        val session = pendingSession()
        val originalSessionId = session.id
        val request = requestWithSession(session)
        val response = MockHttpServletResponse()
        val token = fullyGrantedToken()
        val tenantId = UUID.randomUUID()
        whenever(oauth.exchange("real-code", "the-verifier")).thenReturn(token)
        whenever(provisioner.provision(token)).thenReturn(tenantFor(token, tenantId))

        controller.callback("the-real-state", "real-code", null, request, response)

        assertThat(session.id).isNotEqualTo(originalSessionId)
        assertThat(session.getAttribute(OAuthController.TENANT_ATTRIBUTE)).isEqualTo(tenantId)
    }

    // ---- pre-launch audit 2026-10-02: anonymous sessions, and a failed provisioning ----

    /**
     * Every anonymous GET /oauth2/authorize creates a server session. At the container's
     * 30-minute idle timeout a flood of them could exhaust the single task's memory; a consent
     * round trip takes a minute or two, so the pre-auth session lives ten minutes.
     */
    @Test
    fun `the pre-auth session authorize creates expires after ten idle minutes`() {
        whenever(oauth.authorizationUrl(any(), any())).thenReturn("https://accounts.google.com/o/oauth2/v2/auth")
        val request = MockHttpServletRequest()

        controller.authorize(request, MockHttpServletResponse())

        assertThat(request.getSession(false)!!.maxInactiveInterval).isEqualTo(600)
    }

    @Test
    fun `reconnecting from a signed-in session does not shorten that session`() {
        whenever(oauth.authorizationUrl(any(), any())).thenReturn("https://accounts.google.com/o/oauth2/v2/auth")
        val session = MockHttpSession().apply {
            setAttribute(OAuthController.TENANT_ATTRIBUTE, UUID.randomUUID())
            maxInactiveInterval = 1800
        }

        controller.authorize(requestWithSession(session), MockHttpServletResponse())

        assertThat(session.maxInactiveInterval).isEqualTo(1800)
    }

    private fun connectSuccessfully(controller: OAuthController): MockHttpSession {
        val session = pendingSession().apply { maxInactiveInterval = 600 }
        val token = fullyGrantedToken()
        whenever(oauth.exchange("real-code", "the-verifier")).thenReturn(token)
        whenever(provisioner.provision(token)).thenReturn(tenantFor(token, UUID.randomUUID()))
        controller.callback("the-real-state", "real-code", null, requestWithSession(session), MockHttpServletResponse())
        return session
    }

    /** No timeout is configured in application.yml, so the restored value is Spring Boot's default. */
    @Test
    fun `a successful callback restores the application's normal session timeout`() {
        val session = connectSuccessfully(controller)

        assertThat(session.maxInactiveInterval).isEqualTo(Duration.ofMinutes(30).seconds.toInt())
    }

    @Test
    fun `the restored timeout is whatever server servlet session timeout is configured to`() {
        val configured = ServerProperties().apply { servlet.session.timeout = Duration.ofMinutes(45) }

        val session = connectSuccessfully(OAuthController(oauth, provisioner, configured))

        assertThat(session.maxInactiveInterval).isEqualTo(45 * 60)
    }

    /** The provisioning write sat outside the try: a database error was a bare 500 page. */
    @Test
    fun `a provisioning failure is sent back to the app, never a 500, and logs no personal data`() {
        val session = pendingSession()
        val response = MockHttpServletResponse()
        val token = fullyGrantedToken()
        whenever(oauth.exchange("real-code", "the-verifier")).thenReturn(token)
        whenever(provisioner.provision(token))
            .thenThrow(DataIntegrityViolationException("duplicate key: (admin@example.com, C01234567)"))
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        val root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger
        val originalLevel = root.level
        root.level = Level.TRACE
        root.addAppender(appender)

        try {
            controller.callback("the-real-state", "real-code", null, requestWithSession(session), response)
        } finally {
            root.detachAppender(appender)
            root.level = originalLevel
        }

        assertThat(response.redirectedUrl).isEqualTo("/?connect_error=failed")
        assertThat(session.getAttribute(OAuthController.TENANT_ATTRIBUTE)).isNull()
        val logged = appender.list.joinToString("\n") { event ->
            event.formattedMessage + generateSequence(event.throwableProxy) { it.cause }.joinToString { it.message.orEmpty() }
        }
        assertThat(logged).contains("DataIntegrityViolationException").doesNotContain("admin@example.com")
    }

    // ---- The funnel (analytics): new connections only, with a source bucket and no personal data ----

    private val analytics = com.licencereclaim.analytics.RecordingAnalytics()
    private val counted = OAuthController(oauth, provisioner, ServerProperties(), analytics)

    private fun signedOutAuthorize(
        referer: String?,
        userAgent: String? = "Mozilla/5.0 (Macintosh) AppleWebKit/537.36 Chrome/141.0 Safari/537.36",
        params: Map<String, String> = emptyMap(),
    ): MockHttpSession {
        whenever(oauth.authorizationUrl(any(), any())).thenReturn("https://accounts.google.com/o/oauth2/v2/auth")
        val request = MockHttpServletRequest().apply {
            serverName = "workspaceradar.com"
            referer?.let { addHeader("Referer", it) }
            userAgent?.let { addHeader("User-Agent", it) }
            params.forEach { (k, v) -> setParameter(k, v) }
        }
        counted.authorize(request, MockHttpServletResponse())
        return request.getSession(false) as MockHttpSession
    }

    @Test
    fun `a signed-out Connect click is counted, with the utm_source of the landing URL it came from`() {
        signedOutAuthorize("https://workspaceradar.com/?utm_source=chatgpt.com")

        assertThat(analytics.events.map { it.event to it.source })
            .containsExactly(FunnelEvent.CONNECT_CLICK to TrafficSource.CHATGPT)
    }

    @Test
    fun `the Connect button's ref and utm_source carry the outside source, and an empty ref is direct`() {
        signedOutAuthorize("https://workspaceradar.com/", params = mapOf("ref" to "https://www.google.com"))
        signedOutAuthorize("https://workspaceradar.com/", params = mapOf("ref" to "", "utm_source" to "perplexity"))
        signedOutAuthorize("https://workspaceradar.com/", params = mapOf("ref" to ""))

        assertThat(analytics.events.map { it.source }).containsExactly(TrafficSource.GOOGLE, TrafficSource.PERPLEXITY, TrafficSource.DIRECT)
    }

    @Test
    fun `crawlers and scripts following the Connect link are not counted, and their callback is not either`() {
        val bot = signedOutAuthorize(null, userAgent = "Mozilla/5.0 (compatible; Googlebot/2.1)")
        signedOutAuthorize(null, userAgent = null)
        counted.callback(null, null, "access_denied", requestWithSession(bot), MockHttpServletResponse())

        assertThat(analytics.events).isEmpty()
    }

    @Test
    fun `without a utm_source the click is unattributed rather than guessed`() {
        signedOutAuthorize("https://workspaceradar.com/")
        signedOutAuthorize(null)

        assertThat(analytics.events.map { it.source }).containsExactly(null, null)
    }

    @Test
    fun `the consent outcome of a counted click is counted with the same source`() {
        val session = signedOutAuthorize("https://workspaceradar.com/?utm_source=perplexity").apply {
            setAttribute(OAuthController.PENDING_CONNECTS_ATTRIBUTE, PendingConnects().apply { add("the-real-state", "the-verifier", java.time.Instant.now()) })
        }
        val token = fullyGrantedToken()
        whenever(oauth.exchange("real-code", "the-verifier")).thenReturn(token)
        whenever(provisioner.provision(token)).thenReturn(tenantFor(token, UUID.randomUUID()))

        counted.callback("the-real-state", "real-code", null, requestWithSession(session), MockHttpServletResponse())

        assertThat(analytics.events.last()).isEqualTo(
            com.licencereclaim.analytics.RecordingAnalytics.Recorded(FunnelEvent.CONSENT_OK, TrafficSource.PERPLEXITY, null),
        )
        assertThat(session.getAttribute(OAuthController.FUNNEL_ATTRIBUTE)).isNull()
    }

    @Test
    fun `a refused consent is counted with its connect_error code`() {
        val session = signedOutAuthorize(null)

        counted.callback(null, null, "access_denied", requestWithSession(session), MockHttpServletResponse())

        assertThat(analytics.events.last()).isEqualTo(
            com.licencereclaim.analytics.RecordingAnalytics.Recorded(FunnelEvent.CONSENT_FAILED, null, "cancelled"),
        )
    }

    @Test
    fun `a signed-in admin reconnecting, and a stray callback, are not the funnel`() {
        whenever(oauth.authorizationUrl(any(), any())).thenReturn("https://accounts.google.com/o/oauth2/v2/auth")
        val signedIn = MockHttpSession().apply { setAttribute(OAuthController.TENANT_ATTRIBUTE, UUID.randomUUID()) }
        counted.authorize(requestWithSession(signedIn), MockHttpServletResponse())
        counted.callback("x", "y", null, MockHttpServletRequest(), MockHttpServletResponse())

        assertThat(analytics.events).isEmpty()
    }
}
