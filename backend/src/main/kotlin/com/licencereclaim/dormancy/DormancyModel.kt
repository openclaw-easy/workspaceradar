package com.licencereclaim.dormancy

import java.time.Instant
import java.time.LocalDate
import java.util.UUID

enum class DormancyState { DORMANT, ACTIVE, UNKNOWN }

enum class Confidence { HIGH, DEGRADED }

/** One activity signal read from one usage report. [lastActiveAt] is null when the report
 *  covered this seat but showed no interaction. */
data class ActivitySignal(
    val signalKey: String,
    val reportDate: LocalDate,
    val lastActiveAt: Instant?,
)

data class SeatActivityInput(
    val seatId: UUID,
    val createdAt: Instant,
    val suspended: Boolean,
    val signals: List<ActivitySignal>,
    /** Report dates the pipeline intended to sample. */
    val sampledDates: Set<LocalDate>,
    /** Report dates the pipeline actually retrieved. A shortfall degrades confidence. */
    val fetchedDates: Set<LocalDate>,
    /** False when this seat appeared in none of the retrieved reports. */
    val presentInAnyReport: Boolean,
    /** False when the snapshot-date report was fetched and does not mention this seat. */
    val presentInSnapshotReport: Boolean,
)

data class DormancyVerdict(
    val seatId: UUID,
    val state: DormancyState,
    val lastActivityAt: Instant?,
    /** Days since the last OBSERVED ACTIVITY, independent of [state]. A suspended seat may be
     *  DORMANT while reporting recent activity; null when no activity was ever observed. */
    val daysInactive: Int?,
    val thresholdDays: Int,
    val determiningSignal: String?,
    val confidence: Confidence,
    val suspended: Boolean,
)
