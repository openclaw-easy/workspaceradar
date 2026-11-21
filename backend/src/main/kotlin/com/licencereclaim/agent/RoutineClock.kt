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

    /** Days before renewal at which the countdown speaks, nearest last. Reducing needs time, and Google's terms mention notice, so the last one is not left to the final week. */
    val RENEWAL_THRESHOLDS = listOf(90L, 30L, 16L)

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
        // Keyed by the scan that produced the changes, not by the calendar; the alert by the day its daily read ran.
        RoutineKind.CHANGES, RoutineKind.ADMIN_ALERT -> null
    }

    /** The renewal a countdown's period key names; null for any other key. */
    fun renewalDateOf(periodKey: String): LocalDate? =
        periodKey.takeIf { it.startsWith("R") }?.substringAfter('|', "")?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    /**
     * When the next period of [kind] opens after [local] (strictly later), or null for a routine
     * without a fixed calendar (CHANGES, and the renewal countdown, whose thresholds hang on a date).
     */
    fun nextOpens(kind: RoutineKind, local: LocalDateTime): LocalDateTime? = when (kind) {
        RoutineKind.WEEKLY_BRIEFING -> local.toLocalDate().with(DayOfWeek.MONDAY).atTime(SEND_FROM)
            .let { if (it.isAfter(local)) it else it.plusWeeks(1) }
        RoutineKind.MONTHLY_SAVINGS_STATEMENT -> local.toLocalDate().withDayOfMonth(1).atTime(SEND_FROM)
            .let { if (it.isAfter(local)) it else it.plusMonths(1) }
        RoutineKind.RENEWAL_COUNTDOWN, RoutineKind.CHANGES, RoutineKind.ADMIN_ALERT -> null
    }

    fun isDue(kind: RoutineKind, local: LocalDateTime, lastPeriod: String?, renewalDate: LocalDate?): Boolean {
        val key = periodKey(kind, local, renewalDate) ?: return false
        if (key == lastPeriod) return false
        val opensAt = when (kind) {
            RoutineKind.WEEKLY_BRIEFING -> local.toLocalDate().with(DayOfWeek.MONDAY).atTime(SEND_FROM)
            RoutineKind.MONTHLY_SAVINGS_STATEMENT -> local.toLocalDate().withDayOfMonth(1).atTime(SEND_FROM)
            RoutineKind.RENEWAL_COUNTDOWN -> local.toLocalDate().atTime(SEND_FROM)
            RoutineKind.CHANGES, RoutineKind.ADMIN_ALERT -> return false
        }
        return !local.isBefore(opensAt)
    }

    /** How close the next period must be for switching a routine on to skip the catch-up. */
    const val CATCH_UP_SKIP_HOURS = 24L

    /**
     * The period to record as done when [kind] is switched on at [local], or null to let the next
     * sweep send the catch-up for the current period at once. Skipped only when a catch-up is due
     * now and the next period opens within [CATCH_UP_SKIP_HOURS]: otherwise the admin would get
     * one email now and another within the day.
     */
    fun periodToSkipOnEnable(kind: RoutineKind, local: LocalDateTime, lastPeriod: String?, renewalDate: LocalDate?): String? {
        if (!isDue(kind, local, lastPeriod, renewalDate)) return null
        val next = nextOpens(kind, local) ?: return null
        if (ChronoUnit.MINUTES.between(local, next) > CATCH_UP_SKIP_HOURS * 60) return null
        return periodKey(kind, local, renewalDate)
    }

    /**
     * When [kind] next opens a period that has not been sent ([lastPeriod]), strictly after
     * [local]; null when it has none (CHANGES, which follows scans, or a renewal date that has
     * passed). A period already due is not reported here: the caller says "soon" for that.
     */
    fun nextPeriodAfter(kind: RoutineKind, local: LocalDateTime, lastPeriod: String?, renewalDate: LocalDate?): LocalDateTime? = when (kind) {
        RoutineKind.WEEKLY_BRIEFING, RoutineKind.MONTHLY_SAVINGS_STATEMENT -> nextOpens(kind, local)
        RoutineKind.CHANGES, RoutineKind.ADMIN_ALERT -> null
        RoutineKind.RENEWAL_COUNTDOWN -> renewalDate?.let { date ->
            RENEWAL_THRESHOLDS.map { date.minusDays(it).atTime(SEND_FROM) }
                .filter { it.isAfter(local) && periodKey(kind, it, date) != lastPeriod }
                .minOrNull()
        }
    }
}
