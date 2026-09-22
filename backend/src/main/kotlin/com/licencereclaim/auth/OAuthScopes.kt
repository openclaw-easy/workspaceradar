package com.licencereclaim.auth

/**
 * The literal OAuth scope identifiers, kept in their own file that issues no HTTP call at
 * all. [com.licencereclaim.ArchitectureTest] guards against a source file that both names a
 * Google API host and performs a write-shaped call -- exactly the combination
 * [GoogleOAuthService] would otherwise contain, since its token exchange legitimately talks
 * to Google's OAuth token endpoint while these scope strings separately name the
 * general-purpose API host. Splitting the scope data out of the file that makes the call
 * keeps that guard exactly as strict as it was written, rather than teaching it to carve out
 * an exception.
 */
internal object OAuthScopes {
    val SENSITIVE = listOf(
        "https://www.googleapis.com/auth/admin.directory.user.readonly",
        "https://www.googleapis.com/auth/admin.reports.usage.readonly",
        "https://www.googleapis.com/auth/apps.licensing",
        "openid", "email", "profile",
    )
}
