package com.licencereclaim.dormancy

import java.time.Instant
import java.time.LocalDate
import java.util.UUID

enum class DormancyState { DORMANT, ACTIVE, UNKNOWN }

enum class Confidence { HIGH, DEGRADED }

/** One activity signal read from one usage report. [lastActiveAt] is null when the report
 *  covered this seat but showed no interaction.
 *
 *  [countsAsUse] false marks a signal that is read and kept as evidence but proves nothing
 *  about the person: mail *arriving* in a mailbox (2026-10-10 audit). [DormancyEngine] never
 *  lets such a signal decide a verdict. */
data class ActivitySignal(
    val signalKey: String,
    val reportDate: LocalDate,
    val lastActiveAt: Instant?,
    val countsAsUse: Boolean = true,
)

data class SeatActivityInput(
    val seatId: UUID,
    val createdAt: Instant,
    val suspended: Boolean,
    val signals: List<ActivitySignal>,
    /** Report dates the pipeline intended to sample. */
    val sampledDates: Set<LocalDate>,
    /** Report dates the pipeline actually retrieved, fully or partly landed. Their activity counts. */
    val fetchedDates: Set<LocalDate>,
    /** False when this seat appeared in none of the retrieved reports. */
    val presentInAnyReport: Boolean,
    /** False when the snapshot-date report was fetched and does not mention this seat. */
    val presentInSnapshotReport: Boolean,
    /** The [fetchedDates] on which every application had landed (no partial-data warning), so the
     *  absence of activity on them is evidence. A shortfall against [sampledDates] degrades
     *  confidence; a snapshot outside it rules out DORMANT. Defaults to all of [fetchedDates]. */
    val completeDates: Set<LocalDate> = fetchedDates,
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
