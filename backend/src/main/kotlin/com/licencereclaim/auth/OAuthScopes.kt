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

    /** The audit-log scope: what the daily admin-log read needs granted (admin-log poll spec 2026-11-21 §2.1). */
    const val AUDIT_READ = GEMINI_AUDIT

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
     * Settings audit spec (2026-11-20) §1-§2: the three read scopes of the security reads, asked together in one incremental
     * grant ([GrantFeature.SECURITY_READ], ruling 370), never on the Connect screen. Each is a Cloud Identity or Admin SDK read
     * scope, sensitive, not restricted (Rule 1).
     */
    const val POLICIES_READ = "https://www.googleapis.com/auth/cloud-identity.policies.readonly"
    const val ORG_UNITS_READ = "https://www.googleapis.com/auth/admin.directory.orgunit.readonly"
    const val ROLES_READ = "https://www.googleapis.com/auth/admin.directory.rolemanagement.readonly"
    val SECURITY_READ: List<String> = listOf(POLICIES_READ, ORG_UNITS_READ, ROLES_READ)

    /**
     * Alert center spec (2026-11-21) §6: Google's alerts, asked in its own incremental grant ([GrantFeature.ALERT_CENTER], ruling
     * 900), never on the Connect screen. Google describes it as "See and delete your domain's alerts" and offers no read-only
     * variant; Radar only calls `alerts.list` (ruling 902, `ArchitectureTest`). Not on Google's restricted list (Rule 1).
     */
    const val ALERTS_READ = "https://www.googleapis.com/auth/apps.alerts"

    /**
     * Mobile devices spec (2026-11-21) §2, ruling 1000: the read-only mobile device scope, asked alone in one incremental grant
     * ([GrantFeature.DEVICES_READ]) from Security, never on the Connect screen. Only `mobiledevices.list` is ever called with it;
     * the `.action` and full scopes are never asked (`ArchitectureTest`). Sensitive, not restricted (Rule 1).
     */
    const val DEVICES_READ = "https://www.googleapis.com/auth/admin.directory.device.mobile.readonly"

    /**
     * Groups audit spec (2026-11-21) §5, ruling 950: the two scopes of the groups audit, asked together in one incremental grant
     * ([GrantFeature.GROUPS_READ]), never on the Connect screen. Both sensitive, not restricted (Rule 1). [GROUPS_SETTINGS] has
     * no read-only variant and Google words it "view and manage the settings of a G Suite group": Radar only reads with it
     * (`groups.get`, never `update` or `patch`; `ArchitectureTest` pins it, ruling 951).
     */
    const val GROUPS_DIRECTORY_READ = "https://www.googleapis.com/auth/admin.directory.group.readonly"
    const val GROUPS_SETTINGS = "https://www.googleapis.com/auth/apps.groups.settings"
    val GROUPS_READ: List<String> = listOf(GROUPS_DIRECTORY_READ, GROUPS_SETTINGS)

    /**
     * Data transfer spec (2026-11-21) §6: Google's Data Transfer API, the scope `transfers.insert` requires (Admin SDK, sensitive,
     * not restricted: Rule 1). Asked incrementally ([GrantFeature.DATA_TRANSFER]) the first time an admin approves a transfer,
     * never on the Connect screen. The read-only variant cannot request a transfer, so it is not asked for as well (ruling 1072).
     */
    const val DATA_TRANSFER = "https://www.googleapis.com/auth/admin.datatransfer"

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

    fun hasDirectoryWrite(granted: Collection<String>): Boolean = holds(granted, DIRECTORY_WRITE)

    fun hasDataTransfer(granted: Collection<String>): Boolean = holds(granted, DATA_TRANSFER)

    /** Whether [granted] (as stored or as Google's token response names them) holds [scope]. */
    fun holds(granted: Collection<String>, scope: String): Boolean = scope in normaliseGranted(granted)
}

/**
 * The incremental grants `/oauth2/grant?feature=` can ask for (rulings 370, 509), each with the scopes it adds to [OAuthScopes.SENSITIVE].
 * Serialised by name inside a session's grant mark, so a constant is never renamed.
 */
enum class GrantFeature(val scopes: List<String>) {
    /** The write scope, asked at the first approval that needs it (agent spec §4.5). The default for a link without `feature`. */
    DIRECTORY_WRITE(listOf(OAuthScopes.DIRECTORY_WRITE)),

    /** Settings, org units and admin roles, read only (settings audit spec §5). */
    SECURITY_READ(OAuthScopes.SECURITY_READ),

    /** Google's alerts, listed only (alert center spec §6). */
    ALERT_CENTER(listOf(OAuthScopes.ALERTS_READ)),

    /** Phones and tablets, read only (mobile devices spec 2026-11-21 §7). */
    DEVICES_READ(listOf(OAuthScopes.DEVICES_READ)),

    /** Groups, their members and their settings, read only (groups audit spec §5). */
    GROUPS_READ(OAuthScopes.GROUPS_READ),

    /** Transferring a leaver's Drive and calendar (data transfer spec §6), asked at the first transfer the admin approves. */
    DATA_TRANSFER(listOf(OAuthScopes.DATA_TRANSFER)),
    ;

    companion object {
        /** The feature a `feature` query value names; none is [DIRECTORY_WRITE], so old links keep working; an unknown name is null. */
        fun fromParameter(raw: String?): GrantFeature? = if (raw.isNullOrEmpty()) DIRECTORY_WRITE else entries.firstOrNull { it.name == raw }
    }
}
