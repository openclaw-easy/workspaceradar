package com.licencereclaim.api

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.auth.PendingConnects
import com.licencereclaim.auth.TenantProvisioner
import com.licencereclaim.auth.GoogleOAuthService
import com.licencereclaim.auth.TokenResponse
import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.savings.PlanType
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.whenever
import java.util.UUID
import jakarta.servlet.http.Cookie
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.mock.mockito.MockBean
import org.springframework.boot.test.mock.mockito.SpyBean
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get

/**
 * Sessions live in Postgres (Spring Session JDBC, V26), so a deploy signs nobody out. These drive
 * the real filter chain: a request that creates a session leaves a row and its attribute in the
 * database, and a second request carrying the cookie reads it back. SessionCookieTest pins the
 * cookie's attributes.
 */
@AutoConfigureMockMvc
class SessionStoreTest(@Autowired val mockMvc: MockMvc, @Autowired val jdbc: JdbcClient) : PostgresTestBase() {

    @SpyBean
    lateinit var oauth: GoogleOAuthService

    @MockBean
    lateinit var provisioner: TenantProvisioner

    private fun authorize(cookie: Cookie? = null): MockHttpServletResponse =
        mockMvc.get("/oauth2/authorize") { if (cookie != null) cookie(cookie) }.andReturn().response

    private fun sessionCookie(response: MockHttpServletResponse): Cookie =
        response.getCookie("__Host-SESSION") ?: error("no session cookie; headers: ${response.getHeaders("Set-Cookie")}")

    private fun count(sql: String): Int = jdbc.sql(sql).query(Int::class.java).single()

    @Test
    fun `a request that creates a session leaves it in Postgres with its attribute`() {
        assertThat(count("select count(*) from spring_session")).isZero()

        sessionCookie(authorize())

        assertThat(count("select count(*) from spring_session")).isEqualTo(1)
        assertThat(
            count("select count(*) from spring_session_attributes where attribute_name = '${OAuthController.PENDING_CONNECTS_ATTRIBUTE}'"),
        ).isEqualTo(1)
    }

    @Test
    fun `a second request with the cookie reads the stored session back`() {
        val cookie = sessionCookie(authorize())

        // Same session: the pending states of the first request are still there, and a second is added.
        authorize(cookie)

        assertThat(count("select count(*) from spring_session")).isEqualTo(1)
        val bytes = jdbc.sql(
            "select attribute_bytes from spring_session_attributes where attribute_name = '${OAuthController.PENDING_CONNECTS_ATTRIBUTE}'",
        ).query(ByteArray::class.java).single()
        val pending = java.io.ObjectInputStream(bytes.inputStream()).use { it.readObject() } as com.licencereclaim.auth.PendingConnects
        assertThat(pending.states).hasSize(2)
    }

    @Test
    fun `a cookie for a session the store does not hold gets a new session`() {
        val response = authorize(Cookie("__Host-SESSION", java.util.Base64.getEncoder().encodeToString("gone".toByteArray())))

        assertThat(sessionCookie(response).value).isNotEqualTo("gone")
        assertThat(count("select count(*) from spring_session")).isEqualTo(1)
    }

    @Test
    fun `the session cookie keeps its security attributes under Spring Session`() {
        val header = authorize().getHeaders("Set-Cookie").single { it.startsWith("__Host-SESSION=") }

        assertThat(header).contains("HttpOnly", "Secure", "SameSite=Lax", "Path=/")
        assertThat(header).doesNotContain("Domain")
    }

    /** Pre-auth cookie A, then a callback with its state: the id rotates (cookie B), the old row is gone,
     *  and the signed-in session lasts twelve hours idle (OAuthController reads server.servlet.session.timeout). */
    @Test
    fun `the callback rotates the session id in the store and the signed-in session idles for twelve hours`() {
        doReturn("https://accounts.google.com/o/oauth2/v2/auth").whenever(oauth).authorizationUrl(any(), any())
        val cookieA = sessionCookie(authorize())
        assertThat(count("select max_inactive_interval from spring_session")).isEqualTo(600)
        val bytes = jdbc.sql("select attribute_bytes from spring_session_attributes where attribute_name = '${OAuthController.PENDING_CONNECTS_ATTRIBUTE}'")
            .query(ByteArray::class.java).single()
        val state = (java.io.ObjectInputStream(bytes.inputStream()).use { it.readObject() } as PendingConnects).states.single()
        val token = TokenResponse(
            accessToken = "ya29.token", refreshToken = "1//refresh", googleCustomerId = "C01234567",
            adminEmail = "admin@example.com", primaryDomain = "example.com", grantedScopes = GoogleOAuthService.SCOPES,
        )
        doReturn(token).whenever(oauth).exchange(any(), any())
        doReturn(Tenant(UUID.randomUUID(), token.googleCustomerId, token.primaryDomain, Currency.EUR, PlanType.UNKNOWN, null))
            .whenever(provisioner).provision(token)

        val response = mockMvc.get("/oauth2/callback?state=$state&code=code-1") { cookie(cookieA) }.andReturn().response

        assertThat(response.redirectedUrl).isEqualTo("/")
        val cookieB = sessionCookie(response)
        assertThat(cookieB.value).isNotEqualTo(cookieA.value)
        assertThat(count("select count(*) from spring_session")).isEqualTo(1)
        assertThat(count("select max_inactive_interval from spring_session")).isEqualTo(43200)
        assertThat(count("select count(*) from spring_session_attributes where attribute_name = '${OAuthController.TENANT_ATTRIBUTE}'")).isEqualTo(1)
    }
}
