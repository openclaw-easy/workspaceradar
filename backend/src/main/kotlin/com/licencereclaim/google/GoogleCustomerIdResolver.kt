package com.licencereclaim.google

import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.stereotype.Component
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestClient

/**
 * Resolves a Google Workspace customer's real internal id -- the `C...` value
 * [HttpGoogleWorkspaceClient] passes straight into `?customer=`/`?customerId=` on every
 * Directory/Licensing call it makes -- from the *consenting admin's own* Directory record.
 * Used exactly once, by [com.licencereclaim.auth.GoogleOAuthService.exchange], right after a
 * new access token is minted and before any tenant is provisioned with it.
 *
 * Lives in `google/`, not `auth/`, on purpose: this package is where
 * [com.licencereclaim.ArchitectureTest]'s mutating-call guard already expects a Google API
 * host literal to sit directly alongside read-only calls. Keeping this read here -- rather
 * than behind a host literal moved into its own file specifically to keep it out of a class
 * that also writes to a different host elsewhere -- means the literal stays load-bearing: a
 * future write-shaped call written against [adminBaseUrl] in this file would trip the guard
 * immediately, the same way it already does for the rest of this package. Every call this
 * class makes is a read.
 */
@Component
class GoogleCustomerIdResolver(
    private val restClient: RestClient,
    private val adminBaseUrl: String = "https://admin.googleapis.com",
    /** Only tests shrink this; the retry shape is [GoogleRetry]'s. */
    private val baseBackoffMs: Long = GoogleRetry.DEFAULT_BASE_BACKOFF_MS,
) {
    private val json = ObjectMapper()

    /**
     * A non-2xx response, an unparseable body, or a body with no `customerId` all fail loudly
     * -- there is no fallback value. A tenant provisioned under the wrong id (or a domain
     * standing in for one) would look fine right up until its first real Directory/Licensing
     * call, which is worse than a failed connect.
     *
     * This is the connect moment the product is built around, so a transient answer -- 429, a
     * 5xx, a quota 403, a dropped connection -- is retried as a scan's reads are, [MAX_ATTEMPTS]
     * times, rather than failing the connect and revoking the fresh grant (2026-10-25 audit).
     * Only a 403 that is not a quota limit means "not an administrator".
     */
    fun resolve(accessToken: String, adminEmail: String): String {
        val (status, responseBody) = try {
            GoogleRetry.withBackoff(maxAttempts = MAX_ATTEMPTS, baseBackoffMs = baseBackoffMs) { read(accessToken, adminEmail) }
        } catch (e: RetryableGoogleException) {
            // Every attempt failed the same way: the admin gets the clear message, not a retry detail.
            throw IllegalStateException(e.message, e)
        }
        // A Workspace user who is not an administrator is refused this read of their own
        // record with 403 (the scope is an admin scope). That is the same answer as the
        // `isAdmin` check below, and the admin deserves the same clear message.
        if (status == 403) throw NotSuperAdminException()
        if (status !in 200..299) {
            throw IllegalStateException("Google Directory API returned HTTP $status while resolving the customer id")
        }
        val node = try {
            json.readTree(responseBody)
        } catch (e: Exception) {
            throw IllegalStateException("Google Directory API returned an unparseable response", e)
        }
        val customerId = node["customerId"]?.takeIf { !it.isNull }?.asText()?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Google Directory API response missing 'customerId'")
        // Only a super administrator may connect the domain. A delegated admin with Users >
        // Read passes the read above, but the tenant is per customer: letting them through
        // would put them on the super admin's tenant, replace its grant with their own weaker
        // one, show them activity and security data their role does not cover, and let them
        // disconnect it. A missing field is treated as "not a super admin", never as a yes.
        if (node["isAdmin"]?.asBoolean() != true) throw NotSuperAdminException()
        return customerId
    }

    private fun read(accessToken: String, adminEmail: String): Pair<Int, String> {
        // A URI template variable, not a pre-encoded string concatenated in -- RestClient's
        // uri(String, Any...) percent-encodes each expanded variable exactly once. Building
        // the '@' encoding by hand and splicing it into the template string would double-encode
        // it ("%40" -> "%2540"), because .uri(String) treats its argument as a template and
        // encodes it again regardless of what it already contains.
        val (status, body) = try {
            restClient.get()
                .uri("$adminBaseUrl/admin/directory/v1/users/{email}", adminEmail)
                .header("Authorization", "Bearer $accessToken")
                .exchange { _, response ->
                    response.statusCode.value() to response.body.readBytes().toString(Charsets.UTF_8)
                } ?: (0 to "")
        } catch (e: ResourceAccessException) {
            // Deliberately no message detail: a transport exception can carry the request.
            throw RetryableGoogleException("Google Directory read failed at the transport level", e)
        }
        if (status == 429 || status >= 500 || (status == 403 && isGoogleRateLimit(json, body))) {
            throw RetryableGoogleException("Google Directory API returned HTTP $status while resolving the customer id")
        }
        return status to body
    }

    companion object {
        /**
         * Fewer than the scan's [GoogleRetry.DEFAULT_MAX_ATTEMPTS]: this read happens inside the
         * OAuth callback, with the admin waiting on the page. Three attempts ride out one quota
         * refusal or a blip (about seven seconds at most); a Google outage fails the connect
         * clearly, and the admin tries again.
         */
        const val MAX_ATTEMPTS = 3
    }
}

/** The consenting account can read the Directory but is not a super administrator. */
class NotSuperAdminException :
    RuntimeException("Only a Google Workspace super administrator can connect this app")
