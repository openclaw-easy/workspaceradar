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
        // Added 2026-09-25 for the AI seat view (docs/FEATURES.md, Batch 4 feature 1): the
        // Gemini-in-Workspace-apps log is an activity report, which the usage scope above cannot
        // read. Read-only, and an Admin SDK scope rather than a Gmail/Drive/Calendar content
        // scope -- but its sensitive-vs-restricted classification must be confirmed in the
        // Google Cloud console before launch (CLAUDE.md Rule 1).
        "https://www.googleapis.com/auth/admin.reports.audit.readonly",
        "https://www.googleapis.com/auth/apps.licensing",
        "openid", "email", "profile",
    )
}
