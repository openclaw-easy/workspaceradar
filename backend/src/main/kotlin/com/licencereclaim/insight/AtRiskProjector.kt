package com.licencereclaim.insight

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** A projection, never a verdict: never counted in savings (AI insights spec §2.2). */
data class AtRisk(val projectedDormantOn: LocalDate, val beforeRenewal: Boolean)

/**
 * The Kotlin definition of "at risk". `ScanResultRepository.AT_RISK` is the SQL twin used for
 * filtering. `SeatApiTest` checks the two agree on a real scan, so they can't drift apart.
 */
object AtRiskProjector {
    const val AT_RISK_AFTER_DAYS = 30L

    fun project(
        state: DormancyState,
        confidence: Confidence,
        lastActivityAt: Instant?,
        thresholdDays: Int,
        snapshotDate: LocalDate?,
        renewalDate: LocalDate?,
        today: LocalDate,
    ): AtRisk? {
        if (state != DormancyState.ACTIVE || confidence != Confidence.HIGH) return null
        if (lastActivityAt == null || snapshotDate == null) return null
        val lastDay = LocalDate.ofInstant(lastActivityAt, ZoneOffset.UTC)
        if (!lastDay.isBefore(snapshotDate.minusDays(AT_RISK_AFTER_DAYS))) return null
        val projected = lastDay.plusDays(thresholdDays.toLong())
        val beforeRenewal = renewalDate != null && !renewalDate.isBefore(today) && !projected.isAfter(renewalDate)
        return AtRisk(projected, beforeRenewal)
    }
}
