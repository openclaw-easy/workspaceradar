package com.licencereclaim.api

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.auth.GoogleOAuthService
import com.licencereclaim.auth.GrantResult
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.auth.TenantProvisioner
import com.licencereclaim.auth.TokenResponse
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.TenantRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.mock.mockito.MockBean
import org.springframework.boot.test.mock.mockito.SpyBean
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.session.Session
import org.springframework.session.SessionRepository
import org.springframework.test.context.TestPropertySource
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import java.util.Base64

/** On real Tomcat, the one thing MockMvc cannot show: what the grant's `return` becomes in the Location header. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(
    properties = [
        "agent.enabled=true", "agent.actions-enabled=true", "agent.suspensions-enabled=true", "agent.from=radar@app.test", "agent.app-base-url=https://app.test",
        "agent.link-key=${com.licencereclaim.agent.AGENT_TEST_KEY}", "agent.name=Radar",
    ],
)
@org.springframework.context.annotation.Import(com.licencereclaim.agent.RecordingMailConfig::class)
class GrantReturnPathTest : PostgresTestBase() {
    @LocalServerPort var port: Int = 0
    @Autowired lateinit var repo: SessionRepository<out Session>
    @Autowired lateinit var tenants: TenantRepository
    @Autowired lateinit var credentials: CredentialRepository
    @SpyBean lateinit var oauth: GoogleOAuthService
    @MockBean lateinit var provisioner: TenantProvisioner

    private val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()

    private fun get(path: String, cookie: String): HttpResponse<String> = http.send(
        HttpRequest.newBuilder(URI("http://localhost:$port$path")).header("Cookie", "__Host-SESSION=$cookie").GET().build(),
        HttpResponse.BodyHandlers.ofString(),
    )

    private fun <S : Session> newSession(r: SessionRepository<S>, tenantId: java.util.UUID): String {
        val s = r.createSession()
        s.setAttribute(OAuthController.TENANT_ATTRIBUTE, tenantId)
        s.setAttribute(OAuthController.SIGNED_IN_AT_ATTRIBUTE, Instant.now())
        s.setAttribute(OAuthController.ADMIN_EMAIL_ATTRIBUTE, "alice@redirect.test")
        r.save(s)
        return Base64.getEncoder().encodeToString(s.id.toByteArray())
    }

    @Test
    fun `grant return values cannot leave the site`() {
        val t = tenants.create("C-redirect", "redirect.test")
        credentials.save(t.id, "alice@redirect.test", "r", OAuthScopes.SENSITIVE)
        val token = TokenResponse("a", "r", "C-redirect", "alice@redirect.test", "redirect.test", OAuthScopes.WITH_ACTIONS)
        doReturn(token).whenever(oauth).exchange(any(), any())
        whenever(provisioner.extendGrant(any(), any(), any())).thenReturn(GrantResult.EXTENDED)
        val cookie = newSession(repo, t.id)

        val results = listOf("/%09/evil.example", "/%0a/evil.example", "/%0d%0aSet-Cookie:%20x=1", "/%20/evil.example", "/.//evil.example", "/home%23x").map { ret ->
            val start = get("/oauth2/grant?return=$ret", cookie)
            assertThat(start.statusCode()).isEqualTo(302)
            val location = start.headers().firstValue("Location").get()
            val state = Regex("[?&]state=([^&]+)").find(location)!!.groupValues[1]
            val done = get("/oauth2/callback?state=$state&code=x", cookie)
            assertThat(done.headers().allValues("Set-Cookie")).describedAs("a CR/LF in it cannot add a header").isEmpty()
            done.headers().firstValue("Location").orElse("")
        }
        assertThat(results).allMatch { it.startsWith("http://localhost:$port/") }
    }
}
