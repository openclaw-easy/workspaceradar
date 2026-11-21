package com.licencereclaim.groups

import com.licencereclaim.agent.FindingKind
import com.licencereclaim.google.GroupMember
import com.licencereclaim.google.GroupPartRead
import com.licencereclaim.google.GroupRead
import com.licencereclaim.google.GroupSettingsValues
import com.licencereclaim.google.GroupsListing
import com.licencereclaim.google.GroupsRead
import com.licencereclaim.persistence.GroupsReadStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

/** Groups audit spec §3, rulings 952, 957, 959-964: the pure reduction of one read to what is stored. */
class GroupsAuditorTest {
    private val at = Instant.parse("2026-11-21T08:00:00Z")
    private val alice = UUID.randomUUID()
    private val leaver = UUID.randomUUID()
    private val seats = mapOf("u-alice" to GroupSeat(alice, false), "u-leaver" to GroupSeat(leaver, true))
    private val own = setOf("acme.test")

    private fun member(id: String?, domain: String?, role: String = "MEMBER", type: String = "USER") = GroupMember(id, domain, role, type)
    private fun settings(join: String = "INVITED_CAN_JOIN", view: String = "ALL_MEMBERS_CAN_VIEW", post: String = "ALL_MEMBERS_CAN_POST", external: Boolean? = false) =
        GroupSettingsValues(join, view, "ALL_MEMBERS_CAN_VIEW", post, external)
    private fun group(email: String, members: List<GroupMember> = emptyList(), s: GroupSettingsValues? = settings(), read: GroupPartRead = GroupPartRead.READ) =
        GroupRead("id-$email", email, email.substringBefore('@'), members.size, s, if (s == null) "HTTP_404" else null, members, read)
    private fun listing(
        vararg g: GroupRead, listed: Int = g.size, complete: Boolean = true, settingsStop: String? = null, membersStop: String? = null,
        listedIds: Set<String> = emptySet(), listedDomains: Set<String> = emptySet(),
    ) = GroupsListing(listed, complete, if (complete) null else GroupsRead.PAGE_CAP, g.toList(), true, settingsStop, membersStop, listedIds, listedDomains)

    @Test
    fun `outside members are counted by domain, and an own domain, a subdomain, a domain user or everyone-in-the-domain never are`() {
        val g = group(
            "team@acme.test",
            listOf(
                member("u-alice", "acme.test", "OWNER"), member("x1", "partner.test"), member("x2", "partner.test"), member("x3", "gmail.com"),
                member("x4", "eu.acme.test"), member("u-alice", "alias.test"), member(null, null, type = "CUSTOMER"), member("x5", null),
                member("g1", "partner.test", type = "GROUP"),
            ),
        )
        val (_, rows) = GroupsAuditor.reduce(listing(g), seats, own, groupsGranted = true, settingsGranted = true, readAt = at)
        val r = rows.single()
        assertThat(r.outsideMembers).isEqualTo(4)
        assertThat(r.outsideDomains).containsExactly("partner.test", "gmail.com")
        assertThat(r.owners).isOne()
        assertThat(r.leaverSeatIds).isEmpty()
    }

    @Test
    fun `a group owned only by leavers is that, a group with no owner is not, and leavers who are members are kept as seats`() {
        val leaverOwned = group("old@acme.test", listOf(member("u-leaver", "acme.test", "OWNER"), member("u-alice", "acme.test")))
        val noOwner = group("none@acme.test", listOf(member("u-alice", "acme.test")))
        val partial = group("cut@acme.test", listOf(member("u-leaver", "acme.test", "OWNER")), read = GroupPartRead.PARTIAL)
        val (_, rows) = GroupsAuditor.reduce(listing(leaverOwned, noOwner, partial), seats, own, true, true, at)
        val byEmail = rows.associateBy { it.email }
        assertThat(GroupsAuditor.ownedByLeavers(byEmail.getValue("old@acme.test"))).isTrue()
        assertThat(byEmail.getValue("old@acme.test").leaverSeatIds).containsExactly(leaver)
        assertThat(GroupsAuditor.ownedByLeavers(byEmail.getValue("none@acme.test"))).isFalse()
        assertThat(GroupsAuditor.noOwner(byEmail.getValue("none@acme.test"))).isTrue()
        assertThat(GroupsAuditor.ownedByLeavers(byEmail.getValue("cut@acme.test"))).describedAs("not from a cut-short read").isFalse()
        assertThat(GroupsAuditor.noOwner(byEmail.getValue("cut@acme.test"))).isFalse()
    }

    @Test
    fun `a member group that is one of ours is inside, by id or by a listed group's domain, even past the examined ones (fix wave M-6)`() {
        val g = group(
            "parent@acme.test",
            listOf(member("g-nested", "groups-only.test", type = "GROUP"), member("g-other", "listed-only.test", type = "GROUP"), member("g-out", "partner.test", type = "GROUP")),
        )
        val (_, rows) = GroupsAuditor.reduce(listing(g, listed = 300, listedIds = setOf("g-nested"), listedDomains = setOf("listed-only.test")), seats, own, true, true, at)
        assertThat(rows.single().outsideMembers).isOne()
        assertThat(rows.single().outsideDomains).containsExactly("partner.test")
    }

    @Test
    fun `anyone can join is open to the internet only when the group allows outside members (fix wave I-4)`() {
        val (_, rows) = GroupsAuditor.reduce(
            listing(
                group("ext@acme.test", s = settings(join = "ANYONE_CAN_JOIN", external = true)), group("inside@acme.test", s = settings(join = "ANYONE_CAN_JOIN", external = false)),
                group("unsaid@acme.test", s = settings(join = "ANYONE_CAN_JOIN", external = null)),
            ),
            seats, own, true, true, at,
        )
        assertThat(rows.filter(GroupsAuditor::openToInternet).map { it.email }).containsExactly("ext@acme.test")
        assertThat(rows.filter(GroupsAuditor::anyoneCanJoinInside).map { it.email }).containsExactly("inside@acme.test", "unsaid@acme.test")
    }

    @Test
    fun `open means anyone can join (with outsiders allowed) or view, anyone can post is only shown, and unknown values are never open`() {
        val (_, rows) = GroupsAuditor.reduce(
            listing(
                group("join@acme.test", s = settings(join = "ANYONE_CAN_JOIN", external = true)), group("view@acme.test", s = settings(view = "ANYONE_CAN_VIEW")),
                group("post@acme.test", s = settings(post = "ANYONE_CAN_POST")), group("unread@acme.test", s = null),
            ),
            seats, own, true, true, at,
        )
        val byEmail = rows.associateBy { it.email }
        assertThat(rows.filter(GroupsAuditor::openToInternet).map { it.email }).containsExactlyInAnyOrder("join@acme.test", "view@acme.test")
        assertThat(GroupsAuditor.anyoneCanPost(byEmail.getValue("post@acme.test"))).isTrue()
        assertThat(byEmail.getValue("unread@acme.test").settingsRead).isFalse()
        assertThat(byEmail.getValue("unread@acme.test").whoCanJoin).isNull()
    }

    @Test
    fun `statuses say what was read, a cap is never complete, and the not-granted and failed rows claim nothing`() {
        val (full, _) = GroupsAuditor.reduce(listing(group("a@acme.test")), seats, own, true, true, at)
        assertThat(listOf(full.listStatus, full.settingsStatus, full.membersStatus)).containsOnly(GroupsReadStatus.READ)
        assertThat(full.settingsComplete && full.membersComplete).isTrue()

        val (capped, _) = GroupsAuditor.reduce(listing(group("a@acme.test"), listed = 250), seats, own, true, true, at)
        assertThat(capped.everyGroupExamined).isFalse()
        assertThat(capped.reason).contains("groups:GROUP_CAP")
        assertThat(GroupsFacts.unavailable(GroupsFacts(capped, emptyList()))).containsExactlyInAnyOrderElementsOf(FindingKind.GROUPS_KINDS)

        val (stopped, _) = GroupsAuditor.reduce(
            listing(group("a@acme.test", s = null), settingsStop = GroupsRead.SERVICE_DISABLED), seats, own, true, true, at,
        )
        assertThat(stopped.settingsStatus).isEqualTo(GroupsReadStatus.NOT_ENABLED)
        assertThat(GroupsFacts.unavailable(GroupsFacts(stopped, emptyList()))).containsExactly(FindingKind.GROUP_OPEN_TO_INTERNET)

        val (noSettings, _) = GroupsAuditor.reduce(listing(group("a@acme.test", s = null)), seats, own, true, settingsGranted = false, readAt = at)
        assertThat(noSettings.settingsStatus).isEqualTo(GroupsReadStatus.NOT_GRANTED)

        val (refused, rows) = GroupsAuditor.reduce(GroupsListing.unavailable(GroupsRead.PERMISSION_DENIED, true), seats, own, true, true, at)
        assertThat(rows).isEmpty()
        assertThat(listOf(refused.listStatus, refused.settingsStatus, refused.membersStatus)).containsOnly(GroupsReadStatus.PERMISSION_DENIED)

        val (token, _) = GroupsAuditor.reduce(GroupsListing.unavailable(GroupsRead.SCOPE_INSUFFICIENT, true), seats, own, true, true, at)
        assertThat(token.listStatus).describedAs("a token without the scope is not a refusal").isEqualTo(GroupsReadStatus.NOT_GRANTED)

        val (none, _) = GroupsAuditor.reduce(null, seats, own, groupsGranted = false, settingsGranted = false, readAt = at)
        assertThat(none.listStatus).isEqualTo(GroupsReadStatus.NOT_GRANTED)
        assertThat(GroupsFacts.unavailable(null)).isEqualTo(FindingKind.GROUPS_KINDS)

        val failed = GroupsAuditor.failed(at, true, "X")
        assertThat(GroupsFacts.unavailable(GroupsFacts(failed, emptyList()))).isEqualTo(FindingKind.GROUPS_KINDS)
    }

    @Test
    fun `an empty domain is read in full and claims no group`() {
        val (scan, rows) = GroupsAuditor.reduce(listing(), seats, own, true, true, at)
        assertThat(rows).isEmpty()
        assertThat(scan.settingsComplete && scan.membersComplete).isTrue()
    }

    @Test
    fun `at most five outside domains are kept, the most members first, the rest counted`() {
        val members = listOf("a", "b", "b", "c", "d", "e", "f", "f", "f").mapIndexed { i, d -> member("x$i", "$d.test") }
        val (_, rows) = GroupsAuditor.reduce(listing(group("big@acme.test", members)), seats, own, true, true, at)
        assertThat(rows.single().outsideDomains).containsExactly("f.test", "b.test", "a.test", "c.test", "d.test")
        assertThat(rows.single().moreOutsideDomains).isOne()
    }
}
