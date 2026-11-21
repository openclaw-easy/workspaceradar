package com.licencereclaim.auth


import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.licencereclaim.auth.OAuthTestFixtures.directoryUserBody
import com.licencereclaim.auth.OAuthTestFixtures.fakeIdToken
import com.licencereclaim.auth.OAuthTestFixtures.tokenResponseBody
import com.licencereclaim.google.GoogleCredentialRejectedException
import com.licencereclaim.google.GoogleCustomerIdResolver
import com.licencereclaim.google.RetryableGoogleException
import com.licencereclaim.persistence.CredentialRepository
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.slf4j.LoggerFactory
import org.springframework.web.client.RestClient
import org.springframework.web.util.UriComponentsBuilder
import java.util.UUID

/**
 * Exercises [GoogleOAuthService] against a local [MockWebServer] standing in for both
 * `oauth2.googleapis.com` (token exchange) and `admin.googleapis.com` (the Directory
 * `users.get` call that resolves the real Google customer id) -- no test in this class, or
 * anywhere else in the suite, reaches real Google.
 */
class GoogleOAuthServiceTest {

    private lateinit var server: MockWebServer
    private lateinit var credentials: CredentialRepository

    @BeforeEach
    fun start() {
        server = MockWebServer()
        server.start()
        credentials = mock()
    }

    @AfterEach
    fun stop() {
        server.shutdown()
    }

    private fun service(
        tokenEndpoint: String = server.url("/token").toString(),
        adminBaseUrl: String = server.url("").toString().trimEnd('/'),
    ) = GoogleOAuthService(
        restClient = RestClient.builder().build(),
        credentials = credentials,
        // No real backoff: the Directory read retries a 5xx, and a sleep per attempt only slows the test.
        customerIdResolver = GoogleCustomerIdResolver(RestClient.builder().build(), adminBaseUrl, baseBackoffMs = 1),
        clientId = "client-id-123",
        clientSecret = "super-secret-value",
        redirectUri = "https://app.example.com/oauth2/callback",
        tokenEndpoint = tokenEndpoint,
        revokeEndpoint = server.url("/revoke").toString(),
    )

    // ---- authorization URL ----

    @Test
    fun `the authorization url requests offline access and forced consent`() {
        val url = service().authorizationUrl("state-abc-123", "challenge-xyz")

        // The url is already percent-encoded (authorizationUrl calls .encode()), so this
        // component parse must be told the query is encoded already -- build(true) -- and the
        // retrieved values decoded back out, rather than left with "%20" as a literal in what
        // should read as a space-delimited scope list.
        val encodedParams = UriComponentsBuilder.fromUriString(url).build(true).queryParams
        fun param(name: String) = encodedParams.getFirst(name)?.let { java.net.URLDecoder.decode(it, "UTF-8") }
        assertThat(url).startsWith("https://accounts.google.com/o/oauth2/v2/auth?")
        assertThat(param("access_type")).isEqualTo("offline")
        assertThat(param("prompt")).isEqualTo("consent")
        assertThat(param("state")).isEqualTo("state-abc-123")
        assertThat(param("client_id")).isEqualTo("client-id-123")
        assertThat(param("redirect_uri")).isEqualTo("https://app.example.com/oauth2/callback")
        assertThat(param("response_type")).isEqualTo("code")
        assertThat(param("scope")).isEqualTo(GoogleOAuthService.SCOPES.joinToString(" "))
        // A sign-in after the incremental grant must keep the write scope in the stored token.
        assertThat(param("scope")!!.split(" ")).doesNotContain(OAuthScopes.DIRECTORY_WRITE)
        assertThat(param("include_granted_scopes")).isEqualTo("true")
        assertThat(param("code_challenge")).isEqualTo("challenge-xyz")
        assertThat(param("code_challenge_method")).isEqualTo("S256")
    }

    @Test
    fun `the grant url asks for the full scope set incrementally, for the signed-in account`() {
        val url = service().grantUrl("state-abc-123", "challenge-xyz", "admin@example.com")

        val encodedParams = UriComponentsBuilder.fromUriString(url).build(true).queryParams
        fun param(name: String) = encodedParams.getFirst(name)?.let { java.net.URLDecoder.decode(it, "UTF-8") }
        assertThat(url).startsWith("https://accounts.google.com/o/oauth2/v2/auth?")
        assertThat(param("scope")!!.split(" ")).containsExactlyElementsOf(OAuthScopes.WITH_ACTIONS)
        assertThat(param("scope")).contains(OAuthScopes.DIRECTORY_WRITE)
        assertThat(param("include_granted_scopes")).isEqualTo("true")
        assertThat(param("login_hint")).isEqualTo("admin@example.com")
        assertThat(param("access_type")).isEqualTo("offline")
        assertThat(param("prompt")).isEqualTo("consent")
        assertThat(param("state")).isEqualTo("state-abc-123")
        assertThat(param("client_id")).isEqualTo("client-id-123")
        assertThat(param("redirect_uri")).isEqualTo("https://app.example.com/oauth2/callback")
        assertThat(param("response_type")).isEqualTo("code")
        assertThat(param("code_challenge")).isEqualTo("challenge-xyz")
        assertThat(param("code_challenge_method")).isEqualTo("S256")
    }

    @Test
    fun `the groups grant asks for the connect set plus exactly the two groups scopes, incrementally`() {
        val url = service().grantUrl("state-abc-123", "challenge-xyz", "admin@example.com", GrantFeature.GROUPS_READ)
        val encodedParams = UriComponentsBuilder.fromUriString(url).build(true).queryParams
        fun param(name: String) = encodedParams.getFirst(name)?.let { java.net.URLDecoder.decode(it, "UTF-8") }
        assertThat(param("scope")!!.split(" ")).containsExactlyElementsOf(GoogleOAuthService.SCOPES + OAuthScopes.GROUPS_READ)
        assertThat(param("include_granted_scopes")).isEqualTo("true")
        assertThat(GoogleOAuthService.SCOPES).describedAs("never at connect (Rule 4)").doesNotContainAnyElementsOf(OAuthScopes.GROUPS_READ)
    }

    @Test
    fun `the security read grant asks for the connect set plus exactly the three read scopes, incrementally`() {
        val url = service().grantUrl("state-abc-123", "challenge-xyz", "admin@example.com", GrantFeature.SECURITY_READ)

        val encodedParams = UriComponentsBuilder.fromUriString(url).build(true).queryParams
        fun param(name: String) = encodedParams.getFirst(name)?.let { java.net.URLDecoder.decode(it, "UTF-8") }
        assertThat(param("scope")!!.split(" ")).containsExactlyElementsOf(GoogleOAuthService.SCOPES + OAuthScopes.SECURITY_READ)
        assertThat(param("scope")!!.split(" ")).doesNotContain(OAuthScopes.DIRECTORY_WRITE)
        assertThat(param("include_granted_scopes")).isEqualTo("true")
        assertThat(param("login_hint")).isEqualTo("admin@example.com")
        assertThat(param("prompt")).isEqualTo("consent")
        assertThat(param("state")).isEqualTo("state-abc-123")
    }

    @Test
    fun `the write grant's url is byte-identical with and without naming its feature`() {
        val implicit = service().grantUrl("s", "c", "admin@example.com")
        assertThat(service().grantUrl("s", "c", "admin@example.com", GrantFeature.DIRECTORY_WRITE)).isEqualTo(implicit)
        val scope = UriComponentsBuilder.fromUriString(implicit).build(true).queryParams.getFirst("scope")!!.let { java.net.URLDecoder.decode(it, "UTF-8") }
        assertThat(scope).isEqualTo(OAuthScopes.WITH_ACTIONS.joinToString(" "))
    }

    @Test
    fun `the consent screen is Google's unless a harness names its own, and Spring reads the property`() {
        assertThat(service().grantUrl("s", "c", "admin@example.com")).startsWith("https://accounts.google.com/o/oauth2/v2/auth?")
        val local = GoogleOAuthService(
            RestClient.builder().build(), credentials, GoogleCustomerIdResolver(RestClient.builder().build(), server.url("").toString().trimEnd('/')),
            "client-id-123", "super-secret-value", "http://localhost:8080/oauth2/callback",
            authorizationEndpoint = "http://localhost:8080/__e2e/consent",
        )
        assertThat(local.grantUrl("s", "c", "admin@example.com", GrantFeature.SECURITY_READ)).startsWith("http://localhost:8080/__e2e/consent?")
        assertThat(local.authorizationUrl("s", "c")).startsWith("http://localhost:8080/__e2e/consent?")
        val annotation = GoogleOAuthService::class.constructors.single().parameters.single { it.name == "authorizationEndpoint" }
            .annotations.filterIsInstance<org.springframework.beans.factory.annotation.Value>().single()
        assertThat(annotation.value).isEqualTo("\${licencereclaim.oauth.authorization-endpoint:https://accounts.google.com/o/oauth2/v2/auth}")
    }

    /** RFC 7636 Appendix B's own example pair, so the S256 derivation is checked against the spec. */
    @Test
    fun `the PKCE challenge is the S256 hash of the verifier, as RFC 7636 defines it`() {
        assertThat(GoogleOAuthService.codeChallenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
            .isEqualTo("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM")
        val verifier = GoogleOAuthService.newCodeVerifier()
        assertThat(verifier).hasSize(43).matches("[A-Za-z0-9_-]+")
        assertThat(GoogleOAuthService.newCodeVerifier()).isNotEqualTo(verifier)
    }

    // ---- authorization-code exchange ----

    @Test
    fun `an authorization code is exchanged for tokens`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(tokenResponseBody()))
        server.enqueue(MockResponse().setResponseCode(200).setBody(directoryUserBody("C01234567")))

        val token = service().exchange("auth-code-xyz", "verifier-123")

        assertThat(token.accessToken).isEqualTo("ya29.access-token-value")
        assertThat(token.refreshToken).isEqualTo("1//refresh-token-value")
        assertThat(token.adminEmail).isEqualTo("admin@example.com")
        assertThat(token.primaryDomain).isEqualTo("example.com")
        // The customer id is Google's real C-id from the Directory response, never the
        // domain -- HttpGoogleWorkspaceClient passes this straight into ?customer=/
        // ?customerId= on live Directory/Licensing calls, which reject a domain there.
        assertThat(token.googleCustomerId).isEqualTo("C01234567")
        assertThat(token.googleCustomerId).isNotEqualTo(token.primaryDomain)
        // Stored as Google granted them; compared with what we requested only after normalising.
        assertThat(OAuthScopes.normaliseGranted(token.grantedScopes)).containsExactlyInAnyOrderElementsOf(GoogleOAuthService.SCOPES)

        val tokenRequest = server.takeRequest()
        assertThat(tokenRequest.method).isEqualTo("POST")
        val tokenRequestBody = tokenRequest.body.readUtf8()
        assertThat(tokenRequestBody).contains("grant_type=authorization_code")
        assertThat(tokenRequestBody).contains("code=auth-code-xyz")
        assertThat(tokenRequestBody).contains("code_verifier=verifier-123")

        val directoryRequest = server.takeRequest()
        assertThat(directoryRequest.method).isEqualTo("GET")
        assertThat(directoryRequest.path).contains("admin/directory/v1/users/")
        assertThat(directoryRequest.path).contains("admin%40example.com")
        assertThat(directoryRequest.getHeader("Authorization")).isEqualTo("Bearer ya29.access-token-value")
    }

    @Test
    fun `exchange fails clearly rather than falling back to the domain when the Directory lookup fails`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(tokenResponseBody()))
        // One 500 per attempt (2026-10-25 audit: the read now retries a 5xx). Fewer, and a retry
        // would eat the revoke's response below, and the revoke itself would then wait on an
        // empty queue forever.
        repeat(GoogleCustomerIdResolver.MAX_ATTEMPTS) {
            server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":"backend error"}"""))
        }
        server.enqueue(MockResponse().setResponseCode(200)) // the revoke of the refused grant

        assertThatThrownBy { service().exchange("auth-code-xyz", "verifier-123") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("500")
        assertThat(server.requestCount).isEqualTo(2 + GoogleCustomerIdResolver.MAX_ATTEMPTS)
    }

    /** A Workspace user without admin rights is refused the Directory read of their own record. */
    @Test
    fun `a Directory 403 means the account is not a super administrator`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(tokenResponseBody()))
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":"insufficient permission"}"""))
        server.enqueue(MockResponse().setResponseCode(200))

        assertThatThrownBy { service().exchange("auth-code-xyz", "verifier-123") }
            .isInstanceOf(com.licencereclaim.google.NotSuperAdminException::class.java)
    }

    @Test
    fun `a personal Google account, with no hosted domain, is refused and its grant revoked`() {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody(tokenResponseBody(idToken = fakeIdToken("someone@gmail.com", hostedDomain = null))),
        )
        server.enqueue(MockResponse().setResponseCode(200))

        assertThatThrownBy { service().exchange("auth-code-xyz", "verifier-123") }
            .isInstanceOf(NotWorkspaceAccountException::class.java)
        server.takeRequest()
        val revoke = server.takeRequest()
        assertThat(revoke.path).isEqualTo("/revoke")
        assertThat(revoke.body.readUtf8()).isEqualTo("token=1%2F%2Frefresh-token-value")
        assertThat(server.requestCount).isEqualTo(2) // never reached the Directory
    }

    /**
     * Google revokes per account and client: revoking a refused re-consent from the admin whose
     * grant a tenant already runs on would cut that tenant off. So that one case is not revoked.
     */
    @Test
    fun `a refused grant is not revoked when that admin already holds a tenant's stored grant`() {
        whenever(credentials.holdsGrantFor("admin@example.com")).thenReturn(true)
        val partialScope = GoogleOAuthService.SCOPES
            .filterNot { it == "https://www.googleapis.com/auth/admin.directory.user.readonly" }
            .joinToString(" ")
        server.enqueue(MockResponse().setResponseCode(200).setBody(tokenResponseBody(scope = partialScope)))

        assertThatThrownBy { service().exchange("auth-code-xyz", "verifier-123") }
            .isInstanceOf(PartialScopeGrantException::class.java)
        assertThat(server.requestCount).isEqualTo(1)
    }

    /**
     * [GoogleOAuthService.postForm] reads the status first and the body never leaks into the
     * exception message ("the body never is -- a failed grant can echo back request fields
     * Google chooses to include, and this class takes no chances with that") -- but a 2xx
     * response whose body genuinely is not JSON (a proxy error page, a truncated response) is
     * a distinct failure from a non-2xx status, and hits a different branch entirely.
     */
    @Test
    fun `exchange fails clearly when the token endpoint returns a 2xx with an unparseable body`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("<html>not json</html>"))

        assertThatThrownBy { service().exchange("auth-code-xyz", "verifier-123") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("unparseable response")
        // Only the token endpoint was ever called -- decodeIdTokenClaims and the Directory
        // lookup are both downstream of a token response this class could not even parse.
        assertThat(server.requestCount).isEqualTo(1)
    }

    /**
     * The id token's middle segment is base64url-decoded then parsed as JSON separately from
     * the token response body itself -- a segment that decodes to bytes but not to valid JSON
     * (as opposed to [decodeIdTokenClaims]'s `parts.size == 3` check, which rejects a token
     * with the wrong shape entirely) is the one path [GoogleOAuthServiceTest] had not reached.
     */
    @Test
    fun `exchange fails clearly when the id token's payload segment does not decode to JSON`() {
        val malformedIdToken = "header." + java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString("not json".toByteArray()) + ".sig"
        server.enqueue(MockResponse().setResponseCode(200).setBody(tokenResponseBody(idToken = malformedIdToken)))
        server.enqueue(MockResponse().setResponseCode(200)) // the revoke of the refused grant

        assertThatThrownBy { service().exchange("auth-code-xyz", "verifier-123") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("id token payload could not be parsed")
        // The malformed id token is caught before the Directory customer-id lookup is ever
        // attempted -- only the token endpoint and the revoke of the refused grant were called.
        server.takeRequest()
        assertThat(server.takeRequest().path).isEqualTo("/revoke")
        assertThat(server.requestCount).isEqualTo(2)
    }

    /**
     * The case Finding (fix round 3) exists for: `admin.directory.user.readonly` is both the
     * scope the Directory customer-id lookup itself needs and the single scope a cautious
     * admin is most likely to decline. If the scope check ran only after `exchange` returned
     * (its first shape), this exact grant would never reach that check -- the Directory GET
     * would 403 first, deep inside `exchange`, before any caller had a chance to report a
     * clear "missing: admin.directory.user.readonly" message. `server.requestCount` staying at
     * 1 is the assertion that actually proves the ordering: the Directory endpoint is never
     * called at all for a grant that's already short the scope it needs.
     */
    @Test
    fun `a partial scope grant is caught before the Directory endpoint is ever called`() {
        val partialScope = GoogleOAuthService.SCOPES
            .filterNot { it == "https://www.googleapis.com/auth/admin.directory.user.readonly" }
            .joinToString(" ")
        server.enqueue(MockResponse().setResponseCode(200).setBody(tokenResponseBody(scope = partialScope)))
        server.enqueue(MockResponse().setResponseCode(200)) // the revoke of the refused grant
        // Deliberately no Directory response queued -- a regression that calls the resolver
        // before checking scopes would either hang waiting on a response that was never
        // enqueued, or be caught directly by the request-count assertion below.

        var thrown: PartialScopeGrantException? = null
        try {
            service().exchange("auth-code-xyz", "verifier-123")
        } catch (e: PartialScopeGrantException) {
            thrown = e
        }

        assertThat(thrown).isNotNull()
        assertThat(thrown!!.missing).containsExactly("https://www.googleapis.com/auth/admin.directory.user.readonly")
        // Token endpoint, then the revoke: the Directory was never called, and the grant we
        // refused does not stay authorised at Google.
        server.takeRequest()
        assertThat(server.takeRequest().path).isEqualTo("/revoke")
        assertThat(server.requestCount).isEqualTo(2)
    }

    /**
     * The Gemini audit scope feeds only the optional AI seat view. An admin who unticks it on
     * Google's consent screen must still connect and see the licence figure (Rule 4); the AI
     * view then records PERMISSION_DENIED and shows every seat as "not judged".
     */
    @Test
    fun `declining only the optional AI audit scope still connects`() {
        val withoutAudit = GoogleOAuthService.SCOPES
            .filterNot { it == "https://www.googleapis.com/auth/admin.reports.audit.readonly" }
            .joinToString(" ")
        server.enqueue(MockResponse().setResponseCode(200).setBody(tokenResponseBody(scope = withoutAudit)))
        server.enqueue(MockResponse().setResponseCode(200).setBody(directoryUserBody("C01234567")))

        val token = service().exchange("auth-code-xyz", "verifier-123")

        assertThat(token.googleCustomerId).isEqualTo("C01234567")
        assertThat(token.grantedScopes).doesNotContain("https://www.googleapis.com/auth/admin.reports.audit.readonly")
    }

    /**
     * Pre-launch audit 2026-10-02, blocker: Google's token response reports `email` and `profile`
     * by their long names, so comparing the requested short names literally refused every real
     * connect as `partial_scopes`. The fixture used to echo the request back, which hid it.
     */
    @Test
    fun `Google naming email and profile by their full URLs is a complete grant`() {
        val asGoogleReportsIt = GoogleOAuthService.SCOPES.joinToString(" ") {
            when (it) {
                "email" -> "https://www.googleapis.com/auth/userinfo.email"
                "profile" -> "https://www.googleapis.com/auth/userinfo.profile"
                else -> it
            }
        }
        server.enqueue(MockResponse().setResponseCode(200).setBody(tokenResponseBody(scope = asGoogleReportsIt)))
        server.enqueue(MockResponse().setResponseCode(200).setBody(directoryUserBody("C01234567")))

        assertThat(service().exchange("auth-code-xyz", "verifier-123").googleCustomerId).isEqualTo("C01234567")
    }

    @Test
    fun `a grant without the email permission in either spelling is still partial`() {
        val withoutEmail = GoogleOAuthService.SCOPES.filterNot { it == "email" }.joinToString(" ")
        server.enqueue(MockResponse().setResponseCode(200).setBody(tokenResponseBody(scope = withoutEmail)))
        server.enqueue(MockResponse().setResponseCode(200)) // the revoke of the refused grant

        assertThatThrownBy { service().exchange("auth-code-xyz", "verifier-123") }
            .isInstanceOf(PartialScopeGrantException::class.java)
    }

    @Test
    fun `two admins from different domains of the same customer resolve to the same customer id`() {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody(tokenResponseBody(idToken = fakeIdToken("admin1@sales.example.com", "sales.example.com"))),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(directoryUserBody("C-shared-customer")))
        val tokenA = service().exchange("code-a", "verifier-123")

        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody(tokenResponseBody(idToken = fakeIdToken("admin2@marketing.example.com", "marketing.example.com"))),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(directoryUserBody("C-shared-customer")))
        val tokenB = service().exchange("code-b", "verifier-123")

        assertThat(tokenA.googleCustomerId).isEqualTo("C-shared-customer")
        assertThat(tokenB.googleCustomerId).isEqualTo("C-shared-customer")
        assertThat(tokenA.primaryDomain).isNotEqualTo(tokenB.primaryDomain)
    }

    // ---- silent refresh ----

    @Test
    fun `a refresh produces an access token without a second consent`() {
        val tenantId = UUID.randomUUID()
        whenever(credentials.refreshToken(tenantId)).thenReturn("1//stored-refresh-token")
        server.enqueue(MockResponse().setResponseCode(200).setBody(tokenResponseBody(accessToken = "ya29.refreshed-token")))

        val accessToken = service().accessToken(tenantId)

        assertThat(accessToken).isEqualTo("ya29.refreshed-token")
        val request = server.takeRequest()
        val requestBody = request.body.readUtf8()
        assertThat(requestBody).contains("grant_type=refresh_token")
        assertThat(requestBody).contains("refresh_token=1%2F%2Fstored-refresh-token")
        verify(credentials).refreshToken(tenantId)
        // A refresh must never repeat the Directory lookup -- it isn't a new consent.
        assertThat(server.requestCount).isEqualTo(1)
    }

    // ---- no secret ever reaches a log line ----

    @Test
    fun `no token or secret reaches a log line`() {
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        val root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger
        // Item 6 of the batch-2 fix wave: logback's default root level is INFO, which the
        // appender never sees past -- a log.debug/trace call carrying a credential would pass
        // this guard silently. Forcing TRACE for the duration of the test (restored below)
        // means the guard actually observes every level a log statement could use.
        val originalLevel = root.level
        root.level = Level.TRACE
        root.addAppender(appender)

        val tenantId = UUID.randomUUID()
        whenever(credentials.refreshToken(any())).thenReturn("1//stored-refresh-token")
        server.enqueue(MockResponse().setResponseCode(200).setBody(tokenResponseBody()))
        server.enqueue(MockResponse().setResponseCode(200).setBody(directoryUserBody("C0test999")))
        server.enqueue(MockResponse().setResponseCode(200).setBody(tokenResponseBody(accessToken = "ya29.second-token")))

        try {
            val oauth = service()
            oauth.exchange("auth-code-xyz", "verifier-123")
            oauth.accessToken(tenantId)
        } finally {
            root.detachAppender(appender)
            root.level = originalLevel
        }

        val loggedText = appender.list.joinToString("\n") { it.formattedMessage + it.throwableProxy?.message.orEmpty() }
        assertThat(loggedText).doesNotContain("ya29.access-token-value")
        assertThat(loggedText).doesNotContain("ya29.second-token")
        assertThat(loggedText).doesNotContain("1//refresh-token-value")
        assertThat(loggedText).doesNotContain("1//stored-refresh-token")
        assertThat(loggedText).doesNotContain("super-secret-value")
    }

    /**
     * The happy-path log test above never actually exercises a failure branch -- both calls
     * under its appender return 200. The messages genuinely *built from server-controlled
     * input* are the failure branches (`postForm`'s `status !in 200..299` throw), so this
     * turns the "the body never is [included]" comment on that code into a verified claim
     * rather than an untested assertion about it: a 400 body containing what look exactly
     * like live tokens must never surface in the log or in the exception's own message chain.
     */
    @Test
    fun `a failed exchange never lets the token endpoint's response body reach a log line or an exception message`() {
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        val root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger
        // Item 6 of the batch-2 fix wave: logback's default root level is INFO, which the
        // appender never sees past -- a log.debug/trace call carrying a credential would pass
        // this guard silently. Forcing TRACE for the duration of the test (restored below)
        // means the guard actually observes every level a log statement could use.
        val originalLevel = root.level
        root.level = Level.TRACE
        root.addAppender(appender)

        val suspiciousBody =
            """{"error":"invalid_grant","access_token":"ya29.should-never-leak","refresh_token":"1//should-never-leak"}"""
        server.enqueue(MockResponse().setResponseCode(400).setBody(suspiciousBody))

        var thrown: Throwable? = null
        try {
            service().exchange("bad-code", "verifier-123")
        } catch (e: Throwable) {
            thrown = e
        } finally {
            root.detachAppender(appender)
            root.level = originalLevel
        }

        assertThat(thrown).isInstanceOf(IllegalStateException::class.java)
        val loggedText = appender.list.joinToString("\n") { it.formattedMessage + it.throwableProxy?.message.orEmpty() }
        assertThat(loggedText).doesNotContain("ya29.should-never-leak").doesNotContain("1//should-never-leak")
        // Walk the whole cause chain's messages, not just the top one -- a wrapped exception
        // could otherwise smuggle the body through a nested cause.
        val messages = generateSequence(thrown) { it.cause }.map { it.message.orEmpty() }.joinToString("\n")
        assertThat(messages).doesNotContain("ya29.should-never-leak").doesNotContain("1//should-never-leak")
    }

    /** B8: one refresh per scan, not one per Google GET (and per retry of each). */
    @Test
    fun `a scan's token source refreshes once and reuses the token until shortly before it expires`() {
        val tenantId = UUID.randomUUID()
        whenever(credentials.refreshToken(tenantId)).thenReturn("1//stored-refresh-token")
        server.enqueue(MockResponse().setResponseCode(200).setBody(tokenResponseBody(accessToken = "ya29.first")))
        server.enqueue(MockResponse().setResponseCode(200).setBody(tokenResponseBody(accessToken = "ya29.second")))
        var now = java.time.Instant.parse("2026-09-27T10:00:00Z")

        val source = service().accessTokenSource(tenantId) { now }
        assertThat((1..50).map { source() }.toSet()).containsExactly("ya29.first")
        assertThat(server.requestCount).isEqualTo(1)

        // expires_in is 3599s; five minutes before that, it is refreshed.
        now = now.plusSeconds(3599 - 299)
        assertThat(source()).isEqualTo("ya29.second")
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun `a token response without expires_in is never reused`() {
        val tenantId = UUID.randomUUID()
        whenever(credentials.refreshToken(tenantId)).thenReturn("1//stored-refresh-token")
        repeat(2) { server.enqueue(MockResponse().setResponseCode(200).setBody("""{"access_token":"ya29.x","token_type":"Bearer"}""")) }

        val source = service().accessTokenSource(tenantId)
        source(); source()
        assertThat(server.requestCount).isEqualTo(2)
    }

    /** D3: a refused grant is told apart from Google being down, so monitoring can retry the
     *  second within hours and leave the first alone for a week. */
    @Test
    fun `a refresh refused with invalid_grant is a rejected credential, a 5xx is not`() {
        val tenantId = UUID.randomUUID()
        whenever(credentials.refreshToken(tenantId)).thenReturn("1//stored-refresh-token")
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"invalid_grant"}"""))
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"invalid_grant"}"""))
        server.enqueue(MockResponse().setResponseCode(503))

        assertThatThrownBy { service().accessToken(tenantId) }.isInstanceOf(GoogleCredentialRejectedException::class.java)
        assertThatThrownBy { service().accessToken(tenantId) }.isInstanceOf(GoogleCredentialRejectedException::class.java)
        assertThatThrownBy { service().accessToken(tenantId) }.isNotInstanceOf(GoogleCredentialRejectedException::class.java)
    }

    /**
     * 2026-10-10 audit: `invalid_client` / `unauthorized_client` mean OUR client id or secret is
     * wrong. Read as a revoked grant, that failed every tenant as AUTH_FAILED -- "reconnect" --
     * and parked monitoring for a week, over something only the operator can fix. Only
     * `invalid_grant` is the customer's grant being gone. (This test used to assert the opposite
     * for `unauthorized_client`; the audit found that behaviour wrong.)
     */
    @Test
    fun `a refresh refused because of our own client configuration is not the customer's rejected grant`() {
        val tenantId = UUID.randomUUID()
        whenever(credentials.refreshToken(tenantId)).thenReturn("1//stored-refresh-token")
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"invalid_client","error_description":"The OAuth client was not found."}"""))
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"unauthorized_client"}"""))

        repeat(2) {
            assertThatThrownBy { service().accessToken(tenantId) }
                .isInstanceOf(OAuthClientConfigurationException::class.java)
                .isNotInstanceOf(GoogleCredentialRejectedException::class.java)
                .hasMessageNotContaining("not found")
        }
    }

    /**
     * 2026-10-10 audit: a 5xx/429 from the token endpoint during a mid-scan refresh threw a plain
     * IllegalStateException, which the Google client's retry does not retry -- one blip failed
     * the whole scan. It is now the same retryable failure a 5xx from Directory is.
     */
    @Test
    fun `a token endpoint 5xx, 429 or network failure is retryable`() {
        val tenantId = UUID.randomUUID()
        whenever(credentials.refreshToken(tenantId)).thenReturn("1//stored-refresh-token")
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setResponseCode(429))
        server.enqueue(MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AT_START))

        repeat(3) {
            assertThatThrownBy { service().accessToken(tenantId) }.isInstanceOf(RetryableGoogleException::class.java)
        }
    }

    /** End to end with the Google client: the blip is retried inside the same GET's backoff. */
    @Test
    fun `a token refresh blip mid-scan is retried by the Google client, not fatal`() {
        val tenantId = UUID.randomUUID()
        whenever(credentials.refreshToken(tenantId)).thenReturn("1//stored-refresh-token")
        server.enqueue(MockResponse().setResponseCode(502))
        server.enqueue(MockResponse().setResponseCode(200).setBody(tokenResponseBody(accessToken = "ya29.after-blip")))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"users":[]}"""))

        val google = com.licencereclaim.google.HttpGoogleWorkspaceClient(
            restClient = RestClient.builder().build(),
            accessToken = service().accessTokenSource(tenantId),
            customerId = "C123",
            adminBaseUrl = server.url("").toString().trimEnd('/'),
            maxAttempts = 3,
            baseBackoffMs = 5L,
        )

        assertThat(google.listUsers()).isEmpty()
        assertThat(server.requestCount).isEqualTo(3)
    }

    @Test
    fun `no stored refresh token is a rejected credential too`() {
        assertThatThrownBy { service().accessToken(UUID.randomUUID()) }.isInstanceOf(GoogleCredentialRejectedException::class.java)
    }

    @Test
    fun `a failed refresh never lets the token endpoint's response body reach a log line or an exception message`() {
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        val root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger
        // Item 6 of the batch-2 fix wave: logback's default root level is INFO, which the
        // appender never sees past -- a log.debug/trace call carrying a credential would pass
        // this guard silently. Forcing TRACE for the duration of the test (restored below)
        // means the guard actually observes every level a log statement could use.
        val originalLevel = root.level
        root.level = Level.TRACE
        root.addAppender(appender)

        val tenantId = UUID.randomUUID()
        whenever(credentials.refreshToken(tenantId)).thenReturn("1//stored-refresh-token")
        val suspiciousBody = """{"error":"invalid_grant","access_token":"ya29.should-never-leak-either"}"""
        server.enqueue(MockResponse().setResponseCode(400).setBody(suspiciousBody))

        var thrown: Throwable? = null
        try {
            service().accessToken(tenantId)
        } catch (e: Throwable) {
            thrown = e
        } finally {
            root.detachAppender(appender)
            root.level = originalLevel
        }

        assertThat(thrown).isInstanceOf(IllegalStateException::class.java)
        val loggedText = appender.list.joinToString("\n") { it.formattedMessage + it.throwableProxy?.message.orEmpty() }
        assertThat(loggedText).doesNotContain("ya29.should-never-leak-either").doesNotContain("1//stored-refresh-token")
        val messages = generateSequence(thrown) { it.cause }.map { it.message.orEmpty() }.joinToString("\n")
        assertThat(messages).doesNotContain("ya29.should-never-leak-either").doesNotContain("1//stored-refresh-token")
    }

    @Test
    fun `TokenResponse toString redacts the access and refresh tokens`() {
        val token = TokenResponse(
            accessToken = "ya29.must-not-appear",
            refreshToken = "1//must-not-appear",
            googleCustomerId = "C01234567",
            adminEmail = "admin@example.com",
            primaryDomain = "example.com",
            grantedScopes = GoogleOAuthService.SCOPES,
        )

        val rendered = token.toString()

        assertThat(rendered).doesNotContain("ya29.must-not-appear")
        assertThat(rendered).doesNotContain("1//must-not-appear")
        assertThat(rendered).contains("<redacted>")
        assertThat(rendered).contains("C01234567")
    }

    // ---- revoke (disconnect) ----

    @Test
    fun `revoke sends the stored refresh token to Google's revoke endpoint and reports success`() {
        val tenantId = UUID.randomUUID()
        whenever(credentials.refreshToken(tenantId)).thenReturn("refresh-token/with+odd=chars")
        server.enqueue(MockResponse().setResponseCode(200))

        assertThat(service().revoke(tenantId)).isTrue()

        val request = server.takeRequest()
        assertThat(request.method).isEqualTo("POST")
        assertThat(request.path).isEqualTo("/revoke")
        // Form-encoded, so a token containing '+', '/' or '=' arrives intact rather than being
        // truncated at the first '='.
        assertThat(request.body.readUtf8()).isEqualTo("token=refresh-token%2Fwith%2Bodd%3Dchars")
    }

    @Test
    fun `a revoke Google declines is reported as not revoked, never as success`() {
        val tenantId = UUID.randomUUID()
        whenever(credentials.refreshToken(tenantId)).thenReturn("already-dead-token")
        // Google answers an already-invalid token with 400 invalid_token.
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"invalid_token"}"""))

        assertThat(service().revoke(tenantId)).isFalse()
    }

    @Test
    fun `an unreachable Google is reported as not revoked, and does not throw`() {
        val tenantId = UUID.randomUUID()
        whenever(credentials.refreshToken(tenantId)).thenReturn("some-token")
        server.shutdown() // nothing is listening any more

        // Must not throw: the caller still has to delete the data, and an exception here would
        // strand it against the customer's request.
        assertThat(service().revoke(tenantId)).isFalse()
    }

    @Test
    fun `revoke with no stored token makes no call at all`() {
        val tenantId = UUID.randomUUID()
        whenever(credentials.refreshToken(tenantId)).thenReturn(null)

        assertThat(service().revoke(tenantId)).isFalse()
        assertThat(server.requestCount).isZero()
    }

    /** A stored token that no longer decrypts cannot be revoked here; the disconnect must still
     *  delete the data the admin asked to erase (2026-10-25 audit). */
    @Test
    fun `revoke of a token that cannot be read reports false rather than throwing`() {
        val tenantId = UUID.randomUUID()
        whenever(credentials.refreshToken(tenantId)).thenThrow(IllegalStateException("stored value was written under key 9, which is not configured"))

        assertThat(service().revoke(tenantId)).isFalse()
        assertThat(server.requestCount).isZero()
    }
}
