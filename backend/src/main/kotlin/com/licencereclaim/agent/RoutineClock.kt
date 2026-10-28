package com.licencereclaim.agent

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.time.temporal.IsoFields

/**
 * When each scheduled routine is due (spec §2.4). Pure: the caller passes the tenant's local
 * date and time, so the same instant gives every tenant its own Monday morning.
 *
 * A period key names one delivery. `agent_message` is unique per (tenant, routine, period), so
 * a sweep that runs twice, or two instances sweeping at once, queue one message per period.
 */
object RoutineClock {
    /** Nobody wants a briefing in the small hours: every routine waits for this local time. */
    val SEND_FROM: LocalTime = LocalTime.of(7, 0)

    /** Days before renewal at which the countdown speaks, nearest last. */
    val RENEWAL_THRESHOLDS = listOf(90L, 30L, 7L)

    fun periodKey(kind: RoutineKind, local: LocalDateTime, renewalDate: LocalDate?): String? = when (kind) {
        RoutineKind.WEEKLY_BRIEFING -> {
            val d = local.toLocalDate()
            "%04d-W%02d".format(d.get(IsoFields.WEEK_BASED_YEAR), d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR))
        }
        RoutineKind.MONTHLY_SAVINGS_STATEMENT -> "%04d-%02d".format(local.year, local.monthValue)
        RoutineKind.RENEWAL_COUNTDOWN -> renewalDate?.let { date ->
            val days = ChronoUnit.DAYS.between(local.toLocalDate(), date)
            // The nearest threshold not yet passed: 50 days out is the 90-day notice, 20 days out the 30-day one.
            RENEWAL_THRESHOLDS.lastOrNull { days in 0..it }?.let { "R$it|$date" }
        }
        // Keyed by the scan that produced the changes, not by the calendar.
        RoutineKind.CHANGES -> null
    }

    /**
     * When the next period of [kind] opens after [local] (strictly later), or null for a routine
     * without a fixed calendar (CHANGES, and the renewal countdown, whose thresholds hang on a date).
     */
    fun nextOpens(kind: RoutineKind, local: LocalDateTime): LocalDateTime? = when (kind) {
        RoutineKind.WEEKLY_BRIEFING -> local.toLocalDate().with(DayOfWeek.MONDAY).atTime(SEND_FROM)
            .let { if (it.isAfter(local)) it else it.plusWeeks(1) }
        RoutineKind.MONTHLY_SAVINGS_STATEMENT -> local.toLocalDate().withDayOfMonth(1).atTime(SEND_FROM)
            .let { if (it.isAfter(local)) it else it.plusMonths(1) }
        RoutineKind.RENEWAL_COUNTDOWN, RoutineKind.CHANGES -> null
    }

    fun isDue(kind: RoutineKind, local: LocalDateTime, lastPeriod: String?, renewalDate: LocalDate?): Boolean {
        val key = periodKey(kind, local, renewalDate) ?: return false
        if (key == lastPeriod) return false
        val opensAt = when (kind) {
            RoutineKind.WEEKLY_BRIEFING -> local.toLocalDate().with(DayOfWeek.MONDAY).atTime(SEND_FROM)
            RoutineKind.MONTHLY_SAVINGS_STATEMENT -> local.toLocalDate().withDayOfMonth(1).atTime(SEND_FROM)
            RoutineKind.RENEWAL_COUNTDOWN -> local.toLocalDate().atTime(SEND_FROM)
            RoutineKind.CHANGES -> return false
        }
        return !local.isBefore(opensAt)
    }
}
