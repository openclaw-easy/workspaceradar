package com.licencereclaim.auth

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.licencereclaim.persistence.CredentialRepository
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.assertj.core.api.Assertions.assertThat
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
import java.util.Base64
import java.util.UUID

/**
 * Exercises [GoogleOAuthService] against a local [MockWebServer] standing in for
 * `oauth2.googleapis.com` -- no test in this class, or anywhere else in the suite, reaches
 * the real Google.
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

    private fun service(tokenEndpoint: String = server.url("/token").toString()) = GoogleOAuthService(
        restClient = RestClient.builder().build(),
        credentials = credentials,
        clientId = "client-id-123",
        clientSecret = "super-secret-value",
        redirectUri = "https://app.example.com/oauth2/callback",
        tokenEndpoint = tokenEndpoint,
    )

    private fun fakeIdToken(email: String, hostedDomain: String?): String {
        val header = base64Url("""{"alg":"none","typ":"JWT"}""")
        val payloadJson = buildString {
            append("""{"email":"$email"""")
            if (hostedDomain != null) append(""","hd":"$hostedDomain"""")
            append("}")
        }
        val payload = base64Url(payloadJson)
        return "$header.$payload.unsigned"
    }

    private fun base64Url(value: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray())

    private fun tokenResponseBody(
        accessToken: String = "ya29.access-token-value",
        refreshToken: String? = "1//refresh-token-value",
        idToken: String = fakeIdToken("admin@example.com", "example.com"),
        scope: String = GoogleOAuthService.SCOPES.joinToString(" "),
    ): String {
        val refreshField = if (refreshToken != null) """"refresh_token":"$refreshToken",""" else ""
        return """{"access_token":"$accessToken",$refreshField"id_token":"$idToken","scope":"$scope","expires_in":3599,"token_type":"Bearer"}"""
    }

    // ---- authorization URL ----

    @Test
    fun `the authorization url requests offline access and forced consent`() {
        val url = service().authorizationUrl("state-abc-123")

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
    }

    // ---- authorization-code exchange ----

    @Test
    fun `an authorization code is exchanged for tokens`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(tokenResponseBody()))

        val token = service().exchange("auth-code-xyz")

        assertThat(token.accessToken).isEqualTo("ya29.access-token-value")
        assertThat(token.refreshToken).isEqualTo("1//refresh-token-value")
        assertThat(token.adminEmail).isEqualTo("admin@example.com")
        assertThat(token.primaryDomain).isEqualTo("example.com")
        assertThat(token.googleCustomerId).isEqualTo("example.com")
        assertThat(token.grantedScopes).containsExactlyInAnyOrderElementsOf(GoogleOAuthService.SCOPES)

        val request = server.takeRequest()
        assertThat(request.method).isEqualTo("POST")
        val requestBody = request.body.readUtf8()
        assertThat(requestBody).contains("grant_type=authorization_code")
        assertThat(requestBody).contains("code=auth-code-xyz")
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
    }

    // ---- no secret ever reaches a log line ----

    @Test
    fun `no token or secret reaches a log line`() {
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        val root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger
        root.addAppender(appender)

        val tenantId = UUID.randomUUID()
        whenever(credentials.refreshToken(any())).thenReturn("1//stored-refresh-token")
        server.enqueue(MockResponse().setResponseCode(200).setBody(tokenResponseBody()))
        server.enqueue(MockResponse().setResponseCode(200).setBody(tokenResponseBody(accessToken = "ya29.second-token")))

        try {
            val oauth = service()
            oauth.exchange("auth-code-xyz")
            oauth.accessToken(tenantId)
        } finally {
            root.detachAppender(appender)
        }

        val loggedText = appender.list.joinToString("\n") { it.formattedMessage + it.throwableProxy?.message.orEmpty() }
        assertThat(loggedText).doesNotContain("ya29.access-token-value")
        assertThat(loggedText).doesNotContain("ya29.second-token")
        assertThat(loggedText).doesNotContain("1//refresh-token-value")
        assertThat(loggedText).doesNotContain("1//stored-refresh-token")
        assertThat(loggedText).doesNotContain("super-secret-value")
    }

    @Test
    fun `TokenResponse toString redacts the access and refresh tokens`() {
        val token = TokenResponse(
            accessToken = "ya29.must-not-appear",
            refreshToken = "1//must-not-appear",
            googleCustomerId = "example.com",
            adminEmail = "admin@example.com",
            primaryDomain = "example.com",
            grantedScopes = GoogleOAuthService.SCOPES,
        )

        val rendered = token.toString()

        assertThat(rendered).doesNotContain("ya29.must-not-appear")
        assertThat(rendered).doesNotContain("1//must-not-appear")
        assertThat(rendered).contains("<redacted>")
        assertThat(rendered).contains("example.com")
    }
}
