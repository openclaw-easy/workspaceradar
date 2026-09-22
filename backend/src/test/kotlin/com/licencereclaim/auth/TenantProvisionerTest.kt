package com.licencereclaim.auth

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.TenantRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient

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
}
