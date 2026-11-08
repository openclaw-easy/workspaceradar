package com.licencereclaim.agent

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

class BriefingDoneTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val now = Instant.parse("2026-11-09T06:00:00Z")
    private val since = Instant.parse("2026-11-02T06:00:00Z")

    private fun action(kind: ProposalKind, outcome: ActionOutcome, finished: Instant?, undoOf: UUID? = null, sku: String? = "1010020027") =
        ActionRecord(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), kind, UUID.randomUUID(), sku, "Google-Apps", null, null,
            outcome, null, "admin@x.test", finished, undoOf, finished ?: now, finished)

    private fun release(finished: Instant?, outcome: ActionOutcome = ActionOutcome.DONE) = action(ProposalKind.RELEASE_LICENCE, outcome, finished)

    @Test
    fun `releases done in the window are counted and priced`() {
        val a = release(Instant.parse("2026-11-03T10:00:00Z"))
        val b = release(Instant.parse("2026-11-05T10:00:00Z"))
        val d = BriefingDoneBuilder.build(listOf(a, b), since, zone, now) { DoneFigure(1440L, false) }
        assertThat(d.released).isEqualTo(BriefingAmount(2, 2880L, 0, false))
        assertThat(d.undoUntil).isEqualTo(LocalDate.of(2026, 11, 17))
        assertThat(d.since).isEqualTo(LocalDate.of(2026, 11, 2))
    }

    @Test
    fun `an undone release is not counted as released, the undo is`() {
        val a = release(Instant.parse("2026-11-03T10:00:00Z"))
        val undo = action(ProposalKind.REASSIGN_LICENCE, ActionOutcome.DONE, Instant.parse("2026-11-04T10:00:00Z"), undoOf = a.id)
        val d = BriefingDoneBuilder.build(listOf(a, undo), since, zone, now) { DoneFigure(1440L, false) }
        assertThat(d.released.count).isEqualTo(0)
        assertThat(d.undone).isEqualTo(1)
        assertThat(d.undoUntil).isNull()
    }

    @Test
    fun `failed, unknown and skipped are one not-through count`() {
        val t = Instant.parse("2026-11-03T10:00:00Z")
        val d = BriefingDoneBuilder.build(
            listOf(release(t, ActionOutcome.FAILED), release(t, ActionOutcome.UNKNOWN_OUTCOME), release(t, ActionOutcome.SKIPPED_CHANGED)),
            since, zone, now,
        ) { DoneFigure(1440L, false) }
        assertThat(d.notThrough).isEqualTo(3)
        assertThat(d.released.empty).isTrue()
    }

    @Test
    fun `running and out-of-window actions are ignored`() {
        val d = BriefingDoneBuilder.build(
            listOf(release(null, ActionOutcome.RUNNING), release(Instant.parse("2026-11-01T10:00:00Z"))),
            since, zone, now,
        ) { DoneFigure(1440L, false) }
        assertThat(d.empty).isTrue()
    }

    @Test
    fun `an unpriced release is counted, not summed`() {
        val d = BriefingDoneBuilder.build(listOf(release(Instant.parse("2026-11-03T10:00:00Z"))), since, zone, now) { null }
        assertThat(d.released).isEqualTo(BriefingAmount(1, null, 1, false))
    }

    @Test
    fun `a list-price figure marks the sum estimated`() {
        val a = release(Instant.parse("2026-11-03T10:00:00Z"))
        val b = release(Instant.parse("2026-11-04T10:00:00Z"))
        val d = BriefingDoneBuilder.build(listOf(a, b), since, zone, now) { r -> DoneFigure(1440L, r.id == b.id) }
        assertThat(d.released).isEqualTo(BriefingAmount(2, 2880L, 0, true))
        assertThat(d.statedMonthlyMinor()).isEqualTo(2880L)
        assertThat(d.statedFigureEstimated()).isTrue()
    }

    @Test
    fun `with one release unpriced no figure is stated`() {
        val a = release(Instant.parse("2026-11-03T10:00:00Z"))
        val b = release(Instant.parse("2026-11-04T10:00:00Z"))
        val d = BriefingDoneBuilder.build(listOf(a, b), since, zone, now) { r -> DoneFigure(1440L, true).takeIf { r.id == a.id } }
        assertThat(d.released).isEqualTo(BriefingAmount(2, 1440L, 1, true))
        assertThat(d.statedMonthlyMinor()).isNull()
        assertThat(d.statedFigureEstimated()).isFalse()
    }

    @Test
    fun `no undo date once every window has closed`() {
        val d = BriefingDoneBuilder.build(listOf(release(now.minusSeconds(20L * 86400))), now.minusSeconds(30L * 86400), zone, now) { DoneFigure(1440L, false) }
        assertThat(d.released.count).isEqualTo(1)
        assertThat(d.undoUntil).isNull()
    }

    @Test
    fun `a release that was undone is in neither released set, so the seat is in one part`() {
        val a = release(Instant.parse("2026-11-03T10:00:00Z"))
        val undo = action(ProposalKind.REASSIGN_LICENCE, ActionOutcome.DONE, Instant.parse("2026-11-04T10:00:00Z"), undoOf = a.id)
        assertThat(BriefingDoneBuilder.releasedSeatSkus(listOf(a, undo))).isEmpty()
    }

    @Test
    fun `released seat and SKU pairs leave out undos and failures`() {
        val a = release(Instant.parse("2026-11-03T10:00:00Z"))
        val failed = release(Instant.parse("2026-11-03T10:00:00Z"), ActionOutcome.FAILED)
        val undoOfOther = action(ProposalKind.REASSIGN_LICENCE, ActionOutcome.DONE, Instant.parse("2026-11-04T10:00:00Z"), undoOf = UUID.randomUUID())
        assertThat(BriefingDoneBuilder.releasedSeatSkus(listOf(a, failed, undoOfOther))).containsExactly(a.subjectId!! to "1010020027")
    }
}
