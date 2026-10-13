package com.licencereclaim.dormancy

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/**
 * Pure. Implements the decision table in the V1 design spec, section 8.
 *
 * The governing rule is that absence of data is UNKNOWN and never DORMANT: over-claiming
 * dormancy is the accuracy failure that would destroy the product's differentiator, so the
 * engine is deliberately biased toward under-claiming.
 */
class DormancyEngine {

    fun judge(input: SeatActivityInput, snapshotDate: LocalDate, thresholdDays: Int): DormancyVerdict {
        require(thresholdDays in MIN_THRESHOLD_DAYS..MAX_THRESHOLD_DAYS) {
            "threshold must be between $MIN_THRESHOLD_DAYS and $MAX_THRESHOLD_DAYS days, was $thresholdDays"
        }
        require(input.fetchedDates.containsAll(input.completeDates)) {
            "completeDates must be a subset of fetchedDates, but ${input.completeDates - input.fetchedDates} were not fetched"
        }

        val cutoff = snapshotDate.minusDays(thresholdDays.toLong()).atStartOfDay(ZoneOffset.UTC).toInstant()
        // Only signals that are the person doing something: mail arriving is not (2026-10-10 audit).
        val latest = input.signals.filter { it.countsAsUse && it.lastActiveAt != null }.maxByOrNull { it.lastActiveAt!! }
        val complete = input.completeDates.containsAll(input.sampledDates)
        val sampledConfidence = if (complete) Confidence.HIGH else Confidence.DEGRADED

        fun verdict(
            state: DormancyState,
            signal: String?,
            lastActivityAt: Instant? = latest?.lastActiveAt,
            confidence: Confidence,
        ) = DormancyVerdict(
            seatId = input.seatId,
            state = state,
            lastActivityAt = lastActivityAt,
            daysInactive = lastActivityAt?.let {
                ChronoUnit.DAYS.between(it.atZone(ZoneOffset.UTC).toLocalDate(), snapshotDate)
                    .toInt()
                    .coerceAtLeast(0)
            },
            thresholdDays = thresholdDays,
            determiningSignal = signal,
            confidence = confidence,
            suspended = input.suspended,
        )

        // 1. A suspended seat is already reclaimable, whatever else is true of it.
        if (input.suspended) return verdict(DormancyState.DORMANT, SUSPENDED_SIGNAL, confidence = Confidence.HIGH)

        // 2. A seat created inside the window has not existed long enough to look dormant.
        if (!input.createdAt.isBefore(cutoff)) {
            return verdict(DormancyState.ACTIVE, CREATION_SIGNAL, confidence = Confidence.HIGH)
        }

        // 3. Any signal inside the window means the seat is in use. Without the whole newest report
        // the state is still certain, but the last activity is only a lower bound -- the missing
        // part may hold a later one -- so the verdict is DEGRADED, and nothing that reads recency
        // from it (at-risk, history transitions) treats it as exact (live scan, 2026-10-13).
        if (latest != null && !latest.lastActiveAt!!.isBefore(cutoff)) {
            val recency = if (snapshotDate in input.completeDates) Confidence.HIGH else Confidence.DEGRADED
            return verdict(DormancyState.ACTIVE, latest.signalKey, confidence = recency)
        }

        // 4. No data at all about this seat is not evidence of dormancy.
        if (!input.presentInAnyReport) return verdict(DormancyState.UNKNOWN, null, confidence = sampledConfidence)

        // 4b. Absent from the newest report, which was fetched: we have no current data for this
        // seat, only older reports. That is missing data, not dormancy.
        if (!input.presentInSnapshotReport && snapshotDate in input.fetchedDates) {
            return verdict(DormancyState.UNKNOWN, null, confidence = Confidence.DEGRADED)
        }

        // 4c. The newest report was not fetched (pre-launch audit 2026-10-02), or only partly
        // landed (live scan 2026-10-13). It is the only one carrying the most recent ~30 days of
        // activity timestamps, so without all of it a user who came back last week -- in the very
        // application still missing -- looks idle. Activity it did show already returned ACTIVE
        // at 3; anything else is UNKNOWN, never priced. A missing or partial *older* date still
        // falls through to 5, at DEGRADED confidence.
        if (snapshotDate !in input.completeDates) {
            return verdict(DormancyState.UNKNOWN, null, confidence = Confidence.DEGRADED)
        }

        // 5. Genuinely dormant. Confidence reflects how completely we covered the window.
        return verdict(
            DormancyState.DORMANT,
            latest?.signalKey,
            confidence = sampledConfidence,
        )
    }

    companion object {
        const val MIN_THRESHOLD_DAYS = 30
        const val MAX_THRESHOLD_DAYS = 180
        const val DEFAULT_THRESHOLD_DAYS = 90
        private const val SUSPENDED_SIGNAL = "accounts:is_disabled"
        private const val CREATION_SIGNAL = "accounts:creation_time"
    }
}
