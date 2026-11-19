package com.licencereclaim.history

import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.dormancy.DormancyState.ACTIVE
import com.licencereclaim.dormancy.DormancyState.DORMANT
import com.licencereclaim.dormancy.DormancyState.UNKNOWN
import com.licencereclaim.pricing.PriceProvenance
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

class ChangeEngineTest {

    private val engine = ChangeEngine()
    private val a = UUID.fromString("00000000-0000-0000-0000-00000000000a")
    private val b = UUID.fromString("00000000-0000-0000-0000-00000000000b")
    private val c = UUID.fromString("00000000-0000-0000-0000-00000000000c")

    private fun snap(
        day: Int,
        states: Map<UUID, DormancyState>,
        skus: Map<UUID, Set<String>>,
        costs: Map<Pair<UUID, String>, LineCost> = emptyMap(),
        threshold: Int = 90,
        archived: Set<UUID>? = emptySet(),
        degraded: Set<UUID> = emptySet(),
    ) = ScanSnapshot(
        jobId = UUID.nameUUIDFromBytes("job-$day".toByteArray()),
        startedAt = Instant.parse("2026-09-01T00:00:00Z").plusSeconds(86_400L * day),
        thresholdDays = threshold,
        stateBySeat = states,
        skusBySeat = skus,
        costBySeatSku = costs,
        archivedSeats = archived,
        degradedSeats = degraded,
    )

    // ---- Partial scans (2026-10-13): a degraded verdict is never half of a transition ----

    @Test
    fun `a seat judged on incomplete evidence on either side makes no dormancy transition`() {
        val skus = mapOf(a to setOf("s"), b to setOf("s"), c to setOf("s"))
        val first = snap(0, mapOf(a to ACTIVE, b to ACTIVE, c to DORMANT), skus, degraded = setOf(b))
        val second = snap(7, mapOf(a to DORMANT, b to DORMANT, c to ACTIVE), skus, degraded = setOf(c))

        val change = engine.compare(first, second)

        assertThat(change.becameDormant).describedAs("b was degraded at the first scan").containsExactly(a)
        assertThat(change.returnedToActivity).describedAs("c was degraded at the second scan").isEmpty()
    }

    @Test
    fun `a release does not depend on confidence, since the licence list is a fact either way`() {
        val first = snap(0, mapOf(a to DORMANT), mapOf(a to setOf("sku-std")),
            mapOf((a to "sku-std") to LineCost(1380, PriceProvenance.LIST_PRICE_ESTIMATE)), degraded = setOf(a))
        val second = snap(7, mapOf(a to ACTIVE), mapOf(a to emptySet()), degraded = setOf(a))

        assertThat(engine.compare(first, second).released.map { it.seatId to it.monthlyMinor }).containsExactly(a to 1380L)
    }

    @Test
    fun `a dormant seat that was archived is not a release -- its licence became an Archived User licence`() {
        // Archiving swaps the Workspace SKU for an Archived User SKU (product 101034) the scan never
        // fetches, so the seat looks licence-free. It still costs money: nothing is banked.
        val first = snap(0, mapOf(a to DORMANT, b to DORMANT), mapOf(a to setOf("sku-std"), b to setOf("sku-std")),
            mapOf((a to "sku-std") to LineCost(1380, PriceProvenance.LIST_PRICE_ESTIMATE), (b to "sku-std") to LineCost(1380, PriceProvenance.LIST_PRICE_ESTIMATE)))
        val second = snap(7, emptyMap(), emptyMap(), archived = setOf(a))

        assertThat(engine.compare(first, second).released.map { it.seatId }).containsExactly(b)
    }

    @Test
    fun `when the later scan could not tell who was archived, a seat that left the judged roster is not banked`() {
        val first = snap(0, mapOf(a to DORMANT, b to DORMANT), mapOf(a to setOf("sku-std"), b to setOf("base", "addon")))
        // a is gone from the verdicts (archived or deleted, we cannot tell); b is still judged.
        val second = snap(7, mapOf(b to DORMANT), mapOf(b to setOf("base")), archived = null)

        assertThat(engine.compare(first, second).released.map { it.seatId to it.skuId }).containsExactly(b to "addon")
    }

    @Test
    fun `a licence on a dormant seat that is gone next scan is released, valued at the earlier line`() {
        val first = snap(0, mapOf(a to DORMANT), mapOf(a to setOf("sku-std")), mapOf((a to "sku-std") to LineCost(1380, PriceProvenance.LIST_PRICE_ESTIMATE)))
        val second = snap(7, emptyMap(), emptyMap())

        val released = engine.compare(first, second).released
        assertThat(released).hasSize(1)
        with(released.single()) {
            assertThat(seatId).isEqualTo(a)
            assertThat(skuId).isEqualTo("sku-std")
            assertThat(monthlyMinor).isEqualTo(1380)
            assertThat(provenance).isEqualTo(PriceProvenance.LIST_PRICE_ESTIMATE)
            assertThat(fromJobId).isEqualTo(first.jobId)
            assertThat(toJobId).isEqualTo(second.jobId)
            assertThat(releasedBy).isEqualTo(second.startedAt)
        }
    }

    @Test
    fun `a licence removed from an active or unknown seat is not claimed as a release`() {
        val first = snap(0, mapOf(a to ACTIVE, b to UNKNOWN), mapOf(a to setOf("s"), b to setOf("s")))
        val second = snap(7, emptyMap(), emptyMap())
        assertThat(engine.compare(first, second).released).isEmpty()
    }

    @Test
    fun `only the SKU that went away is released, not one still held`() {
        val first = snap(0, mapOf(a to DORMANT), mapOf(a to setOf("base", "addon")))
        val second = snap(7, mapOf(a to DORMANT), mapOf(a to setOf("base")))
        val released = engine.compare(first, second).released
        assertThat(released.map { it.skuId }).containsExactly("addon")
        // No savings line for it: unpriced, never zero.
        assertThat(released.single().monthlyMinor).isNull()
        assertThat(released.single().provenance).isEqualTo(PriceProvenance.UNPRICED)
    }

    @Test
    fun `dormancy transitions are read in both directions, and UNKNOWN is never a transition`() {
        val first = snap(0, mapOf(a to ACTIVE, b to DORMANT, c to UNKNOWN), mapOf(a to setOf("s"), b to setOf("s"), c to setOf("s")))
        val second = snap(7, mapOf(a to DORMANT, b to ACTIVE, c to DORMANT), mapOf(a to setOf("s"), b to setOf("s"), c to setOf("s")))
        val change = engine.compare(first, second)
        assertThat(change.becameDormant).containsExactly(a)
        assertThat(change.returnedToActivity).containsExactly(b)
        assertThat(change.released).isEmpty()
        assertThat(change.thresholdChanged).isFalse()
    }

    @Test
    fun `a threshold change suppresses transitions but still reports releases`() {
        val first = snap(0, mapOf(a to ACTIVE, b to DORMANT), mapOf(a to setOf("s"), b to setOf("s")), threshold = 90)
        val second = snap(7, mapOf(a to DORMANT), mapOf(a to setOf("s")), threshold = 30)
        val change = engine.compare(first, second)
        assertThat(change.thresholdChanged).isTrue()
        assertThat(change.becameDormant).isEmpty()
        assertThat(change.released.map { it.seatId }).containsExactly(b)
    }

    @Test
    fun `releases since the first scan come from consecutive pairs only, so nothing is counted twice`() {
        val s0 = snap(0, mapOf(a to DORMANT, b to DORMANT), mapOf(a to setOf("s"), b to setOf("s")))
        val s1 = snap(7, mapOf(b to DORMANT), mapOf(b to setOf("s")))
        val s2 = snap(14, emptyMap(), emptyMap())
        val released = engine.releasedSinceFirst(listOf(s0, s1, s2))
        assertThat(released.map { it.seatId to it.toJobId }).containsExactly(a to s1.jobId, b to s2.jobId)
    }

    /**
     * Starter -> Standard, or Google migrating a legacy SKU id, is an edition change: the seat
     * still costs money, usually more. Counting the old SKU as released would claim a saving
     * for every dormant seat in a domain that just upgraded.
     */
    @Test
    fun `a dormant seat moved to a different edition has not released a licence`() {
        val first = snap(0, mapOf(a to DORMANT), mapOf(a to setOf("starter")), mapOf((a to "starter") to LineCost(700, PriceProvenance.LIST_PRICE_ESTIMATE)))
        val second = snap(7, mapOf(a to DORMANT), mapOf(a to setOf("standard")))

        assertThat(engine.compare(first, second).released).isEmpty()
    }

    /** Released, handed back after a complaint, released again: one licence, saved once. */
    @Test
    fun `a licence released, reassigned and released again is counted once, at its latest release`() {
        val s0 = snap(0, mapOf(a to DORMANT), mapOf(a to setOf("s")), mapOf((a to "s") to LineCost(1380, PriceProvenance.LIST_PRICE_ESTIMATE)))
        val s1 = snap(7, emptyMap(), emptyMap())
        val s2 = snap(14, mapOf(a to DORMANT), mapOf(a to setOf("s")), mapOf((a to "s") to LineCost(1380, PriceProvenance.LIST_PRICE_ESTIMATE)))
        val s3 = snap(21, emptyMap(), emptyMap())

        val released = engine.releasedSinceFirst(listOf(s0, s1, s2, s3))

        assertThat(released.map { it.seatId to it.toJobId }).containsExactly(a to s3.jobId)
    }

    @Test
    fun `a licence released and then reassigned is no longer counted as released`() {
        val s0 = snap(0, mapOf(a to DORMANT), mapOf(a to setOf("s")))
        val s1 = snap(7, emptyMap(), emptyMap())
        val s2 = snap(14, mapOf(a to ACTIVE), mapOf(a to setOf("s")))

        assertThat(engine.releasedSinceFirst(listOf(s0, s1, s2))).isEmpty()
    }

    @Test
    fun `fewer than two scans release nothing`() {
        assertThat(engine.releasedSinceFirst(emptyList())).isEmpty()
        assertThat(engine.releasedSinceFirst(listOf(snap(0, mapOf(a to DORMANT), mapOf(a to setOf("s")))))).isEmpty()
    }

    @Test
    fun `scans must be given oldest first`() {
        assertThatThrownBy { engine.compare(snap(7, emptyMap(), emptyMap()), snap(0, emptyMap(), emptyMap())) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    // ---- Spec 2026-11-19 §1: a flip caused by the measure, not the person ----

    @Test
    fun `a flip caused by gaining the keys is counted apart, once`() {
        val before = snap(0, mapOf(a to DormancyState.DORMANT, b to DormancyState.DORMANT), emptyMap())
        val gained = snap(7, mapOf(a to DormancyState.ACTIVE, b to DormancyState.ACTIVE), emptyMap())
            .copy(mailAppSignalsRead = true, signalSetChanged = true, mailAppOnlyActiveSeats = setOf(a))
        val change = engine.compare(before, gained)
        assertThat(change.nowCountedActive).containsExactly(a)
        assertThat(change.returnedToActivity).containsExactly(b)

        val next = snap(14, mapOf(a to DormancyState.ACTIVE, b to DormancyState.ACTIVE), emptyMap())
            .copy(mailAppSignalsRead = true, signalSetChanged = false, mailAppOnlyActiveSeats = setOf(a))
        val after = engine.compare(gained, next)
        assertThat(after.nowCountedActive).isEmpty()
        assertThat(after.returnedToActivity).isEmpty()
    }

    @Test
    fun `losing the keys does not report a mail-app-only reader as having become inactive`() {
        val read = snap(0, mapOf(a to DormancyState.ACTIVE, b to DormancyState.ACTIVE), emptyMap())
            .copy(mailAppSignalsRead = true, mailAppOnlyActiveSeats = setOf(a))
        val lost = snap(7, mapOf(a to DormancyState.DORMANT, b to DormancyState.DORMANT), emptyMap())
            .copy(mailAppSignalsRead = false, signalSetChanged = true)
        assertThat(engine.compare(read, lost).becameDormant).containsExactly(b)
    }

    @Test
    fun `without a change of signal set a mail-app-only seat coming back is a plain return`() {
        val before = snap(0, mapOf(a to DormancyState.DORMANT), emptyMap()).copy(mailAppSignalsRead = true)
        val after = snap(7, mapOf(a to DormancyState.ACTIVE), emptyMap()).copy(mailAppSignalsRead = true, mailAppOnlyActiveSeats = setOf(a))
        val change = engine.compare(before, after)
        assertThat(change.returnedToActivity).containsExactly(a)
        assertThat(change.nowCountedActive).isEmpty()
    }
}
