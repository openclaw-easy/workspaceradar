package com.licencereclaim.groups

import com.licencereclaim.google.GroupMember
import com.licencereclaim.google.GroupPartRead
import com.licencereclaim.google.GroupRead
import com.licencereclaim.google.GroupsListing
import com.licencereclaim.google.GroupsRead
import com.licencereclaim.persistence.GroupAuditRow
import com.licencereclaim.persistence.GroupsAuditScanRecord
import com.licencereclaim.persistence.GroupsReadStatus
import java.time.Instant
import java.util.UUID

/** A directory user as the groups read matches it: its seat, and whether the scan's directory lists it suspended or archived. */
data class GroupSeat(val seatId: UUID, val leaver: Boolean)

/**
 * Groups audit spec (2026-11-21) §3, pure: one scan's [GroupsListing] reduced to what is stored. No address of a member is ever
 * seen here (the client reduced each to its id and domain, ruling 957); a member id is used only to find a seat and is not kept.
 */
object GroupsAuditor {

    /**
     * [seatsByGoogleId]: the roster's users by Directory id. [ownDomains]: the tenant's domains (lower-case); an address at one of
     * them is never outside (ruling 960). [settingsGranted], [groupsGranted]: whether this scan's token carries each scope.
     */
    fun reduce(
        listing: GroupsListing?,
        seatsByGoogleId: Map<String, GroupSeat>,
        ownDomains: Set<String>,
        groupsGranted: Boolean,
        settingsGranted: Boolean,
        readAt: Instant,
    ): Pair<GroupsAuditScanRecord, List<GroupAuditRow>> {
        if (!groupsGranted || listing == null) return notGranted(readAt) to emptyList()
        // Fix wave M-6 (ruling 984): every listed group's domain is ours, and a member group that is one of ours is never outside.
        val own = ownDomains + listing.groups.mapNotNull { domainOf(it.email) } + listing.listedDomains
        val ownGroups = listing.listedIds + listing.groups.map { it.id }
        val rows = listing.groups.map { row(it, seatsByGoogleId, own, ownGroups) }
        val examined = rows.size
        val settingsRead = rows.count { it.settingsRead }
        val membersRead = rows.count { it.membersRead == GroupPartRead.READ }
        val membersPartial = rows.count { it.membersRead == GroupPartRead.PARTIAL }
        val listStatus = when {
            !listing.fetched -> fromReason(listing.listReason)
            listing.listComplete -> GroupsReadStatus.READ
            else -> GroupsReadStatus.PARTIAL
        }
        fun part(read: Int, partial: Int, stop: String?, firstReason: String?): GroupsReadStatus = when {
            !listing.fetched -> listStatus
            examined == 0 -> GroupsReadStatus.READ // an empty domain: nothing to read, all of it read
            read == examined -> GroupsReadStatus.READ
            read + partial > 0 -> GroupsReadStatus.PARTIAL
            else -> fromReason(stop ?: firstReason)
        }
        val settingsStatus = if (!settingsGranted) GroupsReadStatus.NOT_GRANTED
        else part(settingsRead, 0, listing.settingsStop, listing.groups.firstNotNullOfOrNull { it.settingsReason })
        val membersStatus = part(membersRead, membersPartial, listing.membersStop, listing.groups.firstNotNullOfOrNull { it.membersReason })
        val reason = listOfNotNull(
            listing.listReason?.let { "list:$it" },
            listing.settingsStop?.takeIf { settingsGranted }?.let { "settings:$it" },
            listing.membersStop?.let { "members:$it" },
            if (listing.listed > examined) "groups:${GroupsRead.GROUP_CAP}" else null,
        ).joinToString(" ").takeIf { it.isNotEmpty() }
        val scan = GroupsAuditScanRecord(
            listStatus, settingsStatus, membersStatus, reason, listing.listed, listing.listComplete && listing.fetched, examined,
            settingsRead, membersRead, membersPartial, readAt,
        )
        return scan to rows
    }

    /** The read could not run: every part unknown on this scan, never "no group open". */
    fun failed(readAt: Instant, settingsGranted: Boolean, reason: String): GroupsAuditScanRecord = GroupsAuditScanRecord(
        GroupsReadStatus.FAILED, if (settingsGranted) GroupsReadStatus.FAILED else GroupsReadStatus.NOT_GRANTED, GroupsReadStatus.FAILED,
        reason, 0, false, 0, 0, 0, 0, readAt,
    )

    private fun notGranted(readAt: Instant) = GroupsAuditScanRecord(
        GroupsReadStatus.NOT_GRANTED, GroupsReadStatus.NOT_GRANTED, GroupsReadStatus.NOT_GRANTED, null, 0, false, 0, 0, 0, 0, readAt,
    )

    /** Ruling 962: Google's reason as a status; a token without the scope is "not granted", never a refusal. */
    fun fromReason(reason: String?): GroupsReadStatus = when (reason) {
        GroupsRead.PERMISSION_DENIED -> GroupsReadStatus.PERMISSION_DENIED
        GroupsRead.SCOPE_INSUFFICIENT, GroupsRead.NOT_GRANTED -> GroupsReadStatus.NOT_GRANTED
        GroupsRead.SERVICE_DISABLED -> GroupsReadStatus.NOT_ENABLED
        else -> GroupsReadStatus.FAILED
    }

    private fun row(g: GroupRead, seats: Map<String, GroupSeat>, own: Set<String>, ownGroups: Set<String>): GroupAuditRow {
        val members = if (g.membersRead == GroupPartRead.UNREAD) emptyList() else g.members
        val owners = members.filter { it.role == GroupsRead.ROLE_OWNER }
        fun leaverSeat(m: GroupMember): UUID? = m.takeIf { it.type == GroupsRead.TYPE_USER }?.id?.let { seats[it] }?.takeIf { it.leaver }?.seatId
        val outside = members.filter { outside(it, seats, own, ownGroups) }
        val domains = outside.mapNotNull { it.domain }.groupingBy { it }.eachCount().entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).map { it.key }
        val s = g.settings
        return GroupAuditRow(
            email = g.email, name = g.name, directMembers = g.directMembersCount,
            settingsRead = s != null,
            whoCanJoin = s?.whoCanJoin, whoCanViewGroup = s?.whoCanViewGroup, whoCanViewMembership = s?.whoCanViewMembership,
            whoCanPost = s?.whoCanPostMessage, allowExternal = s?.allowExternalMembers,
            membersRead = g.membersRead, membersSeen = members.size, owners = owners.size,
            leaverOwners = owners.count { leaverSeat(it) != null },
            outsideMembers = outside.size, outsideDomains = domains.take(MAX_DOMAINS), moreOutsideDomains = (domains.size - MAX_DOMAINS).coerceAtLeast(0),
            leaverSeatIds = members.mapNotNull(::leaverSeat).distinct().sorted(),
        )
    }

    /**
     * Ruling 960: a member is outside when its address has a domain that is none of the tenant's, and, for a user, its id is no
     * user of the scan's directory. "Everyone in the domain" (`CUSTOMER`) and a member without a readable domain are never outside.
     */
    fun outside(m: GroupMember, seats: Map<String, GroupSeat>, own: Set<String>, ownGroups: Set<String> = emptySet()): Boolean {
        if (m.type == GroupsRead.TYPE_CUSTOMER) return false
        val domain = m.domain ?: return false
        if (domain in own || own.any { domain.endsWith(".$it") }) return false
        if (m.type == GroupsRead.TYPE_GROUP && m.id != null && m.id in ownGroups) return false
        return !(m.type == GroupsRead.TYPE_USER && m.id != null && m.id in seats)
    }

    private fun domainOf(address: String): String? = address.substringAfterLast('@', "").lowercase().takeIf { it.isNotEmpty() }

    /**
     * Settings that let anyone on the internet in (ruling 952), read the conservative way Google documents them (fix wave I-4,
     * ruling 981): anyone can see the conversations, or anyone can join **and** the group itself allows outside members. Join by
     * anyone with outside members not allowed (or not said) is [anyoneCanJoinInside], shown and never raised.
     */
    fun openToInternet(r: GroupAuditRow): Boolean = r.settingsRead && (r.whoCanViewGroup == GroupsRead.ANYONE_CAN_VIEW || joinOpenOutside(r))

    /** Anyone can join and outside members are allowed: Google's two settings agree that anyone on the internet can join. */
    fun joinOpenOutside(r: GroupAuditRow): Boolean = r.settingsRead && r.whoCanJoin == GroupsRead.ANYONE_CAN_JOIN && r.allowExternal == true

    /** Ruling 981: "anyone can join" while the group does not allow outside members (or Google did not say): shown only. */
    fun anyoneCanJoinInside(r: GroupAuditRow): Boolean = r.settingsRead && r.whoCanJoin == GroupsRead.ANYONE_CAN_JOIN && r.allowExternal != true

    /** Posting from anyone: shown, never a finding alone (ruling 952). */
    fun anyoneCanPost(r: GroupAuditRow): Boolean = r.settingsRead && r.whoCanPost == GroupsRead.ANYONE_CAN_POST

    /** Ruling 961: every owner read is a leaver, from a whole member read. */
    fun ownedByLeavers(r: GroupAuditRow): Boolean = r.membersRead == GroupPartRead.READ && r.owners > 0 && r.leaverOwners == r.owners

    /** Ruling 964: no owner at all, from a whole member read. Shown, never a finding. */
    fun noOwner(r: GroupAuditRow): Boolean = r.membersRead == GroupPartRead.READ && r.owners == 0

    const val MAX_DOMAINS = 5
}
