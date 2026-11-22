package com.licencereclaim.groups

import com.licencereclaim.agent.FindingKind
import com.licencereclaim.persistence.GroupAuditRow
import com.licencereclaim.persistence.GroupsAuditScanRecord
import com.licencereclaim.persistence.GroupsReadStatus

/** Groups audit spec §4: one scan's stored groups read, as the finding producers see it. */
data class GroupsFacts(val scan: GroupsAuditScanRecord, val rows: List<GroupAuditRow>) {
    /** Whether the settings part read anything at all; without it no open group is claimed either way. */
    val settingsSeen: Boolean get() = scan.settingsStatus == GroupsReadStatus.READ || scan.settingsStatus == GroupsReadStatus.PARTIAL

    /** Whether the members part read anything at all. */
    val membersSeen: Boolean get() = scan.membersStatus == GroupsReadStatus.READ || scan.membersStatus == GroupsReadStatus.PARTIAL

    companion object {
        /**
         * Ruling 963: the groups kinds this scan cannot resolve, so their open findings stay open (and are updated from what was
         * read). Every one without a row; the open-to-internet kind without every group's settings; the two member kinds without
         * every group's members.
         */
        fun unavailable(f: GroupsFacts?): Set<FindingKind> {
            if (f == null) return FindingKind.GROUPS_KINDS
            return buildSet {
                if (!f.scan.settingsComplete) add(FindingKind.GROUP_OPEN_TO_INTERNET)
                if (!f.scan.membersComplete) { add(FindingKind.GROUP_OUTSIDE_MEMBERS); add(FindingKind.GROUP_OWNED_BY_LEAVERS) }
            }
        }
    }
}
