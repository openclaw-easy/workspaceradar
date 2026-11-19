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
    /** Ruling 197: the add-on releases among [released], whose figure is stated apart from the plan's qualifier. Empty in a message queued before this field. */
    val releasedAddOns: BriefingAmount = BriefingAmount.NONE,
) {
    val empty: Boolean get() = released.empty && undone == 0 && notThrough == 0

    /**
     * The releases' monthly figure as the email may state it: only when every counted release is priced in the facts'
     * currency. A subtotal beside an unpriced release would read as the whole (Rule 3). A function, not a property, so it
     * is not frozen with the facts.
     */
    fun statedMonthlyMinor(): Long? = released.monthlyMinor?.takeIf { released.count > 0 && released.unpricedCount == 0 }

    /** The stated figure was fed by a list-price estimate: the email then carries the list-price note. */
    fun statedFigureEstimated(): Boolean = statedMonthlyMinor() != null && released.estimated

    companion object {
        val NONE = BriefingDone(BriefingAmount.NONE, 0, 0, null, null)
    }
}

/** A release's monthly figure, from its proposal, in the facts' currency; [estimated] when a list price fed it. */
data class DoneFigure(val monthlyMinor: Long, val estimated: Boolean)

/** Pure. */
object BriefingDoneBuilder {
    private val NOT_THROUGH = setOf(ActionOutcome.FAILED, ActionOutcome.UNKNOWN_OUTCOME, ActionOutcome.SKIPPED_CHANGED)

    /**
     * [priceOf] is null for a release whose figure is unknown or in another currency: counted, never summed. [isAddOn]: the
     * release was of an add-on (ruling 197), counted again apart in [BriefingDone.releasedAddOns].
     */
    fun build(
        actions: List<ActionRecord>, since: Instant, zone: ZoneId, now: Instant, isAddOn: (ActionRecord) -> Boolean = { false },
        priceOf: (ActionRecord) -> DoneFigure?,
    ): BriefingDone {
        val window = actions.filter { a -> a.finishedAt?.let { !it.isBefore(since) && !it.isAfter(now) } == true }
        val undoneIds = window.filter { it.outcome == ActionOutcome.DONE && it.undoOfActionId != null }.mapNotNull { it.undoOfActionId }.toSet()
        val releases = window.filter {
            it.kind == ProposalKind.RELEASE_LICENCE && it.undoOfActionId == null && it.outcome == ActionOutcome.DONE && it.id !in undoneIds
        }
        fun amount(of: List<ActionRecord>): BriefingAmount {
            val prices = of.map(priceOf)
            val priced = prices.filterNotNull()
            return BriefingAmount(of.size, priced.takeIf { it.isNotEmpty() }?.sumOf { it.monthlyMinor }, prices.count { it == null }, priced.any { it.estimated })
        }
        val undoUntil = releases.mapNotNull { it.finishedAt?.plus(ActionRules.UNDO_WINDOW) }.filter { it.isAfter(now) }.minOrNull()
        return BriefingDone(
            released = amount(releases),
            releasedAddOns = amount(releases.filter(isAddOn)),
            undone = window.count { it.undoOfActionId != null && it.outcome == ActionOutcome.DONE },
            notThrough = window.count { it.outcome in NOT_THROUGH },
            undoUntil = undoUntil?.atZone(zone)?.toLocalDate(),
            since = since.atZone(zone).toLocalDate(),
        )
    }

    /**
     * (seat, SKU) pairs Radar released among [actions]: the CHANGES part does not count them again. Given the actions that
     * finished within the change set's own two scans, not the DONE window: rescans run on their own schedule, so a release
     * the previous briefing already reported can still sit between this briefing's two scans.
     */
    fun releasedSeatSkus(actions: List<ActionRecord>): Set<Pair<UUID, String>> {
        // An undone release is the undo's to report, as in [build]: the seat is then in one part, not none.
        val undoneIds = actions.filter { it.outcome == ActionOutcome.DONE && it.undoOfActionId != null }.mapNotNull { it.undoOfActionId }.toSet()
        return actions.filter { it.id !in undoneIds && it.kind == ProposalKind.RELEASE_LICENCE && it.undoOfActionId == null && it.outcome == ActionOutcome.DONE }
            .mapNotNull { a -> a.subjectId?.let { s -> a.skuId?.let { k -> s to k } } }.toSet()
    }
}
