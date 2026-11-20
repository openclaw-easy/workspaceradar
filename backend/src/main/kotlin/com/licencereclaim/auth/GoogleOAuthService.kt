package com.licencereclaim.auth

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.google.GoogleCredentialRejectedException
import com.licencereclaim.google.GoogleCustomerIdResolver
import com.licencereclaim.google.RetryableGoogleException
import com.licencereclaim.persistence.CredentialRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestClient
import org.springframework.web.util.UriComponentsBuilder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID

/**
 * What the exchange hands back once Google's token endpoint has answered. Deliberately NOT a
 * plain data class `toString` -- the default would print [accessToken] and [refreshToken] in
 * full, and this value crosses log lines, debuggers and exception messages just as easily as
 * any other object. [toString] is overridden below to redact both.
 */
data class TokenResponse(
    val accessToken: String,
    val refreshToken: String?,
    val googleCustomerId: String,
    val adminEmail: String,
    val primaryDomain: String,
    val grantedScopes: List<String>,
) {
    override fun toString(): String =
        "TokenResponse(accessToken=<redacted>, refreshToken=${if (refreshToken != null) "<redacted>" else "null"}, " +
            "googleCustomerId=$googleCustomerId, adminEmail=$adminEmail, primaryDomain=$primaryDomain, " +
            "grantedScopes=$grantedScopes)"
}

/**
 * The authorization-code flow against Google's OAuth endpoints, scoped to exactly the
 * *sensitive* scopes in [SCOPES] -- never a Gmail/Drive/Calendar *content* scope, which would
 * move this product into the annual CASA assessment tier ($500-$4,500/yr) without anyone
 * deciding to spend that money. See CLAUDE.md section 3 and [OAuthScopeTest].
 *
 * `apps.licensing` has no read-only variant, so the read/write scope is requested because
 * Google offers nothing narrower -- but no code path in this application ever calls a
 * mutating licensing (or any other Google resource) endpoint;
 * [com.licencereclaim.ArchitectureTest] fails the build if one appears.
 *
 * Nothing in this class puts the refresh token, the access token, or [clientSecret] into a
 * log line, an exception message, or a `toString`. [accessToken] deliberately does not cache
 * the token it returns -- a per-call fetch is the correct tradeoff for this batch; caching is
 * a later optimisation and a stale-token bug waiting to happen.
 *
 * The Google customer id has no standard OIDC claim. [HttpGoogleWorkspaceClient] passes it
 * straight into the Directory call as `?customer=` and the Licensing call as `?customerId=`,
 * both of which expect Google's real `C...` id -- a domain is a different parameter on those
 * endpoints entirely, and a Workspace customer can own more than one domain, so keying a
 * tenant on a domain would both break the first real scan and silently split one paying
 * customer into several tenants. [exchange] therefore resolves it through [customerIdResolver]
 * -- see [GoogleCustomerIdResolver]'s KDoc both for the mechanism (one extra GET, to the
 * consenting admin's own Directory record, covered by `admin.directory.user.readonly` already
 * in [SCOPES] -- no new scope, no budget decision) and for why that call lives in the `google`
 * package rather than here: keeping any Google-host-calling code in a class that also POSTs to
 * a different host (the token endpoint, below) is exactly the shape
 * [com.licencereclaim.ArchitectureTest]'s mutating-call guard cannot see through, since that
 * guard is textual and file-scoped. The `hd` (hosted domain) claim on the ID token is used for
 * [TokenResponse.primaryDomain] only -- it is what that claim actually is, not a stand-in for
 * the customer id.
 *
 * If the Directory lookup fails, [exchange] throws rather than falling back to the domain: a
 * tenant keyed on the wrong value is worse than a failed connect, since it would look fine
 * right up until its first scan.
 *
 * [exchange] also checks the granted scopes against [SCOPES] and throws
 * [PartialScopeGrantException] on a shortfall -- deliberately *before* calling
 * [customerIdResolver], not afterward in [OAuthController]. `admin.directory.user.readonly` is
 * both the scope [customerIdResolver] itself needs and the one a cautious admin is most likely
 * to decline; checking only after `exchange` returns would mean that exact case never reaches
 * the check, because the Directory lookup fails first with an unrelated error. See
 * [PartialScopeGrantException]'s KDoc.
 */
@Service
class GoogleOAuthService(
    private val restClient: RestClient,
    private val credentials: CredentialRepository,
    private val customerIdResolver: GoogleCustomerIdResolver,
    @Value("\${licencereclaim.oauth.client-id}") private val clientId: String,
    @Value("\${licencereclaim.oauth.client-secret}") private val clientSecret: String,
    @Value("\${licencereclaim.oauth.redirect-uri}") private val redirectUri: String,
    private val tokenEndpoint: String = "https://oauth2.googleapis.com/token",
    private val revokeEndpoint: String = "https://oauth2.googleapis.com/revoke",
    /**
     * Google's consent screen. A property only so the local end-to-end harness (docs/E2E.md) can point the incremental grant
     * at its consent stand-in; nothing in production sets it, so it is always Google's.
     */
    @Value("\${licencereclaim.oauth.authorization-endpoint:$AUTHORIZATION_ENDPOINT}") private val authorizationEndpoint: String = AUTHORIZATION_ENDPOINT,
) {
    private val json = ObjectMapper()
    private val log = LoggerFactory.getLogger(GoogleOAuthService::class.java)

    init {
        // Item 6 of the batch-2 fix wave: postForm below hands the client secret and the
        // refresh token to RestClient as a raw String body, which DefaultRestClient logs in
        // full at DEBUG ("Writing [...] as ... with StringHttpMessageConverter") -- a
        // credential leak GoogleOAuthServiceTest's own log-leak guard could not see until that
        // guard's appender was fixed to actually capture DEBUG/TRACE (it previously only saw
        // INFO and above). Pinned here, in code, rather than relying solely on the
        // application.yml entry that backs this up: that entry only takes effect inside a real
        // Spring context, and GoogleOAuthServiceTest (like this class's own KDoc insists)
        // constructs this service directly with no Spring context at all.
        silenceRestClientBodyLogging()
    }

    /**
     * `access_type=offline` and `prompt=consent` are both required, together, for Google to
     * issue a refresh token on every consent -- including a repeat one. Without them a
     * returning admin re-authorizing after revoking access would get an access token only,
     * and every later silent scan would fail with no refresh token to fall back on.
     *
     * `include_granted_scopes=true` requests no new scope: it only folds into the new token what
     * this admin already granted the app. Without it, a sign-in after the incremental grant
     * ([grantUrl]) would store a refresh token without the directory write scope, and the app
     * would ask again for a permission the admin had already given.
     */
    fun authorizationUrl(state: String, codeChallenge: String): String =
        UriComponentsBuilder.fromHttpUrl(authorizationEndpoint)
            .queryParam("client_id", clientId)
            .queryParam("redirect_uri", redirectUri)
            .queryParam("response_type", "code")
            .queryParam("scope", SCOPES.joinToString(" "))
            .queryParam("include_granted_scopes", "true")
            .queryParam("access_type", "offline")
            .queryParam("prompt", "consent")
            .queryParam("state", state)
            .queryParam("code_challenge", codeChallenge)
            .queryParam("code_challenge_method", "S256")
            .build()
            .encode()
            .toUriString()

    /**
     * The incremental grant (agent spec §4.5, settings audit spec §5): the connect set plus [feature]'s scopes with
     * `include_granted_scopes=true`, so Google shows the admin only the scopes they have not granted, and `login_hint` so the
     * consent lands on the account whose credential we hold. The connect screen never uses this. For
     * [GrantFeature.DIRECTORY_WRITE] the scope list is exactly what it was before features existed.
     */
    fun grantUrl(state: String, codeChallenge: String, loginHint: String, feature: GrantFeature = GrantFeature.DIRECTORY_WRITE): String =
        UriComponentsBuilder.fromHttpUrl(authorizationEndpoint)
            .queryParam("client_id", clientId)
            .queryParam("redirect_uri", redirectUri)
            .queryParam("response_type", "code")
            .queryParam("scope", (OAuthScopes.SENSITIVE + feature.scopes).joinToString(" "))
            .queryParam("include_granted_scopes", "true")
            .queryParam("login_hint", loginHint)
            .queryParam("access_type", "offline")
            .queryParam("prompt", "consent")
            .queryParam("state", state)
            .queryParam("code_challenge", codeChallenge)
            .queryParam("code_challenge_method", "S256")
            .build()
            .encode()
            .toUriString()

    /**
     * [codeVerifier] is the PKCE secret whose S256 hash [authorizationUrl] sent as
     * `code_challenge`; it lives only in the session that started the flow. A `code` lifted
     * from a proxy or access log is useless without it, even to someone who can also mint a
     * valid `state` in a session of their own.
     *
     * **A grant we refuse is revoked at Google.** Once the token endpoint answers, the
     * consenting account has authorised this app at Google whether or not we go on to accept
     * it. If we then refuse (a partial grant, a consumer account, not a super admin, a failed
     * Directory lookup), dropping the tokens would leave the app listed as authorised on an
     * account we turned away. So every refusal after that point revokes -- except when that
     * same account already holds a tenant's stored grant: Google revokes per user and client,
     * so revoking here would also kill the grant a connected tenant's scans depend on.
     */
    fun exchange(code: String, codeVerifier: String): TokenResponse {
        val body = postForm(
            "grant_type" to "authorization_code",
            "code" to code,
            "code_verifier" to codeVerifier,
            "client_id" to clientId,
            "client_secret" to clientSecret,
            "redirect_uri" to redirectUri,
        )
        val accessToken = body.requiredText("access_token")
        val refreshToken = body["refresh_token"].textOrNull()
        val grantedToken = refreshToken ?: accessToken
        var consentingEmail: String? = null
        try {
            val idToken = body.requiredText("id_token")
            val grantedScopes = body["scope"].textOrNull()?.split(" ")?.filter { it.isNotBlank() } ?: emptyList()
            val claims = decodeIdTokenClaims(idToken)
            consentingEmail = claims.email

            // Before anything else touches Google again: admin.directory.user.readonly is the
            // scope customerIdResolver itself depends on, and the single scope a cautious admin
            // is most likely to decline ("see all your users"). Checking here, before that call,
            // is what lets a partial grant surface as a clear message rather than as a 403 from
            // deep inside the resolver -- see PartialScopeGrantException's KDoc.
            val missingScopes = SCOPES.toSet() - OAuthScopes.OPTIONAL - OAuthScopes.normaliseGranted(grantedScopes)
            if (missingScopes.isNotEmpty()) throw PartialScopeGrantException(missingScopes)

            // Every Workspace account carries `hd`; a consumer (@gmail.com) account never does,
            // and has no Directory, licences or usage reports to read.
            val hostedDomain = claims.hostedDomain ?: throw NotWorkspaceAccountException()

            val googleCustomerId = customerIdResolver.resolve(accessToken, claims.email)
            return TokenResponse(
                accessToken = accessToken,
                refreshToken = refreshToken,
                googleCustomerId = googleCustomerId,
                adminEmail = claims.email,
                primaryDomain = hostedDomain,
                grantedScopes = grantedScopes,
            )
        } catch (e: Exception) {
            val email = consentingEmail
            if (email == null || !credentials.holdsGrantFor(email)) revokeToken(grantedToken)
            throw e
        }
    }

    /** Silent refresh: no second consent screen, and the result is never cached in a field. */
    fun accessToken(tenantId: UUID): String = refresh(tenantId).first

    /**
     * The access-token supplier for one scan (audit B8). A scan used to call [accessToken] for
     * every Google GET and every retry of one -- a token-endpoint POST, a DB read and a decrypt
     * each time, hundreds per scan. This one refreshes once and reuses the token until
     * [REFRESH_MARGIN] before Google's `expires_in`. It lives only as long as the scan holding
     * it; nothing is cached on this singleton. A response without `expires_in` is never reused.
     */
    fun accessTokenSource(tenantId: UUID, now: () -> Instant = Instant::now): () -> String {
        var cached: Pair<String, Instant>? = null
        val lock = Any()
        return {
            synchronized(lock) {
                val current = cached
                if (current != null && now().isBefore(current.second)) {
                    current.first
                } else {
                    val (token, expiresIn) = refresh(tenantId)
                    cached = expiresIn?.let { token to now().plusSeconds(it).minus(REFRESH_MARGIN) }
                    token
                }
            }
        }
    }

    private fun refresh(tenantId: UUID): Pair<String, Long?> {
        val refreshToken = credentials.refreshToken(tenantId)
            ?: throw GoogleCredentialRejectedException("no stored refresh token for tenant $tenantId")
        val body = postForm(
            "grant_type" to "refresh_token",
            "refresh_token" to refreshToken,
            "client_id" to clientId,
            "client_secret" to clientSecret,
        )
        return body.requiredText("access_token") to body["expires_in"]?.takeIf { it.canConvertToLong() }?.asLong()
    }

    /**
     * Revokes this tenant's grant at Google, so the stored refresh token -- and every access
     * token derived from it -- stops working. Used by disconnect, before the tenant's data is
     * deleted: deleting only our copy would leave the app still authorised in the customer's
     * Admin console, which is not what "disconnect" means to them.
     *
     * **This withdraws OUR access; it changes nothing in the customer's Workspace.** It posts to
     * `oauth2.googleapis.com`, the one Google host `ArchitectureTest`'s mutating-call guard
     * deliberately permits (the token exchange already lives there). No Directory, Licensing or
     * Reports endpoint is touched.
     *
     * Returns false rather than throwing when Google declines or is unreachable, because the
     * caller must still delete the data -- a failed revoke must never strand a customer's data
     * here against their request. The caller reports the outcome, so the admin knows to remove
     * the app in their Admin console if Google did not confirm. Google answers an
     * already-invalid token with 400, which is also false: nothing was confirmed revoked by
     * this call, and saying otherwise would be a claim we cannot evidence.
     */
    fun revoke(tenantId: UUID): Boolean {
        val refreshToken = try {
            credentials.refreshToken(tenantId)
        } catch (e: Exception) {
            // A row that no longer decrypts (a retired key dropped from the configuration, a
            // tampered row) cannot be revoked here; the admin is told to remove the app at
            // Google. It must not stop the delete the admin asked for (2026-10-25 audit).
            log.warn("stored grant of tenant {} cannot be read ({}); not revoked at Google", tenantId, e.javaClass.simpleName)
            null
        } ?: return false
        return revokeToken(refreshToken)
    }

    /**
     * Revokes one token at Google: a refresh token, or an access token (which revokes the
     * grant behind it). Best effort, with [revoke]'s contract: false rather than throwing.
     */
    fun revokeToken(token: String): Boolean {
        return try {
            val status = restClient.post()
                .uri(revokeEndpoint)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .body("token=${URLEncoder.encode(token, StandardCharsets.UTF_8)}")
                .exchange { _, response -> response.statusCode.value() } ?: 0
            status in 200..299
        } catch (e: Exception) {
            // Deliberately no message detail: a transport exception can carry the request.
            false
        }
    }

    // ---- token endpoint plumbing ----

    /**
     * One POST to the token endpoint. How a failure is classified decides who is told what:
     *
     *  - 400/401 with `invalid_grant`: the customer's grant is gone ([GoogleCredentialRejectedException],
     *    the scan says "reconnect"). Any other 400/401 -- `invalid_client`, `unauthorized_client` --
     *    is our own client's configuration ([OAuthClientConfigurationException], logged at error;
     *    2026-10-10 audit: it used to read as every tenant's grant revoked).
     *  - 429, 5xx, or no response at all: Google or the network blinking. A
     *    [RetryableGoogleException], so a refresh mid-scan -- it runs inside the Google client's
     *    GET -- is retried within [com.licencereclaim.google.GoogleRetry]'s bounded budget like any
     *    other 5xx, instead of failing the whole scan (2026-10-10 audit).
     *
     * The status and Google's bare error code are reported; the body never is -- a failed grant
     * can echo back request fields Google chooses to include, and this class takes no chances.
     */
    private fun postForm(vararg params: Pair<String, String>): JsonNode {
        val formBody = params.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, StandardCharsets.UTF_8)}" }
        val (status, responseBody) = try {
            restClient.post()
                .uri(tokenEndpoint)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .body(formBody)
                .exchange { _, response ->
                    response.statusCode.value() to response.body.readBytes().toString(Charsets.UTF_8)
                } ?: (0 to "")
        } catch (e: ResourceAccessException) {
            // No message: a transport exception can carry the request, and the request carries secrets.
            throw RetryableGoogleException("Google token endpoint unreachable")
        }
        if (status == 400 || status == 401) {
            val error = tokenErrorCode(responseBody)
            if (error == "invalid_grant") throw GoogleCredentialRejectedException("Google token endpoint returned HTTP $status (invalid_grant)")
            log.error("Google token endpoint refused this app's OAuth client: HTTP {} ({})", status, error ?: "no error code")
            throw OAuthClientConfigurationException("Google token endpoint returned HTTP $status (${error ?: "no error code"})")
        }
        if (status == 429 || status >= 500 || status == 0) throw RetryableGoogleException("Google token endpoint returned HTTP $status")
        if (status !in 200..299) throw IllegalStateException("Google token endpoint returned HTTP $status")
        return try {
            json.readTree(responseBody)
        } catch (e: Exception) {
            throw IllegalStateException("Google token endpoint returned an unparseable response", e)
        }
    }

    /** OAuth's `error` code from a refusal body (RFC 6749 §5.2), only when it is a bare identifier. */
    private fun tokenErrorCode(body: String): String? =
        runCatching { json.readTree(body)?.get("error").textOrNull() }.getOrNull()?.takeIf { it.matches(OAUTH_ERROR_CODE) }

    private data class IdTokenClaims(val email: String, val hostedDomain: String?)

    private fun decodeIdTokenClaims(idToken: String): IdTokenClaims {
        val parts = idToken.split(".")
        require(parts.size == 3) { "malformed id token" }
        val payload = try {
            json.readTree(base64UrlDecode(parts[1]))
        } catch (e: Exception) {
            throw IllegalStateException("id token payload could not be parsed", e)
        }
        val email = payload["email"].textOrNull() ?: throw IllegalStateException("id token missing 'email' claim")
        return IdTokenClaims(email = email, hostedDomain = payload["hd"].textOrNull())
    }

    private fun base64UrlDecode(value: String): ByteArray {
        val padded = value + "=".repeat((4 - value.length % 4) % 4)
        return Base64.getUrlDecoder().decode(padded)
    }

    private fun JsonNode?.textOrNull(): String? = this?.takeIf { !it.isNull }?.asText()?.takeIf { it.isNotBlank() }

    private fun JsonNode.requiredText(field: String): String =
        this[field].textOrNull() ?: throw IllegalStateException("Google token response missing '$field'")

    /**
     * See the `init` block above. The log line reads "...with StringHttpMessageConverter",
     * but that is only the *converter's* `toString()` embedded in the message text -- the
     * `Log` instance that actually emits it belongs to [org.springframework.web.client.DefaultRestClient]
     * itself (confirmed against the shipped `spring-web` jar: `DefaultRestClient`'s static
     * initializer calls `LogFactory.getLog(DefaultRestClient.class)`), which is the logger
     * pinned here. Guarded with an `is` check rather than assuming logback: if some other
     * SLF4J binding is ever on the classpath, this silently does nothing instead of a
     * `ClassCastException` on startup.
     */
    private fun silenceRestClientBodyLogging() {
        val restClientLogger = org.slf4j.LoggerFactory
            .getLogger("org.springframework.web.client.DefaultRestClient")
        if (restClientLogger is ch.qos.logback.classic.Logger) {
            restClientLogger.level = ch.qos.logback.classic.Level.INFO
        }
    }

    companion object {
        /** A fresh PKCE verifier: 32 random bytes, base64url, 43 characters (RFC 7636 §4.1). */
        fun newCodeVerifier(): String {
            val bytes = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }

        /** The S256 `code_challenge` for [verifier] (RFC 7636 §4.2). */
        fun codeChallenge(verifier: String): String {
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        }

        /** How long before Google's stated expiry a scan's cached token is refreshed anyway. */
        val REFRESH_MARGIN: Duration = Duration.ofMinutes(5)

        /**
         * Only *sensitive* OAuth scopes, never a restricted one: Admin SDK Directory (read-only),
         * Admin SDK Reports (read-only, audit and usage), the Enterprise License Manager, the
         * optional Gemini audit scope, and the standard OIDC scopes that identify the consenting
         * admin ([OAuthScopeTest] pins the exact list). No Gmail, Drive or
         * Calendar *content* scope may be added here without an explicit budget decision --
         * see the class KDoc and CLAUDE.md section 3. [OAuthScopeTest] is the tripwire.
         *
         * The literal strings live in [OAuthScopes], not here -- see that file's KDoc for why:
         * it keeps the token exchange below and these scope identifiers from tripping
         * [com.licencereclaim.ArchitectureTest]'s guard against a file that both names a
         * Google API host and performs a write-shaped call.
         */
        val SCOPES = OAuthScopes.SENSITIVE

        const val AUTHORIZATION_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
        private val OAUTH_ERROR_CODE = Regex("[a-z_]{1,64}")
    }
}
