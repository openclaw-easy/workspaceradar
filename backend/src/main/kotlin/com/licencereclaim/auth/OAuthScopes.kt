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
object OAuthScopes {
    private const val GEMINI_AUDIT = "https://www.googleapis.com/auth/admin.reports.audit.readonly"

    val SENSITIVE = listOf(
        "https://www.googleapis.com/auth/admin.directory.user.readonly",
        "https://www.googleapis.com/auth/admin.reports.usage.readonly",
        // Added 2026-09-25 for the AI seat view (docs/FEATURES.md, Batch 4 feature 1): the
        // Gemini-in-Workspace-apps log is an activity report, which the usage scope above cannot
        // read (since 2026-10-05 also the login log's out-of-domain forwarding events). Read-only, and an Admin SDK scope rather than a Gmail/Drive/Calendar content
        // scope. The Google Cloud console lists it as sensitive, not restricted (checked
        // 2026-10-05), so CLAUDE.md Rule 1 doesn't apply.
        GEMINI_AUDIT,
        "https://www.googleapis.com/auth/apps.licensing",
        "openid", "email", "profile",
    )

    /**
     * Requested, but not required to connect. Only the AI seat view reads it, and that view is
     * built to degrade: without it every AI seat is "not judged", while the licence figure is
     * untouched. Refusing the whole connection over it would gate the core number behind an
     * optional feature (CLAUDE.md Rule 4).
     */
    val OPTIONAL: Set<String> = setOf(GEMINI_AUDIT)

    /**
     * The one write scope (agent spec §4.5), requested incrementally the first time an admin
     * approves a suspension, never on the Connect screen. Sensitive, not restricted (Rule 1).
     */
    const val DIRECTORY_WRITE = "https://www.googleapis.com/auth/admin.directory.user"

    /** Everything the verified app may hold: the connect set plus the write scope. */
    val WITH_ACTIONS: List<String> = SENSITIVE + DIRECTORY_WRITE

    /**
     * Google's token response names `email` and `profile` by their long forms, so a granted
     * scope is compared after mapping those back to the names we request. Without this every
     * real connect looked partial (pre-launch audit 2026-10-02).
     */
    private val GRANTED_ALIASES = mapOf(
        "https://www.googleapis.com/auth/userinfo.email" to "email",
        "https://www.googleapis.com/auth/userinfo.profile" to "profile",
    )

    fun normaliseGranted(granted: Collection<String>): Set<String> = granted.map { GRANTED_ALIASES[it] ?: it }.toSet()

    fun hasDirectoryWrite(granted: Collection<String>): Boolean = DIRECTORY_WRITE in normaliseGranted(granted)
}
