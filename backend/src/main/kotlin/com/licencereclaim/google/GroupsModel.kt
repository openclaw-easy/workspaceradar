package com.licencereclaim.google

import java.time.Duration

/**
 * Groups audit spec (2026-11-21) §2: what one scan read of the domain's Google Groups, as the client hands it to the stage. Read
 * only: `groups.list` and `members.list` (Directory, `admin.directory.group.readonly`) and the Groups Settings API's `groups.get`
 * (`apps.groups.settings`). No member address leaves the client: a member is its Google id (to match a seat), its role, its type
 * and the domain of its address (ruling 957).
 */
object GroupsRead {
    /** Ruling 954: the whole read stops starting requests after this; what was not read is unread, never "none". */
    val BUDGET: Duration = Duration.ofSeconds(120)

    /** Fix wave M-3 (ruling 979), re-review R-4 (ruling 997): the longest one call's retries may wait in all. */
    const val MAX_RETRY_WAIT_MS = 15_000L

    /** Directory pages are at most 200 (Directory API limits page, fetched 2026-11-21). */
    const val PAGE_SIZE = 200

    /** Ruling 953: the group list is paged to at most this many pages (5,000 groups) so "first N of M" can name M. */
    const val MAX_LIST_PAGES = 25

    /** Ruling 953: the groups whose settings and members are read, in Google's order (by address). */
    const val MAX_GROUPS = 200

    /** Ruling 953: members pages per group (1,000 members) and for the whole read. */
    const val MAX_MEMBER_PAGES_PER_GROUP = 5
    const val MAX_MEMBER_PAGES = 300

    /** Ruling 956: the masks, verbatim. Nothing else is asked for (no description, no alias, no member email beyond its domain). */
    const val GROUP_FIELDS = "nextPageToken,groups(id,email,name,directMembersCount)"
    const val MEMBER_FIELDS = "nextPageToken,members(id,email,role,type)"
    const val SETTINGS_FIELDS = "email,whoCanJoin,whoCanViewGroup,whoCanViewMembership,whoCanPostMessage,allowExternalMembers"

    const val NOT_SUPPORTED = "NOT_SUPPORTED"
    const val TIME_BUDGET = "TIME_BUDGET"
    const val PAGE_CAP = "PAGE_CAP"
    const val GROUP_CAP = "GROUP_CAP"
    const val TRANSIENT_ERROR = "TRANSIENT_ERROR"
    const val UNREADABLE_RESPONSE = "UNREADABLE_RESPONSE"
    const val PERMISSION_DENIED = "PERMISSION_DENIED"
    const val SCOPE_INSUFFICIENT = "SCOPE_INSUFFICIENT"
    const val SERVICE_DISABLED = "SERVICE_DISABLED"
    const val NOT_GRANTED = "NOT_GRANTED"

    /** A stop that ends every later request of the same kind, without asking (a refusal is the account's, not the group's). */
    val STOPS_ALL: Set<String> = setOf(PERMISSION_DENIED, SCOPE_INSUFFICIENT, SERVICE_DISABLED)

    /** Groups Settings values, verified 2026-11-21 against the Groups resource reference. */
    const val ANYONE_CAN_JOIN = "ANYONE_CAN_JOIN"
    const val ANYONE_CAN_VIEW = "ANYONE_CAN_VIEW"
    const val ANYONE_CAN_POST = "ANYONE_CAN_POST"

    /** Member types and roles (Directory Member resource): `CUSTOMER` is "everyone in the domain" and has no address. */
    const val TYPE_CUSTOMER = "CUSTOMER"
    const val TYPE_USER = "USER"
    const val TYPE_GROUP = "GROUP"
    const val ROLE_OWNER = "OWNER"
}

/** How much of one part of a group was read. */
enum class GroupPartRead { READ, PARTIAL, UNREAD }

/**
 * One direct member, reduced inside the client (ruling 957): [id] Google's member id (a user's matches its Directory id), [domain]
 * the lower-cased part after `@` of its address (null for `CUSTOMER` or an address without one), [role], [type], [status] as
 * Google sent them (null when absent). Never the address itself. Google's member `status` is not asked (fix wave M-9, ruling 985).
 */
data class GroupMember(val id: String?, val domain: String?, val role: String?, val type: String?)

/**
 * The Groups Settings API's six values Radar reads (ruling 958). Each null when Google did not send it or sent an unknown shape:
 * unknown is never "closed". [allowExternalMembers] is Google's `"true"`/`"false"` string read as a boolean.
 */
data class GroupSettingsValues(
    val whoCanJoin: String?,
    val whoCanViewGroup: String?,
    val whoCanViewMembership: String?,
    val whoCanPostMessage: String?,
    val allowExternalMembers: Boolean?,
)

/**
 * One group the read examined: from `groups.list` its [id], [email], [name] and [directMembersCount] (Google sends it as a string
 * of an integer; null when absent or unreadable). [settings] null with [settingsReason] when not read; [members] with [membersRead]
 * and [membersReason] (PARTIAL: the first pages only, ruling 953).
 */
data class GroupRead(
    val id: String,
    val email: String,
    val name: String?,
    val directMembersCount: Int?,
    val settings: GroupSettingsValues? = null,
    val settingsReason: String? = null,
    val members: List<GroupMember> = emptyList(),
    val membersRead: GroupPartRead = GroupPartRead.UNREAD,
    val membersReason: String? = null,
)

/**
 * Spec §2: the whole read. [listed]: groups the list returned; [listComplete]: the list ended (no page left); [listReason] why it
 * did not start or stopped. [groups]: the first [GroupsRead.MAX_GROUPS] listed, each with what was read of it. [settingsAsked]:
 * whether the settings were to be read at all (their scope held). [stop]: the first stop of the whole read (a refusal, the budget).
 */
data class GroupsListing(
    val listed: Int,
    val listComplete: Boolean,
    val listReason: String?,
    val groups: List<GroupRead>,
    val settingsAsked: Boolean,
    val settingsStop: String? = null,
    val membersStop: String? = null,
    /** Fix wave M-6 (ruling 984): every listed group's id and address domain, in memory only, so a member group of ours is never outside. */
    val listedIds: Set<String> = emptySet(),
    val listedDomains: Set<String> = emptySet(),
    /** Ruling 994: every listed group's address (lower case), in memory only, so a named group that no longer exists can drop out. */
    val listedEmails: Set<String> = emptySet(),
) {
    /** Whether the list itself could be read: without it nothing is known of any group. */
    val fetched: Boolean get() = listReason == null || listed > 0

    companion object {
        fun unavailable(reason: String, settingsAsked: Boolean = false) = GroupsListing(0, false, reason, emptyList(), settingsAsked)
    }
}
