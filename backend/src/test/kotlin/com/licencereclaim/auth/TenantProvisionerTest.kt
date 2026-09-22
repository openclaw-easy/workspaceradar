package com.licencereclaim.auth

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.auth.OAuthTestFixtures.directoryUserBody
import com.licencereclaim.auth.OAuthTestFixtures.fakeIdToken
import com.licencereclaim.auth.OAuthTestFixtures.tokenResponseBody
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.TenantRepository
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.web.client.RestClient

class TenantProvisionerTest(
    @Autowired val provisioner: TenantProvisioner,
    @Autowired val tenants: TenantRepository,
    @Autowired val credentials: CredentialRepository,
    @Autowired val jdbc: JdbcClient,
) : PostgresTestBase() {

    private fun token(
        googleCustomerId: String = "example.com",
        refreshToken: String? = "1//first-refresh-token",
        adminEmail: String = "admin@example.com",
    ) = TokenResponse(
        accessToken = "ya29.access-token",
        refreshToken = refreshToken,
        googleCustomerId = googleCustomerId,
        adminEmail = adminEmail,
        primaryDomain = googleCustomerId,
        grantedScopes = GoogleOAuthService.SCOPES,
    )

    @Test
    fun `provisioning is idempotent`() {
        val first = provisioner.provision(token(refreshToken = "1//first-refresh-token"))
        val second = provisioner.provision(token(refreshToken = "1//second-refresh-token"))

        assertThat(second.id).isEqualTo(first.id)
        val rows = jdbc.sql("select count(*) from tenant where google_customer_id = ?")
            .param("example.com").query(Int::class.java).single()
        assertThat(rows).isEqualTo(1)
        assertThat(credentials.refreshToken(first.id)).isEqualTo("1//second-refresh-token")
    }

    @Test
    fun `a re-consent with no refresh token keeps the previously stored one`() {
        val first = provisioner.provision(token(refreshToken = "1//first-refresh-token"))
        provisioner.provision(token(refreshToken = null))

        assertThat(credentials.refreshToken(first.id)).isEqualTo("1//first-refresh-token")
    }

    @Test
    fun `two different customers each get their own tenant`() {
        val a = provisioner.provision(token(googleCustomerId = "a.example.com"))
        val b = provisioner.provision(token(googleCustomerId = "b.example.com"))

        assertThat(a.id).isNotEqualTo(b.id)
        assertThat(tenants.findByGoogleCustomerId("a.example.com")!!.id).isEqualTo(a.id)
        assertThat(tenants.findByGoogleCustomerId("b.example.com")!!.id).isEqualTo(b.id)
    }

    /**
     * The exact case a domain-keyed tenant would have got wrong: one Workspace customer can
     * own several domains, and each admin's Directory record still carries the *same* real
     * customer id regardless of which domain their own address is on. Drives both admins
     * through the real [GoogleOAuthService] exchange (against MockWebServer, never real
     * Google) rather than hand-building [TokenResponse]s, so this pins the actual wire
     * behaviour end to end, not just [TenantProvisioner]'s own logic in isolation.
     */
    @Test
    fun `two admins from different domains of the same customer provision to a single tenant`() {
        val server = MockWebServer()
        server.start()
        try {
            val oauth = GoogleOAuthService(
                restClient = RestClient.builder().build(),
                credentials = credentials,
                clientId = "client-id",
                clientSecret = "secret",
                redirectUri = "https://app.example.com/oauth2/callback",
                tokenEndpoint = server.url("/token").toString(),
                adminBaseUrl = server.url("").toString().trimEnd('/'),
            )

            server.enqueue(
                MockResponse().setResponseCode(200)
                    .setBody(tokenResponseBody(idToken = fakeIdToken("admin1@sales.example.com", "sales.example.com"))),
            )
            server.enqueue(MockResponse().setResponseCode(200).setBody(directoryUserBody("C-shared-customer")))
            val tokenA = oauth.exchange("code-a")

            server.enqueue(
                MockResponse().setResponseCode(200)
                    .setBody(tokenResponseBody(idToken = fakeIdToken("admin2@marketing.example.com", "marketing.example.com"))),
            )
            server.enqueue(MockResponse().setResponseCode(200).setBody(directoryUserBody("C-shared-customer")))
            val tokenB = oauth.exchange("code-b")

            assertThat(tokenA.googleCustomerId).isEqualTo("C-shared-customer")
            assertThat(tokenB.googleCustomerId).isEqualTo("C-shared-customer")
            assertThat(tokenA.primaryDomain).isNotEqualTo(tokenB.primaryDomain)

            val tenantA = provisioner.provision(tokenA)
            val tenantB = provisioner.provision(tokenB)

            assertThat(tenantB.id).isEqualTo(tenantA.id)
            val rows = jdbc.sql("select count(*) from tenant where google_customer_id = ?")
                .param("C-shared-customer").query(Int::class.java).single()
            assertThat(rows).isEqualTo(1)
        } finally {
            server.shutdown()
        }
    }
}
