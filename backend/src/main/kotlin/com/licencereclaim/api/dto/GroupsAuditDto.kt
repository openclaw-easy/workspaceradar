package com.licencereclaim.api.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.licencereclaim.google.GroupPartRead
import com.licencereclaim.persistence.GroupsReadStatus
import java.time.Instant
import java.util.UUID

/** Groups audit spec §5.1: what Security's "Groups" section can say. */
enum class GroupsAuditState { OFFER, WAITING, READ, PARTIAL, REFUSED, FAILED }

/**
 * `GET /api/v1/security/groups` (spec §5.1). [listed] groups the list returned (at least that many when [listComplete] is false);
 * [examined] the ones whose settings and members were read (the first 200 by address, ruling 953). [settingsStatus],
 * [membersStatus]: each part's state. [groups]: the examined groups, those that need a look first. [reviewIds]: the open review of
 * each groups finding kind, by kind name. [missingScopes] and [grantUrl]: what a grant would still add. No member address and no
 * outside person: counts and domains only (ruling 957); [GroupDto.leavers] are the domain's own suspended or archived users.
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
data class GroupsAuditDto(
    val state: GroupsAuditState,
    val message: String?,
    val jobId: UUID?,
    val scanStartedAt: Instant?,
    val listed: Int = 0,
    val listComplete: Boolean = false,
    val examined: Int = 0,
    val settingsStatus: GroupsReadStatus? = null,
    val membersStatus: GroupsReadStatus? = null,
    val settingsRead: Int = 0,
    val membersRead: Int = 0,
    val groups: List<GroupDto> = emptyList(),
    val reviewIds: Map<String, UUID> = emptyMap(),
    val missingScopes: List<MissingScopeDto> = emptyList(),
    val grantUrl: String? = null,
)

/** One examined group (spec §5.2). The settings values are Google's words, null when not read or unknown. */
data class GroupDto(
    val email: String,
    val name: String?,
    val directMembers: Int?,
    val settingsRead: Boolean,
    val whoCanJoin: String?,
    val whoCanViewGroup: String?,
    val whoCanPost: String?,
    val allowExternal: Boolean?,
    val openToInternet: Boolean,
    val anyoneCanPost: Boolean,
    val membersRead: GroupPartRead,
    val membersSeen: Int,
    val owners: Int,
    val noOwner: Boolean,
    val ownedByLeavers: Boolean,
    val outsideMembers: Int,
    val outsideDomains: List<String>,
    val moreOutsideDomains: Int,
    val leavers: List<String>,
)
