package com.licencereclaim.google

import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.stereotype.Component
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
) {
    private val json = ObjectMapper()

    /**
     * A non-2xx response, an unparseable body, or a body with no `customerId` all fail loudly
     * -- there is no fallback value. A tenant provisioned under the wrong id (or a domain
     * standing in for one) would look fine right up until its first real Directory/Licensing
     * call, which is worse than a failed connect.
     */
    fun resolve(accessToken: String, adminEmail: String): String {
        // A URI template variable, not a pre-encoded string concatenated in -- RestClient's
        // uri(String, Any...) percent-encodes each expanded variable exactly once. Building
        // the '@' encoding by hand and splicing it into the template string would double-encode
        // it ("%40" -> "%2540"), because .uri(String) treats its argument as a template and
        // encodes it again regardless of what it already contains.
        val (status, responseBody) = restClient.get()
            .uri("$adminBaseUrl/admin/directory/v1/users/{email}", adminEmail)
            .header("Authorization", "Bearer $accessToken")
            .exchange { _, response ->
                response.statusCode.value() to response.body.readBytes().toString(Charsets.UTF_8)
            } ?: (0 to "")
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
}

/** The consenting account can read the Directory but is not a super administrator. */
class NotSuperAdminException :
    RuntimeException("Only a Google Workspace super administrator can connect this app")
