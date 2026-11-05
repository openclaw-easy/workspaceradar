package com.licencereclaim.agent

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime

class RoutineClockTest {
    private val weekly = RoutineKind.WEEKLY_BRIEFING
    private val monthly = RoutineKind.MONTHLY_SAVINGS_STATEMENT
    private val renewal = RoutineKind.RENEWAL_COUNTDOWN

    // 2026-10-26 is a Monday (ISO week 44).
    private val monday = LocalDate.of(2026, 10, 26)

    @Test
    fun `the weekly briefing is due from Monday 07 00 until it has run for the week`() {
        assertThat(RoutineClock.isDue(weekly, monday.atTime(6, 59), null, null)).isFalse()
        assertThat(RoutineClock.isDue(weekly, monday.atTime(7, 0), null, null)).isTrue()
        val wednesday = monday.plusDays(2).atTime(10, 0)
        assertThat(RoutineClock.isDue(weekly, wednesday, "2026-W43", null)).isTrue()
        assertThat(RoutineClock.isDue(weekly, wednesday, "2026-W44", null)).isFalse()
        // Before 07:00 on the next Monday it is still last week's turn, already taken.
        assertThat(RoutineClock.isDue(weekly, monday.plusDays(7).atTime(6, 0), "2026-W44", null)).isFalse()
        assertThat(RoutineClock.isDue(weekly, monday.plusDays(7).atTime(7, 0), "2026-W44", null)).isTrue()
    }

    @Test
    fun `the weekly key is the ISO week, including across a year boundary`() {
        assertThat(RoutineClock.periodKey(weekly, LocalDateTime.of(2026, 10, 28, 12, 0), null)).isEqualTo("2026-W44")
        assertThat(RoutineClock.periodKey(weekly, LocalDateTime.of(2027, 1, 1, 12, 0), null)).isEqualTo("2026-W53")
        assertThat(RoutineClock.periodKey(weekly, LocalDateTime.of(2026, 1, 5, 12, 0), null)).isEqualTo("2026-W02")
    }

    @Test
    fun `the renewal countdown keys on the nearest threshold not yet passed`() {
        val today = LocalDate.of(2026, 10, 28)
        val at = today.atTime(9, 0)
        fun key(days: Long) = RoutineClock.periodKey(renewal, at, today.plusDays(days))
        assertThat(key(50)).isEqualTo("R90|${today.plusDays(50)}")
        assertThat(key(90)).isEqualTo("R90|${today.plusDays(90)}")
        assertThat(key(20)).isEqualTo("R30|${today.plusDays(20)}")
        assertThat(key(17)).describedAs("one day before the last notice").isEqualTo("R30|${today.plusDays(17)}")
        assertThat(key(16)).describedAs("reducing needs time, and the terms mention notice").isEqualTo("R16|${today.plusDays(16)}")
        assertThat(key(7)).isEqualTo("R16|${today.plusDays(7)}")
        assertThat(key(0)).isEqualTo("R16|$today")
        assertThat(key(100)).isNull()
        assertThat(key(-1)).isNull()
        assertThat(RoutineClock.periodKey(renewal, at, null)).isNull()
    }

    @Test
    fun `the renewal countdown is due once per threshold, and a new renewal date starts again`() {
        val today = LocalDate.of(2026, 10, 28)
        val renewalDate = today.plusDays(20)
        assertThat(RoutineClock.isDue(renewal, today.atTime(9, 0), "R90|$renewalDate", renewalDate)).isTrue()
        assertThat(RoutineClock.isDue(renewal, today.atTime(9, 0), "R30|$renewalDate", renewalDate)).isFalse()
        assertThat(RoutineClock.isDue(renewal, today.atTime(9, 0), "R30|${renewalDate.plusYears(1)}", renewalDate)).isTrue()
        assertThat(RoutineClock.isDue(renewal, today.atTime(9, 0), null, today.plusDays(100))).isFalse()
        assertThat(RoutineClock.isDue(renewal, today.atTime(9, 0), null, null)).isFalse()
        // Not in the small hours: the same 07:00 as the other routines.
        assertThat(RoutineClock.isDue(renewal, today.atTime(6, 0), null, renewalDate)).isFalse()
    }

    @Test
    fun `the monthly statement is due from the 1st at 07 00 once a month`() {
        val first = LocalDate.of(2026, 11, 1)
        assertThat(RoutineClock.isDue(monthly, first.atTime(6, 59), "2026-10", null)).isFalse()
        assertThat(RoutineClock.isDue(monthly, first.atTime(7, 0), "2026-10", null)).isTrue()
        assertThat(RoutineClock.isDue(monthly, first.plusDays(1).atTime(3, 0), "2026-10", null)).isTrue()
        assertThat(RoutineClock.isDue(monthly, first.plusDays(1).atTime(3, 0), "2026-11", null)).isFalse()
        assertThat(RoutineClock.periodKey(monthly, first.atTime(7, 0), null)).isEqualTo("2026-11")
    }

    @Test
    fun `the changes routine has no calendar, it is keyed by scan`() {
        assertThat(RoutineClock.periodKey(RoutineKind.CHANGES, monday.atTime(9, 0), null)).isNull()
        assertThat(RoutineClock.isDue(RoutineKind.CHANGES, monday.atTime(9, 0), null, null)).isFalse()
    }

    @Test
    fun `nextOpens is the next Monday 07 00, or the next 1st, strictly after now`() {
        assertThat(RoutineClock.nextOpens(weekly, monday.atTime(6, 59))).isEqualTo(monday.atTime(7, 0))
        assertThat(RoutineClock.nextOpens(weekly, monday.atTime(7, 0))).isEqualTo(monday.plusWeeks(1).atTime(7, 0))
        assertThat(RoutineClock.nextOpens(weekly, monday.plusDays(6).atTime(23, 0))).isEqualTo(monday.plusWeeks(1).atTime(7, 0))
        assertThat(RoutineClock.nextOpens(monthly, LocalDateTime.of(2026, 10, 28, 9, 0))).isEqualTo(LocalDateTime.of(2026, 11, 1, 7, 0))
        assertThat(RoutineClock.nextOpens(monthly, LocalDateTime.of(2026, 11, 1, 6, 0))).isEqualTo(LocalDateTime.of(2026, 11, 1, 7, 0))
        assertThat(RoutineClock.nextOpens(RoutineKind.CHANGES, monday.atTime(9, 0))).isNull()
        assertThat(RoutineClock.nextOpens(renewal, monday.atTime(9, 0))).isNull()
    }

    @Test
    fun `switching on skips the catch-up only when the next period opens within a day`() {
        val sunday = LocalDateTime.of(2026, 11, 1, 8, 0)
        assertThat(RoutineClock.periodToSkipOnEnable(RoutineKind.WEEKLY_BRIEFING, sunday, null, null)).isEqualTo("2026-W44")
        assertThat(RoutineClock.periodToSkipOnEnable(RoutineKind.WEEKLY_BRIEFING, sunday, "2026-W44", null)).describedAs("already done").isNull()
        assertThat(RoutineClock.periodToSkipOnEnable(RoutineKind.WEEKLY_BRIEFING, LocalDateTime.of(2026, 10, 31, 9, 0), null, null)).describedAs("46 hours before").isNull()
        // Monday 06:00: this week's period has not opened yet, so there is nothing to skip; it goes at 07:00.
        assertThat(RoutineClock.periodToSkipOnEnable(RoutineKind.WEEKLY_BRIEFING, LocalDateTime.of(2026, 11, 2, 6, 0), "2026-W44", null)).isNull()
        assertThat(RoutineClock.periodToSkipOnEnable(RoutineKind.MONTHLY_SAVINGS_STATEMENT, LocalDateTime.of(2026, 10, 31, 12, 0), null, null)).isEqualTo("2026-10")
        assertThat(RoutineClock.periodToSkipOnEnable(RoutineKind.RENEWAL_COUNTDOWN, sunday, null, LocalDate.of(2026, 12, 1))).describedAs("no fixed calendar").isNull()
        assertThat(RoutineClock.periodToSkipOnEnable(RoutineKind.CHANGES, sunday, null, null)).isNull()
    }

    @Test
    fun `the next period after now, by routine`() {
        val wednesday = LocalDateTime.of(2026, 10, 28, 12, 0)
        assertThat(RoutineClock.nextPeriodAfter(RoutineKind.WEEKLY_BRIEFING, wednesday, "2026-W44", null)).isEqualTo(LocalDateTime.of(2026, 11, 2, 7, 0))
        assertThat(RoutineClock.nextPeriodAfter(RoutineKind.MONTHLY_SAVINGS_STATEMENT, wednesday, "2026-10", null)).isEqualTo(LocalDateTime.of(2026, 11, 1, 7, 0))
        assertThat(RoutineClock.nextPeriodAfter(RoutineKind.CHANGES, wednesday, null, null)).isNull()
        val renewal = LocalDate.of(2027, 1, 16) // 80 days out: the 90-day notice is current
        assertThat(RoutineClock.nextPeriodAfter(RoutineKind.RENEWAL_COUNTDOWN, wednesday, "R90|$renewal", renewal)).isEqualTo(LocalDateTime.of(2026, 12, 17, 7, 0))
        assertThat(RoutineClock.nextPeriodAfter(RoutineKind.RENEWAL_COUNTDOWN, wednesday, null, LocalDate.of(2027, 6, 1))).isEqualTo(LocalDateTime.of(2027, 3, 3, 7, 0))
        assertThat(RoutineClock.nextPeriodAfter(RoutineKind.RENEWAL_COUNTDOWN, wednesday, null, LocalDate.of(2026, 10, 1))).describedAs("renewal passed").isNull()
        assertThat(RoutineClock.nextPeriodAfter(RoutineKind.RENEWAL_COUNTDOWN, wednesday, null, null)).isNull()
    }

    @Test
    fun `the countdown speaks at 90, 30 and 16 days, and the last notice is 16 days out`() {
        assertThat(RoutineClock.RENEWAL_THRESHOLDS).containsExactly(90L, 30L, 16L)
        val renewalDate = LocalDate.of(2027, 3, 1)
        val at30 = LocalDateTime.of(2027, 1, 30, 9, 0)
        assertThat(RoutineClock.nextPeriodAfter(renewal, at30, "R30|$renewalDate", renewalDate)).isEqualTo(renewalDate.minusDays(16).atTime(7, 0))
        val at16 = renewalDate.minusDays(16).atTime(9, 0)
        assertThat(RoutineClock.isDue(renewal, at16, "R30|$renewalDate", renewalDate)).isTrue()
        assertThat(RoutineClock.nextPeriodAfter(renewal, at16, "R16|$renewalDate", renewalDate)).describedAs("nothing after the last notice").isNull()
    }

    @Test
    fun `a countdown's key names its renewal, and no other key does`() {
        assertThat(RoutineClock.renewalDateOf("R30|2026-12-02")).isEqualTo(LocalDate.of(2026, 12, 2))
        assertThat(RoutineClock.renewalDateOf("2026-W45")).isNull()
        assertThat(RoutineClock.renewalDateOf("R30|soon")).isNull()
        assertThat(RoutineClock.renewalDateOf("R30")).isNull()
    }

    // ---- the countdown and the weekly briefing on one day ----

    private val tenant = java.util.UUID.randomUUID()
    private val utc = java.time.ZoneOffset.UTC
    private val renewalAhead = monday.plusDays(20)

    private fun weeklyRoutine(enabled: Boolean = true, lastPeriod: String? = null, lastRunOn: LocalDate? = null) = com.licencereclaim.persistence.Routine(
        tenant, weekly, enabled, "a@x.test", java.time.Instant.EPOCH, null, lastPeriod, lastRunOn?.atTime(7, 0)?.toInstant(utc),
    )

    private fun held(routine: com.licencereclaim.persistence.Routine?, at: LocalDateTime, renewalDate: LocalDate = renewalAhead) =
        RoutineScheduler.heldForWeekly(routine, at, renewalDate, utc)

    @Test
    fun `the countdown is held on the day the weekly briefing opens or went, and no other day`() {
        val morning = monday.atTime(7, 0)
        assertThat(held(weeklyRoutine(), morning)).describedAs("due on Monday").isTrue()
        assertThat(held(weeklyRoutine(lastPeriod = "2026-W44", lastRunOn = monday), morning)).describedAs("went this sweep or earlier today").isTrue()
        assertThat(held(weeklyRoutine(lastPeriod = "2026-W44", lastRunOn = monday), monday.plusDays(1).atTime(7, 0))).describedAs("went yesterday").isFalse()
        assertThat(held(weeklyRoutine(lastPeriod = "2026-W44", lastRunOn = monday.plusDays(2)), monday.plusDays(2).atTime(7, 0))).describedAs("a catch-up that went today").isTrue()
        assertThat(held(null, morning)).isFalse()
        assertThat(held(weeklyRoutine(enabled = false), morning)).isFalse()
        assertThat(held(weeklyRoutine(lastPeriod = "2026-W44"), morning)).describedAs("switched on with this week skipped: no weekly goes, so nothing to wait for").isFalse()
    }

    @Test
    fun `a weekly briefing that cannot go holds the countdown one day at most, however long it stays due`() {
        for (d in 1L..6L) {
            assertThat(held(weeklyRoutine(), monday.plusDays(d).atTime(7, 0))).describedAs("day $d of a weekly stuck as due").isFalse()
        }
    }

    @Test
    fun `the last day with a period is never held, since tomorrow has none`() {
        assertThat(held(weeklyRoutine(), monday.atTime(7, 0), renewalDate = monday)).isFalse()
        assertThat(held(weeklyRoutine(), monday.atTime(7, 0), renewalDate = monday.plusDays(1))).describedAs("tomorrow is the renewal day itself").isTrue()
    }
}
