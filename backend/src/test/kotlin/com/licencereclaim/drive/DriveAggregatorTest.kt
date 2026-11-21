package com.licencereclaim.drive

import com.licencereclaim.google.DriveEvent
import com.licencereclaim.google.DriveLogEvents
import com.licencereclaim.persistence.DriveOwnerKind
import com.licencereclaim.persistence.DriveOwnerRow
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

/** Drive sharing spec §2.3-§2.4: files once per kind per owner, folders, through a folder, restricted again, and whose row. */
class DriveAggregatorTest {
    private val own = setOf("x.test")
    private val alice = UUID.randomUUID()
    private val bob = UUID.randomUUID()
    private val seats = mapOf("alice@x.test" to alice, "bob@x.test" to bob)
    private var n = 0

    private fun at(hour: Int) = Instant.parse("2026-11-20T00:00:00Z").plusSeconds(hour * 3600L)

    private fun e(
        name: String, file: String?, hour: Int, vararg params: Pair<String, String>,
        owner: String? = "alice@x.test", shared: Boolean = false, actor: String? = "alice@x.test", docType: String? = "document",
    ) = DriveEvent("k${n++}", name, at(hour), actor, "USER", file, docType, owner, shared, params.toMap())

    private fun link(file: String?, hour: Int, name: String = DriveLogEvents.VISIBILITY, owner: String? = "alice@x.test", shared: Boolean = false, actor: String? = "alice@x.test", docType: String? = "document") =
        e(name, file, hour, "new_value" to "people_with_link", owner = owner, shared = shared, actor = actor, docType = docType)
    private fun public(file: String, hour: Int, owner: String = "alice@x.test") = e(DriveLogEvents.VISIBILITY, file, hour, "new_value" to "public_on_the_web", owner = owner)
    private fun narrowed(file: String, hour: Int, owner: String = "alice@x.test", actor: String = "alice@x.test") =
        e(DriveLogEvents.VISIBILITY, file, hour, "new_value" to "private", owner = owner, actor = actor)
    private fun published(file: String, hour: Int) = e(DriveLogEvents.PUBLISH, file, hour, "new_publish_visibility" to "public_on_the_web")
    private fun unpublished(file: String, hour: Int) = e(DriveLogEvents.PUBLISH, file, hour, "new_value" to "none")
    private fun shared(file: String, hour: Int, target: String, owner: String = "bob@x.test") =
        e(DriveLogEvents.USER_ACCESS, file, hour, "new_value" to "can_view", "target_user" to target, owner = owner, actor = owner)

    private fun rows(vararg events: DriveEvent) = DriveAggregator.owners(events.toList(), seats, own)
    private fun row(events: List<DriveEvent>, kind: DriveOwnerKind = DriveOwnerKind.SEAT, seat: UUID? = alice): DriveOwnerRow =
        DriveAggregator.owners(events, seats, own).rows.single { it.kind == kind && it.seatId == seat }

    @Test
    fun `a file counts once per kind per owner, however many events it has`() {
        val r = row(listOf(
            public("f1", 1), public("f1", 2),
            e(DriveLogEvents.ACCESS_SCOPE, "f1", 2, "old_value" to "none", "new_value" to "can_view", "visibility" to "public_on_the_web"),
            link("f2", 3), link("f2", 4), link("f1", 5),
            published("f3", 6), published("f3", 7),
            shared("f4", 8, "a@partner.example", owner = "alice@x.test"), shared("f4", 8, "b@partner.example", owner = "alice@x.test"),
            shared("f5", 9, "c@gmail.com", owner = "alice@x.test"),
        ))
        assertThat(listOf(r.publicFiles, r.linkFiles, r.publishedFiles, r.outsideFiles)).containsExactly(1, 2, 1, 2)
        assertThat(r.outsideFileDomains).containsExactly("gmail.com", "partner.example")
        assertThat(r.memberDomains).isEmpty()
        assertThat(r.firstAt).isEqualTo(at(1))
        assertThat(r.lastAt).isEqualTo(at(9))
    }

    @Test
    fun `folders are counted, and a file only ever changed through a folder is counted as through a folder`() {
        val r = row(listOf(
            link("folder1", 1, docType = "folder"),
            link("child1", 1, name = DriveLogEvents.VISIBILITY_HR),
            e(DriveLogEvents.ACCESS_SCOPE_HR, "child2", 1, "old_value" to "none", "new_value" to "can_view", "visibility" to "people_with_link"),
            // A child also changed on its own is not "through a folder".
            link("child3", 1, name = DriveLogEvents.VISIBILITY_HR), link("child3", 2),
        ))
        assertThat(r.linkFiles).isEqualTo(4)
        assertThat(r.folders).isEqualTo(1)
        assertThat(r.viaFolder).isEqualTo(2)
        assertThat(r.openViaFolder).isEqualTo(2)
        assertThat(r.openFolders).isEqualTo(1)
    }

    @Test
    fun `a row with outside files and outside members keeps their domains apart (Batch B review 10)`() {
        val r = row(listOf(
            e(DriveLogEvents.USER_ACCESS, "f1", 1, "new_value" to "can_view", "target_user" to "a@partner.example", owner = "alice@x.test", shared = true),
            e(DriveLogEvents.MEMBERSHIP, null, 2, "membership_change_type" to "add_to_shared_drive", "added_role" to "reader",
                "target_user" to "c@agency.example", owner = null),
        ), kind = DriveOwnerKind.SHARED_DRIVE)
        assertThat(r.outsideFiles).isEqualTo(1)
        assertThat(r.outsideMembers).isEqualTo(1)
        assertThat(r.outsideFileDomains).containsExactly("partner.example")
        assertThat(r.memberDomains).containsExactly("agency.example")
    }

    @Test
    fun `the open-only folder counts leave out files shared outside, through a folder or not (Batch B review 9)`() {
        val r = row(listOf(
            link("child1", 1, name = DriveLogEvents.VISIBILITY_HR),
            e(DriveLogEvents.USER_ACCESS_HR, "child2", 1, "new_value" to "can_view", "target_user" to "a@partner.example"),
            e(DriveLogEvents.USER_ACCESS, "folder2", 1, "new_value" to "can_view", "target_user" to "a@partner.example", docType = "folder"),
            public("f3", 2),
        ))
        assertThat(listOf(r.viaFolder, r.folders)).describedAs("every kind").containsExactly(2, 1)
        assertThat(listOf(r.openViaFolder, r.openFolders)).describedAs("open to anyone only").containsExactly(1, 0)
    }

    @Test
    fun `restricted again needs the latest link or publish event to be a narrowing after the exposure`() {
        val r = row(listOf(
            link("again", 1), narrowed("again", 2),
            // A narrowing before the exposure does not count.
            narrowed("before", 1), link("before", 2),
            // Narrowed, then opened again.
            link("reopened", 1), narrowed("reopened", 2), public("reopened", 3),
            // Published and linked, only the publication taken back: still open through the link.
            published("both", 1), link("both", 1), unpublished("both", 2),
            published("unpub", 1), unpublished("unpub", 2),
            // The same instant is not "later".
            link("tie", 4), narrowed("tie", 4),
        ))
        assertThat(r.restrictedAgain).isEqualTo(2)
        assertThat(r.linkFiles).isEqualTo(5)
        assertThat(r.publishedFiles).isEqualTo(2)
        // Distinct files still open: before, reopened, both, tie (again and unpub were restricted again).
        assertThat(r.openFiles).isEqualTo(4)
    }

    @Test
    fun `the row is dated by every counted change, restrictions included, and the open dates by the open-to-anyone ones only (final review 2)`() {
        val r = row(listOf(shared("f1", 1, "a@partner.example", owner = "alice@x.test"), link("f2", 5), public("f3", 7), narrowed("f2", 9)))
        assertThat(r.firstAt).isEqualTo(at(1))
        assertThat(r.lastAt).describedAs("the restriction is a change the row counts").isEqualTo(at(9))
        assertThat(r.openFirstAt).isEqualTo(at(5))
        assertThat(r.openLastAt).isEqualTo(at(7))
        val outsideOnly = row(listOf(shared("f9", 2, "a@partner.example", owner = "alice@x.test")))
        assertThat(listOf(outsideOnly.openFirstAt, outsideOnly.openLastAt)).containsOnlyNulls()
    }

    @Test
    fun `a file made public, then link-shared, then restricted is no open file, though it counts in two kinds (Batch A review 2)`() {
        val r = row(listOf(public("f1", 1), link("f1", 2), narrowed("f1", 3)))
        assertThat(listOf(r.publicFiles, r.linkFiles, r.restrictedAgain)).containsExactly(1, 1, 1)
        assertThat(r.publicFiles + r.linkFiles - r.restrictedAgain).describedAs("the old formula").isEqualTo(1)
        assertThat(r.openFiles).isEqualTo(0)
        // A file only shared outside is never open to anyone.
        assertThat(row(listOf(shared("f9", 1, "a@partner.example", owner = "alice@x.test"))).openFiles).isEqualTo(0)
    }

    @Test
    fun `a shared drive item counts on the row of the seat that changed it, restricted again by whoever restricted it`() {
        val agg = rows(
            link("sd1", 1, owner = null, shared = true, actor = "alice@x.test"),
            narrowed("sd1", 2, owner = "ignored", actor = "bob@x.test").copy(ownerIsSharedDrive = true, owner = null),
            link("sd2", 1, owner = null, shared = true, actor = "outsider@partner.example"),
            e(DriveLogEvents.MEMBERSHIP, null, 3, "membership_change_type" to "add_to_shared_drive", "added_role" to "writer",
                "target_user" to "contractor@agency.example", owner = null, actor = "bob@x.test"),
            e(DriveLogEvents.MEMBERSHIP, null, 4, "membership_change_type" to "add_to_shared_drive", "added_role" to "reader",
                "target_user" to "contractor@agency.example", owner = null, actor = "bob@x.test"),
            e(DriveLogEvents.MEMBERSHIP, null, 4, "membership_change_type" to "add_to_shared_drive", "added_role" to "reader",
                "target_user" to "other@agency.example", owner = null, actor = "bob@x.test"),
        )
        val byAlice = agg.rows.single { it.kind == DriveOwnerKind.SHARED_DRIVE && it.seatId == alice }
        assertThat(byAlice.linkFiles).isEqualTo(1)
        assertThat(byAlice.restrictedAgain).isEqualTo(1)
        val byBob = agg.rows.single { it.kind == DriveOwnerKind.SHARED_DRIVE && it.seatId == bob }
        assertThat(byBob.outsideMembers).isEqualTo(2)
        assertThat(byBob.memberDomains).containsExactly("agency.example")
        assertThat(byBob.outsideFileDomains).isEmpty()
        assertThat(byBob.linkFiles).describedAs("a narrowing alone makes no count").isZero()
        assertThat(agg.rows.single { it.kind == DriveOwnerKind.SHARED_DRIVE && it.seatId == null }.linkFiles).isEqualTo(1)
    }

    @Test
    fun `owners outside the domain are skipped, unknown own owners share one row, and an address two seats hold matches neither`() {
        val agg = rows(
            link("o1", 1, owner = "owner@other-company.example"),
            shared("o2", 1, "client@partner.example", owner = "owner@other-company.example"),
            link("u1", 1, owner = "gone@x.test"),
            link("u2", 2, owner = null),
            link(null, 3, owner = "bob@x.test"), link(null, 4, owner = "bob@x.test"),
            narrowed("only-narrowed", 1, owner = "alice@x.test"),
        )
        assertThat(agg.outsideOwnerEvents).isEqualTo(2)
        assertThat(agg.rows.map { it.kind to it.seatId }).containsExactly(DriveOwnerKind.SEAT to bob, DriveOwnerKind.UNMATCHED to null)
        assertThat(agg.rows.single { it.kind == DriveOwnerKind.UNMATCHED }.linkFiles).isEqualTo(2)
        assertThat(agg.rows.single { it.kind == DriveOwnerKind.SEAT }.linkFiles).describedAs("no id: each event is its own file").isEqualTo(2)

        val twice = mapOf(UUID.randomUUID() to "Same@x.test", UUID.randomUUID() to "same@x.test", alice to "alice@x.test")
        assertThat(DriveAggregator.seatIndex(twice)).containsOnlyKeys("alice@x.test")
        assertThat(DriveAggregator.ownDomains("X.test", listOf("a@alias.test", "nobody"))).containsExactlyInAnyOrder("x.test", "alias.test")
    }

    @Test
    fun `an event Google sends twice counts once, and internal sharing never makes a row`() {
        val one = link("f1", 1)
        val agg = rows(one, one.copy(), shared("f2", 1, "carol@x.test"))
        assertThat(agg.counted).hasSize(1)
        assertThat(agg.rows.single().linkFiles).isEqualTo(1)
        assertThat(agg.toString()).doesNotContain("alice")
    }
}
