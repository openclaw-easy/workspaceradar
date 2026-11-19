package com.licencereclaim.adminlog

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.function.ThrowingSupplier
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Spec §1.4, §1.5: an address matches one seat, through the rename chain; two seats or none is unknown. */
class AdminLogMatcherTest {
    private val small = UUID.randomUUID()
    private val alice = UUID.randomUUID()
    private val t = Instant.parse("2026-10-01T09:30:00Z")

    @Test
    fun `an event under an old address reaches the seat through the rename, and a later one under it does not`() {
        val m = AdminLogMatcher(mapOf(small to "small@x.test"), listOf(Rename("small.old@x.test", "small@x.test", t)))
        assertThat(m.seatOf("Small.Old@x.test", t.minusSeconds(86_400))).isEqualTo(small)
        assertThat(m.seatOf("small.old@x.test", t)).describedAs("the rename itself is logged under the old address").isEqualTo(small)
        assertThat(m.seatOf("small.old@x.test", t.plusSeconds(60))).isNull()
        assertThat(m.seatOf("small@x.test", t.plusSeconds(60))).isEqualTo(small)
    }

    @Test
    fun `a chain of renames is followed, and a loop ends`() {
        val m = AdminLogMatcher(mapOf(small to "c@x.test"), listOf(Rename("a@x.test", "b@x.test", t), Rename("b@x.test", "c@x.test", t.plusSeconds(10))))
        assertThat(m.seatOf("a@x.test", t.minusSeconds(1))).isEqualTo(small)
        assertThat(m.current("a@x.test", t.minusSeconds(1))).isEqualTo("c@x.test")
        assertThat(m.seatOf("b@x.test", t.plusSeconds(5))).describedAs("b's own events between the two renames").isEqualTo(small)

        // Ruling (T4): real seats on both addresses, so a walk that never ends, or never starts, is seen.
        val seatA = UUID.randomUUID()
        val seatB = UUID.randomUUID()
        val loop = AdminLogMatcher(mapOf(seatA to "a@x.test", seatB to "b@x.test"), listOf(Rename("a@x.test", "b@x.test", t), Rename("b@x.test", "a@x.test", t)))
        val seat = assertTimeoutPreemptively(Duration.ofSeconds(5), ThrowingSupplier { loop.seatOf("a@x.test", t) })
        assertThat(seat).isIn(seatA, seatB, null)
        assertThat(assertTimeoutPreemptively(Duration.ofSeconds(5), ThrowingSupplier { loop.current("b@x.test", t) })).isIn("a@x.test", "b@x.test")
    }

    @Test
    fun `a rename given in mixed case or with spaces is followed as lower-cased`() {
        val m = AdminLogMatcher(mapOf(small to "small@x.test"), listOf(Rename(" Small.Old@X.test", "SMALL@x.test ", t)))
        assertThat(m.seatOf("small.old@x.test", t.minusSeconds(1))).isEqualTo(small)
        assertThat(m.current("SMALL.OLD@x.test", t)).isEqualTo("small@x.test")
    }

    @Test
    fun `an address two seats share, or none has, matches nothing`() {
        val m = AdminLogMatcher(mapOf(small to "reused@x.test", alice to "Reused@x.test"), emptyList())
        assertThat(m.seatOf("reused@x.test", t)).isNull()
        assertThat(m.seatOf("nobody@x.test", t)).isNull()
        assertThat(m.seatOf(null, t)).isNull()
        assertThat(m.seatOf("  ", t)).isNull()
    }

    @Test
    fun `renames are read from RENAME_USER events only, and a rename to itself or without a target is no rename`() {
        fun event(name: String, from: String?, to: String?) = com.licencereclaim.google.AdminLogEvent(
            "$t|q|$name|0", name, com.licencereclaim.google.AdminLogGroup.ACCOUNTS, t, "admin@x.test", "USER", from, null, to,
        )
        val renames = AdminLogMatcher.renamesOf(listOf(
            event("RENAME_USER", "a@x.test", "b@x.test"),
            event("RENAME_USER", "c@x.test", "c@x.test"),
            event("RENAME_USER", "d@x.test", null),
            event("SUSPEND_USER", "e@x.test", "f@x.test"),
        ))
        assertThat(renames).containsExactly(Rename("a@x.test", "b@x.test", t))
    }
}
