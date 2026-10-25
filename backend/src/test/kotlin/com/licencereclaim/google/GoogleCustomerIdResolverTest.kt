package com.licencereclaim.google

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.web.client.RestClient

/**
 * [GoogleCustomerIdResolver.resolve] is the one place [GoogleOAuthService.exchange] learns the
 * real Google customer id a tenant is provisioned under -- see the class KDoc: "there is no
 * fallback value. A tenant provisioned under the wrong id ... would look fine right up until
 * its first real Directory/Licensing call, which is worse than a failed connect." The non-2xx
 * branch is already covered indirectly by [com.licencereclaim.auth.GoogleOAuthServiceTest]'s
 * "exchange fails clearly ... when the Directory lookup fails" test; these two cover the
 * other ways the response can go wrong that no existing test reaches -- a 200 whose body is
 * not valid JSON at all, and a 200 whose JSON simply lacks the one field this method reads.
 */
class GoogleCustomerIdResolverTest {

    private lateinit var server: MockWebServer
    private lateinit var resolver: GoogleCustomerIdResolver

    @BeforeEach
    fun start() {
        server = MockWebServer()
        server.start()
        resolver = GoogleCustomerIdResolver(RestClient.builder().build(), server.url("").toString().trimEnd('/'), baseBackoffMs = 1)
    }

    private val adminBody = """{"id":"user-id-123","primaryEmail":"admin@example.com","customerId":"C01234567","isAdmin":true}"""

    /**
     * The connect is the product's zero-friction moment: a quota 403 (Admin SDK reports quota
     * with the same status as a refusal), a 5xx or a dropped connection must be retried like a
     * scan's reads are, not shown as "not a super administrator" or "failed" (2026-10-25 audit).
     */
    @Test
    fun `a quota 403 and a 5xx are retried, and only a real 403 means not an administrator`() {
        server.enqueue(
            MockResponse().setResponseCode(403)
                .setBody("""{"error":{"code":403,"errors":[{"reason":"userRateLimitExceeded","message":"Rate limit"}]}}"""),
        )
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setResponseCode(200).setBody(adminBody))

        assertThat(resolver.resolve("token-abc", "admin@example.com")).isEqualTo("C01234567")
        assertThat(server.requestCount).isEqualTo(3)

        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"code":403,"errors":[{"reason":"forbidden"}]}}"""))
        assertThatThrownBy { resolver.resolve("token-abc", "admin@example.com") }.isInstanceOf(NotSuperAdminException::class.java)
        assertThat(server.requestCount).describedAs("a permission refusal is not retried").isEqualTo(4)
    }

    @AfterEach
    fun stop() {
        server.shutdown()
    }

    @Test
    fun `an unparseable Directory response fails loudly rather than returning a fallback id`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("<html>not json</html>"))

        assertThatThrownBy { resolver.resolve("token-abc", "admin@example.com") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("unparseable response")
    }

    @Test
    fun `a Directory response with no customerId field fails loudly rather than returning a fallback id`() {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"id":"user-id-123","primaryEmail":"admin@example.com"}"""),
        )

        assertThatThrownBy { resolver.resolve("token-abc", "admin@example.com") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("missing 'customerId'")
    }

    @Test
    fun `a well-formed response resolves the real customer id`() {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"id":"user-id-123","primaryEmail":"admin@example.com","customerId":"C01234567","isAdmin":true}"""),
        )

        val customerId = resolver.resolve("token-abc", "admin@example.com")

        assertThat(customerId).isEqualTo("C01234567")
    }

    /**
     * A delegated admin with only Users > Read passes the Directory read this resolver makes,
     * but must not connect the domain: the tenant is per customer, so they would land on the
     * super admin's tenant, replace its stored grant with their own weaker one, read activity
     * and security data their role does not cover, and be able to disconnect it.
     */
    @Test
    fun `a signer who is not a super administrator is refused, even when the read succeeds`() {
        listOf(
            """{"id":"u","primaryEmail":"helpdesk@example.com","customerId":"C01234567","isAdmin":false,"isDelegatedAdmin":true}""",
            """{"id":"u","primaryEmail":"helpdesk@example.com","customerId":"C01234567"}""",
        ).forEach { body ->
            server.enqueue(MockResponse().setResponseCode(200).setBody(body))

            assertThatThrownBy { resolver.resolve("token-abc", "helpdesk@example.com") }
                .isInstanceOf(NotSuperAdminException::class.java)
        }
    }
}
