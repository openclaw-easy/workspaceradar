package com.licencereclaim.agent

import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.GroupsReadStatus
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.scan.ReclamationCalculator
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant

/** Groups audit spec §4, rulings 952, 961, 963, 965: the three findings, their reviews, what a partial read keeps open. */
class GroupsFindingsTest : GroupsOnTestBase() {
    @Autowired lateinit var hook: AgentScanHook
    @Autowired lateinit var findings: FindingRepository
    @Autowired lateinit var proposals: ProposalRepository

    private fun openKinds(t: java.util.UUID) = findings.open(t).filter { it.kind in FindingKind.GROUPS_KINDS }.associateBy { it.kind }

    @Test
    fun `a full read raises one DOMAIN finding per kind and a review linking the Groups page`() {
        val (t, j) = runFixtureScan("groups-full")
        val leaver = ReclamationCalculator.seatIdFor(t, "bs-suspended-0")
        seedGroups(t, j, listOf(
            openGroup(), outsideGroup(), leaverGroup("old@fixture.example", leaver),
            openGroup("post@fixture.example").copy(whoCanJoin = "INVITED_CAN_JOIN", whoCanPost = "ANYONE_CAN_POST", owners = 0),
            // Ruling 981: anyone can join, outside members not allowed: never open to the internet.
            openGroup("inside@fixture.example").copy(allowExternal = false),
        ))
        hook.afterScan(t, jobs.find(t, j)!!)
        val open = openKinds(t)
        assertThat(open.keys).containsExactlyInAnyOrderElementsOf(FindingKind.GROUPS_KINDS)
        assertThat(open.values).allMatch { it.subjectType == SubjectType.DOMAIN && it.monthlyMinor == null }
        assertThat(open.getValue(FindingKind.GROUP_OPEN_TO_INTERNET).details["groups"]).isEqualTo(listOf("open@fixture.example"))
        assertThat(open.getValue(FindingKind.GROUP_OUTSIDE_MEMBERS).details["domains"]).isEqualTo(listOf("partner.test"))
        assertThat(open.getValue(FindingKind.GROUP_OWNED_BY_LEAVERS).details["leavers"]).isEqualTo(1)

        val reviews = proposals.open(t, Instant.now(), java.time.LocalDate.now()).filter { ProposalKey.about(it.key) in FindingKind.GROUPS_KINDS }
        assertThat(reviews).hasSize(3)
        assertThat(reviews).allMatch { it.kind == ProposalKind.REVIEW && it.reviewUrl == ProposalRules.CONSOLE_GROUPS }
        assertThat(reviews.map { it.explanation }).anyMatch { "1 group lets anyone on the internet join or read the conversations: open@fixture.example" in it }
        assertThat(reviews.map { it.explanation }).anyMatch { "1 group has members outside your domain: partners@fixture.example. 2 outside members in all (from partner.test)." in it }
        assertThat(reviews.map { it.explanation }).anyMatch { "1 group is owned only by suspended or archived accounts: old@fixture.example." in it }
    }

    @Test
    fun `a read that did not see every group raises with at least and resolves nothing, and a full read resolves`() {
        val (t, j1) = runFixtureScan("groups-partial")
        seedGroups(t, j1, listOf(openGroup()))
        hook.afterScan(t, jobs.find(t, j1)!!)
        assertThat(openKinds(t).keys).containsExactly(FindingKind.GROUP_OPEN_TO_INTERNET)

        val j2 = orchestrator.runNow(t, com.licencereclaim.google.FixtureDomain.THRESHOLD_DAYS, com.licencereclaim.google.FixtureDomain.client, com.licencereclaim.google.FixtureDomain.TODAY).id
        // 250 listed, 1 examined (the cap): "at least", the newly seen group first, the earlier one carried (not read again).
        seedGroups(t, j2, listOf(openGroup("other@fixture.example")), listed = 250, complete = true)
        hook.afterScan(t, jobs.find(t, j2)!!)
        val f = openKinds(t).getValue(FindingKind.GROUP_OPEN_TO_INTERNET)
        assertThat(f.details["atLeast"]).isEqualTo(true)
        assertThat(f.details["groups"]).isEqualTo(listOf("other@fixture.example", "open@fixture.example"))
        assertThat(f.details["notRechecked"]).isEqualTo(1)

        val j3 = orchestrator.runNow(t, com.licencereclaim.google.FixtureDomain.THRESHOLD_DAYS, com.licencereclaim.google.FixtureDomain.client, com.licencereclaim.google.FixtureDomain.TODAY).id
        seedGroups(t, j3, emptyList(), settings = GroupsReadStatus.FAILED, members = GroupsReadStatus.FAILED, listed = 0)
        hook.afterScan(t, jobs.find(t, j3)!!)
        assertThat(openKinds(t).keys).describedAs("a failed read is not 'closed'").containsExactly(FindingKind.GROUP_OPEN_TO_INTERNET)

        val j4 = orchestrator.runNow(t, com.licencereclaim.google.FixtureDomain.THRESHOLD_DAYS, com.licencereclaim.google.FixtureDomain.client, com.licencereclaim.google.FixtureDomain.TODAY).id
        seedGroups(t, j4, listOf(openGroup().copy(whoCanJoin = "INVITED_CAN_JOIN")))
        hook.afterScan(t, jobs.find(t, j4)!!)
        assertThat(openKinds(t)).describedAs("a full read with no open group resolves it").isEmpty()
    }

    @Test
    fun `a capped read drops a named group it read as fixed, carries one it could not read, and resolves when none is left (fix wave I-2)`() {
        val (t, j1) = runFixtureScan("groups-carry")
        seedGroups(t, j1, listOf(openGroup("a@fixture.example"), openGroup("b@fixture.example")))
        hook.afterScan(t, jobs.find(t, j1)!!)
        assertThat(openKinds(t).getValue(FindingKind.GROUP_OPEN_TO_INTERNET).details["allGroups"]).isEqualTo(listOf("a@fixture.example", "b@fixture.example"))

        fun rescan(rows: List<com.licencereclaim.persistence.GroupAuditRow>): java.util.UUID {
            val j = orchestrator.runNow(t, com.licencereclaim.google.FixtureDomain.THRESHOLD_DAYS, com.licencereclaim.google.FixtureDomain.client, com.licencereclaim.google.FixtureDomain.TODAY).id
            seedGroups(t, j, rows, listed = 265) // capped: never complete
            hook.afterScan(t, jobs.find(t, j)!!)
            return j
        }
        // a fixed and read; b not examined this time.
        rescan(listOf(openGroup("a@fixture.example").copy(whoCanJoin = "INVITED_CAN_JOIN")))
        val f = openKinds(t).getValue(FindingKind.GROUP_OPEN_TO_INTERNET)
        assertThat(f.details["groups"]).isEqualTo(listOf("b@fixture.example"))
        assertThat(f.details["notRechecked"]).isEqualTo(1)
        val review = proposals.open(t, Instant.now(), java.time.LocalDate.now()).single { ProposalKey.about(it.key) == FindingKind.GROUP_OPEN_TO_INTERNET }
        assertThat(review.explanation).doesNotContain("a@fixture.example").contains("b@fixture.example").contains("Radar could not check 1 of them again on this scan.")

        // b read and fixed too: nothing left to name, so the finding resolves although the read is still capped.
        rescan(listOf(openGroup("b@fixture.example").copy(whoCanJoin = "INVITED_CAN_JOIN")))
        assertThat(openKinds(t)).doesNotContainKey(FindingKind.GROUP_OPEN_TO_INTERNET)
    }

    @Test
    fun `a named group the complete list no longer has drops out with a plain line, and one carried too long too (re-review R-1)`() {
        val (t, j1) = runFixtureScan("groups-bounded")
        seedGroups(t, j1, listOf(openGroup("a@fixture.example"), openGroup("b@fixture.example"), openGroup("c@fixture.example")))
        hook.afterScan(t, jobs.find(t, j1)!!)
        fun rescan(rows: List<com.licencereclaim.persistence.GroupAuditRow>, absent: Set<String> = emptySet()) {
            val j = orchestrator.runNow(t, com.licencereclaim.google.FixtureDomain.THRESHOLD_DAYS, com.licencereclaim.google.FixtureDomain.client, com.licencereclaim.google.FixtureDomain.TODAY).id
            seedGroups(t, j, rows, listed = 265, absent = absent)
            hook.afterScan(t, jobs.find(t, j)!!)
        }
        fun review() = proposals.open(t, Instant.now(), java.time.LocalDate.now()).single { ProposalKey.about(it.key) == FindingKind.GROUP_OPEN_TO_INTERNET }.explanation
        // a deleted: gone from the complete list. b and c not examined: carried.
        rescan(listOf(openGroup("z@fixture.example").copy(whoCanJoin = "INVITED_CAN_JOIN")), absent = setOf("a@fixture.example"))
        var f = openKinds(t).getValue(FindingKind.GROUP_OPEN_TO_INTERNET)
        assertThat(f.details["allGroups"]).isEqualTo(listOf("b@fixture.example", "c@fixture.example"))
        assertThat(review()).contains("1 group named before no longer exists in Google and is left out.").doesNotContain("a@fixture.example")
        // b is re-read open each time (kept); c stays unread: carried for scans 1..4, dropped on the 5th unread scan.
        repeat(3) { rescan(listOf(openGroup("b@fixture.example"))) }
        f = openKinds(t).getValue(FindingKind.GROUP_OPEN_TO_INTERNET)
        assertThat(f.details["allGroups"]).isEqualTo(listOf("b@fixture.example", "c@fixture.example"))
        rescan(listOf(openGroup("b@fixture.example")))
        f = openKinds(t).getValue(FindingKind.GROUP_OPEN_TO_INTERNET)
        assertThat(f.details["allGroups"]).isEqualTo(listOf("b@fixture.example"))
        assertThat(review()).contains("1 group Radar could not check for several scans in a row is left out.")
    }

    @Test
    fun `a finding with groups read and groups carried says whose count it is (re-review R-3)`() {
        val f = Finding(java.util.UUID.randomUUID(), java.util.UUID.randomUUID(), FindingKind.GROUP_OUTSIDE_MEMBERS, SubjectType.DOMAIN, null, null, "k", null, null, null,
            com.licencereclaim.dormancy.Confidence.HIGH,
            mapOf("groups" to listOf("a@x.test", "b@x.test"), "count" to 2, "outsideMembers" to 3, "domains" to listOf("p.test"), "notRechecked" to 1, "atLeast" to true),
            Instant.EPOCH, Instant.EPOCH, java.util.UUID.randomUUID(), java.util.UUID.randomUUID(), null, null, AdminState.OPEN, null, null)
        assertThat(ProposalText.groups(f)).isEqualTo(
            "At least 2 groups have members outside your domain: a@x.test, b@x.test. 3 outside members in the groups Radar read this scan (from p.test). " +
                "Check that each still needs to be there. Radar could not check 1 of them again on this scan.",
        )
    }

    @Test
    fun `a part not read at all keeps the finding and its review says this scan could not check (fix wave N-7)`() {
        val (t, j1) = runFixtureScan("groups-unchecked")
        seedGroups(t, j1, listOf(openGroup()))
        hook.afterScan(t, jobs.find(t, j1)!!)
        val j2 = orchestrator.runNow(t, com.licencereclaim.google.FixtureDomain.THRESHOLD_DAYS, com.licencereclaim.google.FixtureDomain.client, com.licencereclaim.google.FixtureDomain.TODAY).id
        seedGroups(t, j2, emptyList(), list = GroupsReadStatus.PERMISSION_DENIED, settings = GroupsReadStatus.PERMISSION_DENIED, members = GroupsReadStatus.PERMISSION_DENIED, listed = 0, complete = false)
        hook.afterScan(t, jobs.find(t, j2)!!)
        assertThat(openKinds(t).keys).containsExactly(FindingKind.GROUP_OPEN_TO_INTERNET)
        val review = proposals.open(t, Instant.now(), java.time.LocalDate.now()).single { ProposalKey.about(it.key) == FindingKind.GROUP_OPEN_TO_INTERNET }
        assertThat(review.explanation).endsWith("This scan could not check these groups again.")
        assertThat(ProposalText.groups(review.let { openKinds(t).getValue(FindingKind.GROUP_OPEN_TO_INTERNET) }.copy(details = mapOf("groups" to listOf("x@y.test"), "count" to 1, "notRechecked" to 1)), unchecked = true))
            .describedAs("the last scan's 'not checked again' is not repeated as this scan's").doesNotContain("Radar could not check 1 of them")
    }

    @Test
    fun `the review text says plainly what to do`() {
        val f = { kind: FindingKind, details: Map<String, Any?> ->
            Finding(java.util.UUID.randomUUID(), java.util.UUID.randomUUID(), kind, SubjectType.DOMAIN, null, null, "k", null, null, null,
                com.licencereclaim.dormancy.Confidence.HIGH, details, Instant.EPOCH, Instant.EPOCH, java.util.UUID.randomUUID(), java.util.UUID.randomUUID(),
                null, null, AdminState.OPEN, null, null)
        }
        assertThat(ProposalText.groups(f(FindingKind.GROUP_OPEN_TO_INTERNET, mapOf("groups" to listOf("a@x.test", "b@x.test"), "moreGroups" to 3, "count" to 5, "atLeast" to true))))
            .isEqualTo("At least 5 groups let anyone on the internet join or read the conversations: a@x.test, b@x.test and 3 more. Check each group's settings.")
        assertThat(ProposalText.groups(f(FindingKind.GROUP_OUTSIDE_MEMBERS, mapOf("groups" to listOf("p@x.test"), "count" to 1, "outsideMembers" to 1, "domains" to emptyList<String>()))))
            .isEqualTo("1 group has members outside your domain: p@x.test. 1 outside member in all. Check that each still needs to be there.")
        assertThat(ProposalText.groups(f(FindingKind.GROUP_OUTSIDE_MEMBERS, mapOf("groups" to listOf("p@x.test"), "count" to 1, "outsideMembers" to 0, "notRechecked" to 1, "atLeast" to true))))
            .describedAs("carried only: no count of its own")
            .isEqualTo("At least 1 group has members outside your domain: p@x.test. Check that each still needs to be there. Radar could not check 1 of them again on this scan.")
    }
}
