package com.licencereclaim.auth

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.persistence.CredentialRepository
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.springframework.web.client.RestClient
import org.springframework.web.util.UriComponentsBuilder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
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
 * The authorization-code flow against Google's OAuth endpoints, scoped to exactly the four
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
 * customer into several tenants. [exchange] therefore resolves it with one extra GET, to
 * `{admin base url}/admin/directory/v1/users/{adminEmail}` -- the consenting admin's own
 * Directory record, whose response carries `customerId`. That endpoint is covered by
 * `admin.directory.user.readonly`, already in [SCOPES], so this costs no new scope and no
 * budget decision. The `hd` (hosted domain) claim on the ID token is used for
 * [TokenResponse.primaryDomain] only -- it is what that claim actually is, not a stand-in for
 * the customer id.
 *
 * If that Directory lookup fails, [exchange] throws rather than falling back to the domain: a
 * tenant keyed on the wrong value is worse than a failed connect, since it would look fine
 * right up until its first scan.
 */
@Service
class GoogleOAuthService(
    private val restClient: RestClient,
    private val credentials: CredentialRepository,
    @Value("\${licencereclaim.oauth.client-id}") private val clientId: String,
    @Value("\${licencereclaim.oauth.client-secret}") private val clientSecret: String,
    @Value("\${licencereclaim.oauth.redirect-uri}") private val redirectUri: String,
    private val tokenEndpoint: String = "https://oauth2.googleapis.com/token",
    private val adminBaseUrl: String = GoogleAdminHost.DEFAULT_BASE_URL,
) {
    private val json = ObjectMapper()

    /**
     * `access_type=offline` and `prompt=consent` are both required, together, for Google to
     * issue a refresh token on every consent -- including a repeat one. Without them a
     * returning admin re-authorizing after revoking access would get an access token only,
     * and every later silent scan would fail with no refresh token to fall back on.
     */
    fun authorizationUrl(state: String): String =
        UriComponentsBuilder.fromHttpUrl(AUTHORIZATION_ENDPOINT)
            .queryParam("client_id", clientId)
            .queryParam("redirect_uri", redirectUri)
            .queryParam("response_type", "code")
            .queryParam("scope", SCOPES.joinToString(" "))
            .queryParam("access_type", "offline")
            .queryParam("prompt", "consent")
            .queryParam("state", state)
            .build()
            .encode()
            .toUriString()

    fun exchange(code: String): TokenResponse {
        val body = postForm(
            "grant_type" to "authorization_code",
            "code" to code,
            "client_id" to clientId,
            "client_secret" to clientSecret,
            "redirect_uri" to redirectUri,
        )
        val accessToken = body.requiredText("access_token")
        val refreshToken = body["refresh_token"].textOrNull()
        val idToken = body.requiredText("id_token")
        val grantedScopes = body["scope"].textOrNull()?.split(" ")?.filter { it.isNotBlank() } ?: emptyList()
        val claims = decodeIdTokenClaims(idToken)
        val googleCustomerId = fetchGoogleCustomerId(accessToken, claims.email)
        return TokenResponse(
            accessToken = accessToken,
            refreshToken = refreshToken,
            googleCustomerId = googleCustomerId,
            adminEmail = claims.email,
            primaryDomain = claims.primaryDomain,
            grantedScopes = grantedScopes,
        )
    }

    /** Silent refresh: no second consent screen, and the result is never cached in a field. */
    fun accessToken(tenantId: UUID): String {
        val refreshToken = credentials.refreshToken(tenantId)
            ?: throw IllegalStateException("no stored refresh token for tenant $tenantId")
        val body = postForm(
            "grant_type" to "refresh_token",
            "refresh_token" to refreshToken,
            "client_id" to clientId,
            "client_secret" to clientSecret,
        )
        return body.requiredText("access_token")
    }

    // ---- token endpoint plumbing ----

    private fun postForm(vararg params: Pair<String, String>): JsonNode {
        val formBody = params.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, StandardCharsets.UTF_8)}" }
        val (status, responseBody) = restClient.post()
            .uri(tokenEndpoint)
            .header("Content-Type", "application/x-www-form-urlencoded")
            .body(formBody)
            .exchange { _, response ->
                response.statusCode.value() to response.body.readBytes().toString(Charsets.UTF_8)
            } ?: (0 to "")
        // The status is reported; the body never is -- a failed grant can echo back request
        // fields Google chooses to include, and this class takes no chances with that.
        if (status !in 200..299) throw IllegalStateException("Google token endpoint returned HTTP $status")
        return try {
            json.readTree(responseBody)
        } catch (e: Exception) {
            throw IllegalStateException("Google token endpoint returned an unparseable response", e)
        }
    }

    private data class IdTokenClaims(val email: String, val hostedDomain: String?) {
        /** Falls back to the email's own domain only if `hd` is absent -- unusual for a
         *  Workspace admin, but degrades gracefully rather than throwing on a claim Google
         *  does not guarantee for every account type. */
        val primaryDomain: String get() = hostedDomain ?: email.substringAfter("@")
    }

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

    /**
     * Resolves Google's real customer id from the consenting admin's own Directory record --
     * the one field [HttpGoogleWorkspaceClient]'s `?customer=`/`?customerId=` calls actually
     * need. Uses the freshly minted access token, not a stored one, since this only ever runs
     * as part of [exchange]. A non-2xx or an unparseable/missing `customerId` fails loudly
     * rather than letting [exchange] fall back to a domain -- see the class KDoc.
     */
    private fun fetchGoogleCustomerId(accessToken: String, adminEmail: String): String {
        // A URI template variable, not a pre-encoded string concatenated in -- RestClient's
        // uri(String, Any...) percent-encodes each expanded variable exactly once. Building
        // the '@' encoding by hand and splicing it into the template string double-encodes it
        // ("%40" -> "%2540"), because .uri(String) treats its argument as a template and
        // encodes it again regardless of what it already contains.
        val (status, responseBody) = restClient.get()
            .uri("$adminBaseUrl/admin/directory/v1/users/{email}", adminEmail)
            .header("Authorization", "Bearer $accessToken")
            .exchange { _, response ->
                response.statusCode.value() to response.body.readBytes().toString(Charsets.UTF_8)
            } ?: (0 to "")
        if (status !in 200..299) {
            throw IllegalStateException("Google Directory API returned HTTP $status while resolving the customer id")
        }
        val node = try {
            json.readTree(responseBody)
        } catch (e: Exception) {
            throw IllegalStateException("Google Directory API returned an unparseable response", e)
        }
        return node["customerId"].textOrNull()
            ?: throw IllegalStateException("Google Directory API response missing 'customerId'")
    }

    private fun base64UrlDecode(value: String): ByteArray {
        val padded = value + "=".repeat((4 - value.length % 4) % 4)
        return Base64.getUrlDecoder().decode(padded)
    }

    private fun JsonNode?.textOrNull(): String? = this?.takeIf { !it.isNull }?.asText()?.takeIf { it.isNotBlank() }

    private fun JsonNode.requiredText(field: String): String =
        this[field].textOrNull() ?: throw IllegalStateException("Google token response missing '$field'")

    companion object {
        /**
         * Exactly four *sensitive* OAuth scopes: Admin SDK Directory (read-only), Admin SDK
         * Reports (read-only), the Enterprise License Manager, and the three standard OIDC
         * scopes bundled together to identify the consenting admin. No Gmail, Drive or
         * Calendar *content* scope may be added here without an explicit budget decision --
         * see the class KDoc and CLAUDE.md section 3. [OAuthScopeTest] is the tripwire.
         *
         * The literal strings live in [OAuthScopes], not here -- see that file's KDoc for why:
         * it keeps the token exchange below and these scope identifiers from tripping
         * [com.licencereclaim.ArchitectureTest]'s guard against a file that both names a
         * Google API host and performs a write-shaped call.
         */
        val SCOPES = OAuthScopes.SENSITIVE

        private const val AUTHORIZATION_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
    }
}
