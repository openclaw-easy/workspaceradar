package com.licencereclaim.auth

import com.licencereclaim.google.NotSuperAdminException
import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockHttpSession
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

    @Test
    fun `authorize stores a random state in the session and redirects to Google`() {
        whenever(oauth.authorizationUrl(any())).thenAnswer { "https://accounts.google.com/o/oauth2/v2/auth?state=${it.arguments[0]}" }
        val session = MockHttpSession()
        val response = MockHttpServletResponse()

        controller.authorize(session, response)

        val storedState = session.getAttribute(OAuthController.STATE_ATTRIBUTE) as String
        assertThat(storedState).isNotBlank()
        assertThat(response.redirectedUrl).contains(storedState)
        assertThat(response.redirectedUrl).startsWith("https://accounts.google.com/")
    }

    @Test
    fun `the callback rejects a mismatched state`() {
        val session = MockHttpSession()
        session.setAttribute(OAuthController.STATE_ATTRIBUTE, "the-real-state")
        val response = MockHttpServletResponse()

        controller.callback("a-forged-state", "some-code", null, requestWithSession(session), session, response)

        verify(oauth, never()).exchange(any())
        verify(provisioner, never()).provision(any())
        assertThat(response.status).isEqualTo(400)
        assertThat(session.getAttribute(OAuthController.TENANT_ATTRIBUTE)).isNull()
    }

    @Test
    fun `the callback rejects a missing authorization code even with a matching state`() {
        val session = MockHttpSession()
        session.setAttribute(OAuthController.STATE_ATTRIBUTE, "the-real-state")
        val response = MockHttpServletResponse()

        controller.callback("the-real-state", null, null, requestWithSession(session), session, response)

        verify(oauth, never()).exchange(any())
        verify(provisioner, never()).provision(any())
        assertThat(response.status).isEqualTo(400)
    }

    @Test
    fun `the callback reports a declined consent distinctly rather than an invalid state`() {
        val session = MockHttpSession()
        session.setAttribute(OAuthController.STATE_ATTRIBUTE, "the-real-state")
        val response = MockHttpServletResponse()

        // A real Cancel click: matching state, no code, an error param -- exactly the shape
        // that used to fall through to "invalid or expired OAuth state" (Finding 4).
        controller.callback("the-real-state", null, "access_denied", requestWithSession(session), session, response)

        verify(oauth, never()).exchange(any())
        verify(provisioner, never()).provision(any())
        assertThat(response.status).isEqualTo(400)
        assertThat(response.errorMessage).containsIgnoringCase("cancel")
        assertThat(response.errorMessage).doesNotContainIgnoringCase("invalid or expired")
    }

    /**
     * [GoogleOAuthService.exchange] is the one that detects a partial grant and throws
     * [PartialScopeGrantException] -- see that exception's KDoc for why the check has to live
     * there rather than out here on a returned [TokenResponse] (the earlier shape of this
     * test, before that finding). This test only exercises the controller's own
     * responsibility: catch that specific type and report its message, without provisioning.
     * [GoogleOAuthServiceTest] covers the real detection path end to end against MockWebServer.
     */
    @Test
    fun `the callback catches a partial scope grant and reports it rather than provisioning`() {
        val session = MockHttpSession()
        session.setAttribute(OAuthController.STATE_ATTRIBUTE, "the-real-state")
        val response = MockHttpServletResponse()
        val missing = setOf("https://www.googleapis.com/auth/admin.directory.user.readonly")
        whenever(oauth.exchange("real-code")).thenThrow(PartialScopeGrantException(missing))

        controller.callback("the-real-state", "real-code", null, requestWithSession(session), session, response)

        verify(oauth).exchange("real-code")
        verify(provisioner, never()).provision(any())
        assertThat(response.status).isEqualTo(400)
        assertThat(response.errorMessage).contains("admin.directory.user.readonly")
        assertThat(session.getAttribute(OAuthController.TENANT_ATTRIBUTE)).isNull()
    }

    @Test
    fun `the callback refuses a signer who is not a super administrator, without provisioning`() {
        val session = MockHttpSession()
        session.setAttribute(OAuthController.STATE_ATTRIBUTE, "the-real-state")
        val response = MockHttpServletResponse()
        whenever(oauth.exchange("real-code")).thenThrow(NotSuperAdminException())

        controller.callback("the-real-state", "real-code", null, requestWithSession(session), session, response)

        verify(provisioner, never()).provision(any())
        assertThat(response.status).isEqualTo(403)
        assertThat(response.errorMessage).containsIgnoringCase("super administrator")
        assertThat(session.getAttribute(OAuthController.TENANT_ATTRIBUTE)).isNull()
    }

    @Test
    fun `a matching state exchanges the code, provisions the tenant, and redirects home`() {
        val session = MockHttpSession()
        session.setAttribute(OAuthController.STATE_ATTRIBUTE, "the-real-state")
        val response = MockHttpServletResponse()
        val token = fullyGrantedToken()
        val tenantId = UUID.randomUUID()
        whenever(oauth.exchange("real-code")).thenReturn(token)
        whenever(provisioner.provision(token)).thenReturn(tenantFor(token, tenantId))

        controller.callback("the-real-state", "real-code", null, requestWithSession(session), session, response)

        verify(oauth).exchange("real-code")
        verify(provisioner).provision(token)
        assertThat(session.getAttribute(OAuthController.TENANT_ATTRIBUTE)).isEqualTo(tenantId)
        // B15: who signed in, so what they change is attributed to them and not to whoever
        // consented last.
        assertThat(session.getAttribute(OAuthController.ADMIN_EMAIL_ATTRIBUTE)).isEqualTo(token.adminEmail)
        assertThat(response.redirectedUrl).isEqualTo("/")
        // The state is single-use: a replay of the same callback must not still find it.
        assertThat(session.getAttribute(OAuthController.STATE_ATTRIBUTE)).isNull()
    }

    /**
     * Finding 1: without session-id rotation, a cookie planted before consent becomes
     * authenticated the instant the victim completes it. [MockHttpSession] starts with a
     * fixed test id, so a real rotation must change it -- this fails if `callback` ever stops
     * calling `request.changeSessionId()`.
     */
    @Test
    fun `a successful callback rotates the session id before marking it authenticated`() {
        val session = MockHttpSession()
        session.setAttribute(OAuthController.STATE_ATTRIBUTE, "the-real-state")
        val originalSessionId = session.id
        val request = requestWithSession(session)
        val response = MockHttpServletResponse()
        val token = fullyGrantedToken()
        val tenantId = UUID.randomUUID()
        whenever(oauth.exchange("real-code")).thenReturn(token)
        whenever(provisioner.provision(token)).thenReturn(tenantFor(token, tenantId))

        controller.callback("the-real-state", "real-code", null, request, session, response)

        assertThat(session.id).isNotEqualTo(originalSessionId)
        assertThat(session.getAttribute(OAuthController.TENANT_ATTRIBUTE)).isEqualTo(tenantId)
    }
}
