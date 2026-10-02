package com.licencereclaim.auth

import java.util.Base64

/**
 * Shared builders for the fake Google wire responses (token endpoint + Directory `users.get`)
 * used by [GoogleOAuthServiceTest] and [TenantProvisionerTest], so both exercise the same JSON
 * shapes against MockWebServer without duplicating it.
 */
internal object OAuthTestFixtures {

    fun fakeIdToken(email: String, hostedDomain: String?): String {
        val header = base64Url("""{"alg":"none","typ":"JWT"}""")
        val payloadJson = buildString {
            append("""{"email":"$email"""")
            if (hostedDomain != null) append(""","hd":"$hostedDomain"""")
            append("}")
        }
        val payload = base64Url(payloadJson)
        return "$header.$payload.unsigned"
    }

    fun tokenResponseBody(
        accessToken: String = "ya29.access-token-value",
        refreshToken: String? = "1//refresh-token-value",
        idToken: String = fakeIdToken("admin@example.com", "example.com"),
        // As Google really reports it: `email` and `profile` come back by their long names.
        scope: String = GoogleOAuthService.SCOPES.joinToString(" ") {
            when (it) {
                "email" -> "https://www.googleapis.com/auth/userinfo.email"
                "profile" -> "https://www.googleapis.com/auth/userinfo.profile"
                else -> it
            }
        },
    ): String {
        val refreshField = if (refreshToken != null) """"refresh_token":"$refreshToken",""" else ""
        return """{"access_token":"$accessToken",$refreshField"id_token":"$idToken",""" +
            """"scope":"$scope","expires_in":3599,"token_type":"Bearer"}"""
    }

    /** A Directory API `users.get` response -- `customerId` and `isAdmin` are what is read. */
    fun directoryUserBody(customerId: String, email: String = "admin@example.com") =
        """{"id":"user-id-123","primaryEmail":"$email","customerId":"$customerId","orgUnitPath":"/","isAdmin":true}"""

    private fun base64Url(value: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray())
}
