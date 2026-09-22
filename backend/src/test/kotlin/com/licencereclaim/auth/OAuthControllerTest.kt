package com.licencereclaim.auth

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockHttpSession
import java.util.UUID

/**
 * [OAuthController] wired against mocked collaborators -- no Spring context, no database.
 * The state check is the whole point of the test: a callback the session did not itself
 * originate must never reach [GoogleOAuthService.exchange], because exchanging a code is not
 * something that can be safely retried against Google.
 */
class OAuthControllerTest {

    private val oauth: GoogleOAuthService = mock()
    private val provisioner: TenantProvisioner = mock()
    private val controller = OAuthController(oauth, provisioner)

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

        controller.callback("a-forged-state", "some-code", null, session, response)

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

        controller.callback("the-real-state", null, null, session, response)

        verify(oauth, never()).exchange(any())
        verify(provisioner, never()).provision(any())
        assertThat(response.status).isEqualTo(400)
    }

    @Test
    fun `a matching state exchanges the code, provisions the tenant, and redirects home`() {
        val session = MockHttpSession()
        session.setAttribute(OAuthController.STATE_ATTRIBUTE, "the-real-state")
        val response = MockHttpServletResponse()
        val token = TokenResponse(
            accessToken = "ya29.token",
            refreshToken = "1//refresh",
            googleCustomerId = "example.com",
            adminEmail = "admin@example.com",
            primaryDomain = "example.com",
            grantedScopes = GoogleOAuthService.SCOPES,
        )
        val tenantId = UUID.randomUUID()
        whenever(oauth.exchange("real-code")).thenReturn(token)
        whenever(provisioner.provision(token)).thenReturn(
            com.licencereclaim.persistence.Tenant(
                id = tenantId,
                googleCustomerId = "example.com",
                primaryDomain = "example.com",
                currency = com.licencereclaim.money.Currency.EUR,
                planType = com.licencereclaim.savings.PlanType.UNKNOWN,
                renewalDate = null,
            ),
        )

        controller.callback("the-real-state", "real-code", null, session, response)

        verify(oauth).exchange("real-code")
        verify(provisioner).provision(token)
        assertThat(session.getAttribute(OAuthController.TENANT_ATTRIBUTE)).isEqualTo(tenantId)
        assertThat(response.redirectedUrl).isEqualTo("/")
        // The state is single-use: a replay of the same callback must not still find it.
        assertThat(session.getAttribute(OAuthController.STATE_ATTRIBUTE)).isNull()
    }
}
