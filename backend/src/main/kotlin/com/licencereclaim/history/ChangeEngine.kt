package com.licencereclaim.history

import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.pricing.PriceProvenance
import java.time.Instant
import java.util.UUID

/** What one finished scan (COMPLETE or PARTIAL) found, reduced to what the history compares. */
data class ScanSnapshot(
    val jobId: UUID,
    val startedAt: Instant,
    val thresholdDays: Int,
    val stateBySeat: Map<UUID, DormancyState>,
    val skusBySeat: Map<UUID, Set<String>>,
    /** The savings line for a dormant seat's licence at this scan, keyed by (seat, sku). */
    val costBySeatSku: Map<Pair<UUID, String>, LineCost>,
    /** Seats archived at this scan; null when the scan did not record who was (no hygiene facts). */
    val archivedSeats: Set<UUID>? = emptySet(),
    /** Seats whose verdict at this scan was DEGRADED: judged on missing or partly landed reports. */
    val degradedSeats: Set<UUID> = emptySet(),
    /** Spec 2026-11-19 §1: this scan read the mail-app signals. False for one that dropped them or came before them. */
    val mailAppSignalsRead: Boolean = false,
    /** V40 `signal_set_changed`: this scan read a different signal set from the finished scan before it. */
    val signalSetChanged: Boolean = false,
    /** Seats ACTIVE on this scan only through a mail-app signal ([com.licencereclaim.persistence.ScanResultRepository.mailAppOnlyActiveSeats]). */
    val mailAppOnlyActiveSeats: Set<UUID> = emptySet(),
)

data class LineCost(val monthlyMinor: Long?, val provenance: PriceProvenance)

/**
 * A licence held by a DORMANT seat in [fromJobId] and no longer assigned to that seat in
 * [toJobId]. Valued at the earlier scan's savings line: what that licence cost while it sat idle.
 * We do not know who removed it or why, only that it is gone.
 */
data class ReleasedLicence(
    val seatId: UUID,
    val skuId: String,
    val monthlyMinor: Long?,
    val provenance: PriceProvenance,
    val fromJobId: UUID,
    val toJobId: UUID,
    val releasedBy: Instant,
)

data class ChangeSet(
    val from: ScanSnapshot,
    val to: ScanSnapshot,
    /** The two scans used different thresholds, so their verdicts are not comparable and no
     *  dormancy transition is reported. Releases still are: they do not depend on the threshold
     *  of the later scan. */
    val thresholdChanged: Boolean,
    val becameDormant: List<UUID>,
    val returnedToActivity: List<UUID>,
    val released: List<ReleasedLicence>,
    /** Spec 2026-11-19 §1: DORMANT to ACTIVE only because this scan started reading mail-app use. Not in [returnedToActivity]. */
    val nowCountedActive: List<UUID> = emptyList(),
)

/**
 * Pure: compares finished scans, COMPLETE or PARTIAL (docs/FEATURES.md, Batch 4 feature 2). Rule 9
 * applies. Every change is read off two scans we ran ourselves. An UNKNOWN verdict on either side
 * is never a transition, and a seat missing from a scan is not a transition either.
 *
 * PARTIAL scans count since 2026-10-13, when a domain whose Gmail data stayed partial for a week
 * would otherwise never have had a history. What keeps that honest:
 *  - a dormancy transition needs a HIGH-confidence verdict on both sides: a DEGRADED one rests on
 *    missing or partly landed reports, and a change it shows may be the gap, not the person;
 *  - a release rests on the licence list, which a usage-report gap does not touch, and on the
 *    earlier scan's dormant verdict, which is what the admin was shown and acted on.
 */
class ChangeEngine {

    fun compare(from: ScanSnapshot, to: ScanSnapshot): ChangeSet {
        require(from.startedAt <= to.startedAt) { "scans must be compared oldest first" }
        val thresholdChanged = from.thresholdDays != to.thresholdDays

        fun transitions(fromState: DormancyState, toState: DormancyState): List<UUID> =
            if (thresholdChanged) {
                emptyList()
            } else {
                from.stateBySeat
                    .filter { (seat, state) -> state == fromState && to.stateBySeat[seat] == toState }
                    .keys
                    .filter { it !in from.degradedSeats && it !in to.degradedSeats }
                    .sorted()
            }

        val released = from.skusBySeat
            .filter { (seat, _) -> from.stateBySeat[seat] == DormancyState.DORMANT }
            .flatMap { (seat, skus) ->
                // Archiving moves the seat onto an Archived User licence (product 101034), which
                // the scan never fetches, so its licences look gone. The seat still costs money
                // and is no release (audit B6). Archived seats are never judged, so a seat with no
                // verdict when we can't tell who was archived may be one: under-claim, not bank it.
                if (to.archivedSeats?.contains(seat) ?: (seat !in to.stateBySeat)) return@flatMap emptyList()
                val stillHeld = to.skusBySeat[seat].orEmpty()
                // A licence the seat did not hold before means an edition change (Starter to
                // Standard, a migrated SKU id), not a release: the seat still costs money,
                // usually more. Under-claim rather than book a saving that was never made.
                if ((stillHeld - skus).isNotEmpty()) return@flatMap emptyList()
                (skus - stillHeld).sorted().map { sku ->
                    val cost = from.costBySeatSku[seat to sku]
                    ReleasedLicence(
                        seatId = seat,
                        skuId = sku,
                        monthlyMinor = cost?.monthlyMinor,
                        provenance = cost?.provenance ?: PriceProvenance.UNPRICED,
                        fromJobId = from.jobId,
                        toJobId = to.jobId,
                        releasedBy = to.startedAt,
                    )
                }
            }
            .sortedWith(compareBy({ it.seatId }, { it.skuId }))

        // Spec 2026-11-19 §1 (rulings 165, 166): when the measure changed, a verdict that moved only because of it is not a
        // person coming back or leaving. Gained: said apart, once. Lost: a seat active only through a mail app is not "became inactive".
        val gained = to.signalSetChanged && to.mailAppSignalsRead && !from.mailAppSignalsRead
        val lost = to.signalSetChanged && from.mailAppSignalsRead && !to.mailAppSignalsRead
        val returned = transitions(DormancyState.DORMANT, DormancyState.ACTIVE)
        val counted = if (gained) returned.filter { it in to.mailAppOnlyActiveSeats } else emptyList()
        val dormant = transitions(DormancyState.ACTIVE, DormancyState.DORMANT)
            .let { d -> if (lost) d.filterNot { it in from.mailAppOnlyActiveSeats } else d }

        return ChangeSet(
            from = from,
            to = to,
            thresholdChanged = thresholdChanged,
            becameDormant = dormant,
            returnedToActivity = returned - counted.toSet(),
            released = released,
            nowCountedActive = counted,
        )
    }

    /**
     * Every licence released across consecutive pairs of [finishedOldestFirst] that is still
     * released as of the newest scan. A licence the seat holds again in a later scan is no
     * longer a saving, and one released twice (released, reassigned, released again) is one
     * saving, counted at its latest release. Fewer than two scans means there is nothing to
     * compare, which is an empty list, not a zero claim.
     */
    fun releasedSinceFirst(finishedOldestFirst: List<ScanSnapshot>): List<ReleasedLicence> {
        val standing = LinkedHashMap<Pair<UUID, String>, ReleasedLicence>()
        finishedOldestFirst.zipWithNext { a, b ->
            b.skusBySeat.forEach { (seat, skus) -> skus.forEach { standing.remove(seat to it) } }
            compare(a, b).released.forEach { standing[it.seatId to it.skuId] = it }
        }
        return standing.values.toList()
    }
}
