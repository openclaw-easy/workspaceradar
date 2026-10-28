package com.licencereclaim.api

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.auth.OAuthController
import jakarta.servlet.http.Cookie
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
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
}
