package com.licencereclaim.google

import java.time.Duration

/**
 * Drive sharing spec (2026-11-21) §2.1 and §4.2: the one table of what is read from Google's `drive` audit log. Nothing outside
 * [NAMES] is ever requested from that log, apart from the coverage probe (§3.4), and no parameter outside [PARAMETERS] is ever
 * read, kept or recorded. `doc_title` is not on the list and never will be.
 */
object DriveLogEvents {
    const val PUBLISH = "publish_change"
    const val MEMBERSHIP = "shared_drive_membership_change"
    const val VISIBILITY = "change_document_visibility"
    const val ACCESS_SCOPE = "change_document_access_scope"
    const val USER_ACCESS = "change_user_access"
    const val VISIBILITY_HR = "change_document_visibility_hierarchy_reconciled"
    const val ACCESS_SCOPE_HR = "change_document_access_scope_hierarchy_reconciled"
    const val USER_ACCESS_HR = "change_user_access_hierarchy_reconciled"

    /** Ruling 652: one request each, in this order, the cheapest and most telling first. */
    val NAMES: List<String> = listOf(PUBLISH, MEMBERSHIP, VISIBILITY, ACCESS_SCOPE, USER_ACCESS, VISIBILITY_HR, ACCESS_SCOPE_HR, USER_ACCESS_HR)

    /** §4.2: the parameters read in memory. `doc_id` never leaves the client (it becomes a per-call ordinal). */
    val PARAMETERS: Set<String> = setOf(
        "owner", "owner_is_shared_drive", "doc_id", "doc_type", "visibility", "old_visibility", "visibility_change", "old_value",
        "new_value", "target_domain", "target_user", "new_publish_visibility", "old_publish_visibility", "membership_change_type",
        "added_role", "removed_role", "primary_event",
    )

    /** The changes Google makes through a parent folder (§2.4, `via_folder`). */
    val HIERARCHY: Set<String> = setOf(VISIBILITY_HR, ACCESS_SCOPE_HR, USER_ACCESS_HR)

    /** §3.2: what PUBLIC and LINK rest on. */
    val LINK_NAMES: Set<String> = setOf(VISIBILITY, ACCESS_SCOPE, VISIBILITY_HR, ACCESS_SCOPE_HR)

    /** §3.2: what PUBLISHED rests on. */
    val PUBLISH_NAMES: Set<String> = setOf(PUBLISH)

    /** §3.2: what OUTSIDE rests on (names 3 to 8). */
    val OUTSIDE_NAMES: Set<String> = setOf(VISIBILITY, ACCESS_SCOPE, USER_ACCESS, VISIBILITY_HR, ACCESS_SCOPE_HR, USER_ACCESS_HR)

    /** §3.2: what MEMBER_OUTSIDE rests on. */
    val MEMBER_NAMES: Set<String> = setOf(MEMBERSHIP)

    /** §6.1: the names the `DRIVE_FILES_PUBLIC` finding rests on (PUBLIC, LINK and PUBLISHED). */
    val FINDING_NAMES: Set<String> = PUBLISH_NAMES + LINK_NAMES

    fun isVisibility(name: String) = name == VISIBILITY || name == VISIBILITY_HR
    fun isAccessScope(name: String) = name == ACCESS_SCOPE || name == ACCESS_SCOPE_HR
    fun isUserAccess(name: String) = name == USER_ACCESS || name == USER_ACCESS_HR

    init {
        require(NAMES.size == 8 && NAMES.toSet().size == 8)
        require((LINK_NAMES + PUBLISH_NAMES + OUTSIDE_NAMES + MEMBER_NAMES) == NAMES.toSet())
        require("doc_title" !in PARAMETERS)
    }
}

/** Spec §2.2: the caps and the time budget of one scan's Drive read. */
object DriveSharingRead {
    /** The whole stage, main read and probes: no request is started past it. */
    val BUDGET: Duration = Duration.ofSeconds(120)
    const val MAX_PAGES_PER_NAME = 10
    const val MAX_PAGES = 40
    const val MAX_PROBES = 9
    const val PROBE_RESULTS = 100
    const val PAGE_SIZE = 1000
    const val WINDOW_DAYS = 30L

    /** Spec §2.2, verbatim: no `ipAddress`, `ownerDomain`, `actor.profileId` or `resourceDetails`. */
    const val FIELDS = "nextPageToken,items(id(time,uniqueQualifier),actor(email,callerType),events(type,name,parameters(name,value,boolValue,multiValue)))"

    // Reason codes, the only text kept about a name that was not read.
    const val TIME_BUDGET = "TIME_BUDGET"
    const val PAGE_CAP = "PAGE_CAP"
    const val NAME_PAGE_CAP = "NAME_PAGE_CAP"
    const val PERMISSION_DENIED = "PERMISSION_DENIED"
    const val TRANSIENT_ERROR = "TRANSIENT_ERROR"
    const val UNREADABLE_RESPONSE = "UNREADABLE_RESPONSE"
    const val REFUSED = "REFUSED"
    const val NOT_SUPPORTED = "NOT_SUPPORTED"
    const val PROBE_CAP = "PROBE_CAP"
    /** A probe's one page had more after it and no own file: not SILENT (ruling 701). */
    const val PROBE_INCOMPLETE = "PROBE_INCOMPLETE"
}
