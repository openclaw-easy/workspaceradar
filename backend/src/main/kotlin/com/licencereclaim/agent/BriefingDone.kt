package com.licencereclaim.agent

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** What Radar did since the last weekly briefing (spec 2026-11-07 §1.2). Counts, figures and dates only. */
data class BriefingDone(
    val released: BriefingAmount,
    val undone: Int,
    val notThrough: Int,
    /** The earliest day an undo of a counted release is still open until; null when none is. */
    val undoUntil: LocalDate?,
    /** The day the window starts, for "Since 2 November". */
    val since: LocalDate?,
) {
    val empty: Boolean get() = released.empty && undone == 0 && notThrough == 0

    companion object {
        val NONE = BriefingDone(BriefingAmount.NONE, 0, 0, null, null)
    }
}

/** Pure. */
object BriefingDoneBuilder {
    private val NOT_THROUGH = setOf(ActionOutcome.FAILED, ActionOutcome.UNKNOWN_OUTCOME, ActionOutcome.SKIPPED_CHANGED)

    fun build(actions: List<ActionRecord>, since: Instant, zone: ZoneId, now: Instant, priceOf: (ActionRecord) -> Long?): BriefingDone {
        val window = actions.filter { a -> a.finishedAt?.let { !it.isBefore(since) && !it.isAfter(now) } == true }
        val undoneIds = window.filter { it.outcome == ActionOutcome.DONE && it.undoOfActionId != null }.mapNotNull { it.undoOfActionId }.toSet()
        val releases = window.filter {
            it.kind == ProposalKind.RELEASE_LICENCE && it.undoOfActionId == null && it.outcome == ActionOutcome.DONE && it.id !in undoneIds
        }
        val prices = releases.map(priceOf)
        val undoUntil = releases.mapNotNull { it.finishedAt?.plus(ActionRules.UNDO_WINDOW) }.filter { it.isAfter(now) }.minOrNull()
        return BriefingDone(
            released = BriefingAmount(releases.size, prices.filterNotNull().takeIf { it.isNotEmpty() }?.sum(), prices.count { it == null }, false),
            undone = window.count { it.undoOfActionId != null && it.outcome == ActionOutcome.DONE },
            notThrough = window.count { it.outcome in NOT_THROUGH },
            undoUntil = undoUntil?.atZone(zone)?.toLocalDate(),
            since = since.atZone(zone).toLocalDate(),
        )
    }

    /** (seat, SKU) pairs Radar released in the window: the CHANGES part does not count them again. */
    fun releasedSeatSkus(actions: List<ActionRecord>): Set<Pair<UUID, String>> {
        // An undone release is the undo's to report, as in [build]: the seat is then in one part, not none.
        val undoneIds = actions.filter { it.outcome == ActionOutcome.DONE && it.undoOfActionId != null }.mapNotNull { it.undoOfActionId }.toSet()
        return actions.filter { it.id !in undoneIds && it.kind == ProposalKind.RELEASE_LICENCE && it.undoOfActionId == null && it.outcome == ActionOutcome.DONE }
            .mapNotNull { a -> a.subjectId?.let { s -> a.skuId?.let { k -> s to k } } }.toSet()
    }
}
