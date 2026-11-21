package com.licencereclaim.drive

import com.licencereclaim.google.DriveEvent
import com.licencereclaim.google.DriveLogEvents
import com.licencereclaim.persistence.DriveNews
import com.licencereclaim.persistence.DriveSharingScanRecord
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Drive sharing spec §2.5: "new on S" is said once, across P's boundary, with a capped boundary, a name P did not read, a first look. */
class DriveNewsTest {
    private val own = setOf("x.test")
    private val alice = UUID.randomUUID()
    private val seats = mapOf("alice@x.test" to alice)
    private val pEnd = Instant.parse("2026-11-18T08:00:00Z")
    private val sEnd = Instant.parse("2026-11-21T08:00:00Z")

    private fun e(key: String, name: String, at: Instant, file: String, vararg params: Pair<String, String>) =
        DriveEvent(key, name, at, "alice@x.test", "USER", file, "document", "alice@x.test", false, params.toMap())

    private fun link(key: String, at: Instant, file: String = key) = e(key, DriveLogEvents.VISIBILITY, at, file, "new_value" to "people_with_link")
    private fun outside(key: String, at: Instant, target: String, file: String = key) =
        e(key, DriveLogEvents.USER_ACCESS, at, file, "new_value" to "can_view", "target_user" to target)
    private fun member(key: String, at: Instant, target: String) = DriveEvent(
        key, DriveLogEvents.MEMBERSHIP, at, "alice@x.test", "USER", null, null, null, false,
        mapOf("membership_change_type" to "add_to_shared_drive", "added_role" to "writer", "target_user" to target),
    )

    private fun p(keys: List<String> = emptyList(), complete: Boolean = true, read: Set<String> = DriveLogEvents.NAMES.toSet(), partial: Set<String> = emptySet()) =
        DriveSharingScanRecord(
            true, null, pEnd.minus(Duration.ofDays(30)), pEnd, read - partial, partial, DriveLogEvents.NAMES.toSet() - read - partial, emptySet(),
            0, 0, emptyMap(), DriveNews.NONE, keys, complete,
        )

    private fun news(previous: DriveSharingScanRecord?, readNow: Set<String> = DriveLogEvents.NAMES.toSet(), vararg events: DriveEvent): DriveNews =
        DriveAggregator.news(DriveAggregator.owners(events.toList(), seats, own).counted, previous, readNow, sEnd)

    @Test
    fun `after P's end is new, P's last hour only when its key is not in P's boundary, and nothing after S's own end`() {
        val n = news(
            p(keys = listOf("seen")), DriveLogEvents.NAMES.toSet(),
            link("old", pEnd.minus(Duration.ofHours(2))),
            link("seen", pEnd.minusSeconds(600)),
            link("late", pEnd.minusSeconds(300)),
            link("after", pEnd.plusSeconds(60)),
            link("future", sEnd.plusSeconds(60)),
        )
        assertThat(n.link).isEqualTo(2)
        assertThat(n.since).describedAs("the earliest start used: P's last hour (Batch A review 5)").isEqualTo(pEnd.minus(Duration.ofHours(1)))
        assertThat(n.firstLook).isFalse()
        assertThat(n.incomplete).isFalse()
    }

    @Test
    fun `with P's boundary over its cap, only what came after P's end counts`() {
        val n = news(p(complete = false), DriveLogEvents.NAMES.toSet(), link("late", pEnd.minusSeconds(300)), link("after", pEnd.plusSeconds(60)))
        assertThat(n.link).isEqualTo(1)
        assertThat(n.since).isEqualTo(pEnd)
    }

    @Test
    fun `a name P did not read falls back to the 7 days before S, for that name only`() {
        val unreadInP = p(read = DriveLogEvents.NAMES.toSet() - DriveLogEvents.USER_ACCESS)
        val n = news(
            unreadInP, DriveLogEvents.NAMES.toSet(),
            outside("o-in-p", pEnd.minus(Duration.ofDays(1)), "a@partner.example"),
            outside("o-old", sEnd.minus(Duration.ofDays(8)), "b@other.example"),
            link("l-in-p", pEnd.minus(Duration.ofDays(1))),
        )
        assertThat(n.outside).isEqualTo(1)
        assertThat(n.outsideDomains).isEqualTo(1)
        assertThat(n.link).describedAs("a name P read is measured against P").isZero()
        assertThat(n.since).describedAs("the unread name's 7 days are the earliest start used").isEqualTo(sEnd.minus(Duration.ofDays(7)))
        // A PARTIAL name in P counts as read there: missed at worst, never said twice.
        val partialInP = p(partial = setOf(DriveLogEvents.USER_ACCESS))
        assertThat(news(partialInP, DriveLogEvents.NAMES.toSet(), outside("o-in-p", pEnd.minus(Duration.ofDays(1)), "a@partner.example")).outside).isZero()
    }

    @Test
    fun `a first look counts the 7 days before S, files and domains and people once, and says when S is incomplete`() {
        val n = news(
            null, DriveLogEvents.NAMES.toSet() - DriveLogEvents.USER_ACCESS_HR,
            link("l1", sEnd.minus(Duration.ofDays(2)), file = "f1"), link("l2", sEnd.minus(Duration.ofDays(1)), file = "f1"),
            link("l3", sEnd.minus(Duration.ofDays(8)), file = "f3"),
            outside("o1", sEnd.minus(Duration.ofDays(1)), "a@partner.example", file = "f4"),
            outside("o2", sEnd.minus(Duration.ofDays(1)), "b@partner.example", file = "f5"),
            member("m1", sEnd.minus(Duration.ofDays(1)), "c@agency.example"),
            member("m2", sEnd.minus(Duration.ofDays(1)), "c@agency.example"),
        )
        assertThat(n.firstLook).isTrue()
        assertThat(n.since).isEqualTo(sEnd.minus(Duration.ofDays(7)))
        assertThat(listOf(n.link, n.outside, n.outsideDomains, n.members)).containsExactly(1, 2, 1, 1)
        assertThat(n.incomplete).isTrue()
    }

    @Test
    fun `since never reaches before S's own window, when the previous read is older than 30 days (final review 6)`() {
        val sStart = sEnd.minus(Duration.ofDays(30))
        val old = p().copy(windowStart = sEnd.minus(Duration.ofDays(70)), windowEnd = sEnd.minus(Duration.ofDays(40)))
        val n = DriveAggregator.news(DriveAggregator.owners(listOf(link("l1", sEnd.minus(Duration.ofDays(2)))), seats, own).counted, old, DriveLogEvents.NAMES.toSet(), sEnd, sStart)
        assertThat(n.since).isEqualTo(sStart)
        assertThat(n.link).isEqualTo(1)
        // A recent P is not moved.
        assertThat(DriveAggregator.since(p(), sEnd, sStart)).isEqualTo(pEnd.minus(Duration.ofHours(1)))
    }

    @Test
    fun `the boundary keeps the counted exposures of S's last hour, and none past a thousand`() {
        val counted = DriveAggregator.owners(listOf(
            link("in", sEnd.minusSeconds(60)), link("edge", sEnd.minus(Duration.ofHours(1))), link("out", sEnd.minus(Duration.ofHours(2))),
            link("future", sEnd.plusSeconds(1)),
        ), seats, own).counted
        assertThat(DriveAggregator.boundary(counted, sEnd)).isEqualTo(listOf("in") to true)
        val many = DriveAggregator.owners((1..1001).map { link("k$it", sEnd.minusSeconds(it.toLong())) }, seats, own).counted
        assertThat(DriveAggregator.boundary(many, sEnd)).isEqualTo(emptyList<String>() to false)
        val thousand = DriveAggregator.owners((1..1000).map { link("k$it", sEnd.minusSeconds(it.toLong())) }, seats, own).counted
        assertThat(DriveAggregator.boundary(thousand, sEnd).first).hasSize(1000)
    }
}
