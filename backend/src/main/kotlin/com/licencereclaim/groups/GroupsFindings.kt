package com.licencereclaim.groups

import com.licencereclaim.agent.Finding
import com.licencereclaim.agent.FindingCandidate
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.SubjectType
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.google.GroupPartRead
import com.licencereclaim.google.GroupsRead
import com.licencereclaim.persistence.GroupAuditRow

/**
 * Groups audit spec §4, rulings 952, 961, 963 and fix wave I-2 (ruling 978), pure: the three groups findings from one scan's read and
 * the findings open before it.
 *
 * A read that saw every group decides a kind outright. A read that did not (a cap, a cut-short part) still decides each group it read
 * in full: a group named before and now read clean is dropped, one not read again is carried (and counted as not checked again), so a
 * finding never keeps naming a group this scan read as fixed. When nothing is left to name, the kind is [Outcome.resolvable] although
 * the read was not complete: the groups it was about were all checked. A part not read at all decides nothing.
 */
object GroupsFindings {
    /** Spec §4: a finding names at most this many groups in its text; [ALL_KEPT] are kept to carry them across scans. */
    const val MAX_NAMED = 10
    /** Re-review R-5 (ruling 998): names kept to carry; past it the oldest carried ones drop out and are counted. */
    const val ALL_KEPT = 500
    /** Re-review R-1 (ruling 994): a group carried, unread, for more than this many scans in a row drops out of the finding. */
    const val MAX_CARRY_SCANS = 4

    data class Outcome(val candidates: List<FindingCandidate>, val resolvable: Set<FindingKind>)

    private class Rule(val kind: FindingKind, val seen: (GroupsFacts) -> Boolean, val complete: (GroupsFacts) -> Boolean,
                       val flagged: (GroupAuditRow) -> Boolean, val checked: (GroupAuditRow) -> Boolean,
                       val extra: (List<GroupAuditRow>) -> Map<String, Any?>)

    private val RULES = listOf(
        Rule(FindingKind.GROUP_OPEN_TO_INTERNET, { it.settingsSeen }, { it.scan.settingsComplete }, GroupsAuditor::openToInternet, { it.settingsRead }) { open ->
            mapOf("join" to open.count(GroupsAuditor::joinOpenOutside), "view" to open.count { it.whoCanViewGroup == GroupsRead.ANYONE_CAN_VIEW })
        },
        Rule(FindingKind.GROUP_OUTSIDE_MEMBERS, { it.membersSeen }, { it.scan.membersComplete }, { it.outsideMembers > 0 }, { it.membersRead == GroupPartRead.READ }) { rows ->
            val domains = rows.flatMap { it.outsideDomains }.groupingBy { it }.eachCount().entries
                .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).map { it.key }
            mapOf("outsideMembers" to rows.sumOf { it.outsideMembers }, "domains" to domains.take(GroupsAuditor.MAX_DOMAINS),
                "membersCut" to rows.any { it.membersRead != GroupPartRead.READ })
        },
        Rule(FindingKind.GROUP_OWNED_BY_LEAVERS, { it.membersSeen }, { it.scan.membersComplete }, GroupsAuditor::ownedByLeavers, { it.membersRead == GroupPartRead.READ }) { rows ->
            mapOf("leavers" to rows.flatMap { it.leaverSeatIds }.distinct().size)
        },
    )

    /** The groups a finding names, all of them: `allGroups`, else (an older finding) the named ones. */
    fun named(f: Finding?): List<String> =
        ((f?.details?.get("allGroups") ?: f?.details?.get("groups")) as? List<*>).orEmpty().filterIsInstance<String>()

    /** How many scans in a row each carried group has gone unread (ruling 994). */
    fun carriedScans(f: Finding?): Map<String, Int> =
        (f?.details?.get("carriedScans") as? Map<*, *>).orEmpty().mapNotNull { (k, v) -> (k as? String)?.let { it to ((v as? Number)?.toInt() ?: 0) } }.toMap()

    fun evaluate(g: GroupsFacts, open: Map<FindingKind, Finding>): Outcome {
        val candidates = mutableListOf<FindingCandidate>()
        val resolvable = mutableSetOf<FindingKind>()
        for (rule in RULES) {
            if (!rule.seen(g)) continue
            val complete = rule.complete(g)
            val flagged = g.rows.filter(rule.flagged)
            val flaggedEmails = flagged.map { it.email }.toSet()
            val checked = g.rows.filter(rule.checked).map { it.email }.toSet()
            val previous = open[rule.kind]
            val before = named(previous) - checked - flaggedEmails
            // Ruling 994: a named group the complete list no longer has is gone; one carried unread too long drops out.
            val absent = before.filter { it in g.scan.absentGroups }
            val carriedFor = carriedScans(previous)
            val stillUnread = (before - absent.toSet()).sorted()
            val stale = if (complete) emptyList() else stillUnread.filter { (carriedFor[it] ?: 0) + 1 > MAX_CARRY_SCANS }
            val carriedAll = if (complete) emptyList() else stillUnread - stale.toSet()
            val room = (ALL_KEPT - flaggedEmails.size).coerceAtLeast(0)
            val carried = carriedAll.take(room)
            val overflow = carriedAll.size - carried.size
            val names = (flaggedEmails.sorted() + carried)
            if (names.isEmpty()) {
                if (!complete && previous != null) resolvable += rule.kind
                continue
            }
            val details = mapOf(
                "groups" to names.take(MAX_NAMED), "moreGroups" to (names.size - MAX_NAMED).coerceAtLeast(0), "count" to names.size,
                "allGroups" to names, "atLeast" to !complete, "notRechecked" to carried.size,
                "carriedScans" to carried.associateWith { (carriedFor[it] ?: 0) + 1 },
                "droppedAbsent" to if (complete) 0 else absent.size, "droppedStale" to stale.size + overflow,
            ) + rule.extra(flagged)
            candidates += FindingCandidate(rule.kind, SubjectType.DOMAIN, null, null, null, null, null, Confidence.HIGH, details)
        }
        return Outcome(candidates, resolvable)
    }
}
