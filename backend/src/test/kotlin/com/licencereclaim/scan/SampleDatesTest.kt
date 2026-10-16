package com.licencereclaim.scan

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate

class SampleDatesTest {

    /**
     * The home page's FAQ and llms.txt say a seat is judged on "four report dates across the last
     * 90 days" (frontend/src/lib/landing.ts, backend/src/main/resources/llms/llms.txt). This pins
     * the number those sentences state to the scan's own rule.
     */
    @Test
    fun `a 90-day threshold samples four report dates, 30 days apart, newest first`() {
        val dates = ReclamationCalculator.sampleDates(LocalDate.of(2026, 10, 16), 90)

        assertThat(dates).containsExactly(
            LocalDate.of(2026, 10, 16),
            LocalDate.of(2026, 9, 16),
            LocalDate.of(2026, 8, 17),
            LocalDate.of(2026, 7, 18),
        )
    }
}
