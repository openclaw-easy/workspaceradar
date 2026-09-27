package com.licencereclaim.config

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class BusinessCalendarTest {

    /**
     * B23: at 00:30 in Berlin it is still yesterday in UTC, so a renewal due today read as
     * tomorrow's, and one that passed yesterday read as still ahead.
     */
    @Test
    fun `today is the calendar day in the business zone, not in UTC`() {
        val halfPastMidnightInBerlin = Clock.fixed(Instant.parse("2026-09-30T22:30:00Z"), ZoneOffset.UTC)
        val calendar = BusinessCalendar(ZoneId.of("Europe/Berlin"), halfPastMidnightInBerlin)
        assertThat(calendar.today()).isEqualTo(LocalDate.of(2026, 10, 1))
    }

    @Test
    fun `the zone defaults to Central European time`() {
        assertThat(BusinessCalendar().zone).isEqualTo(ZoneId.of("Europe/Berlin"))
    }
}
