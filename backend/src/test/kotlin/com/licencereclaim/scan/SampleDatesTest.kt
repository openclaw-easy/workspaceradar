package com.licencereclaim.scan

import com.licencereclaim.dormancy.DormancyEngine
import com.licencereclaim.google.ActivitySignalMapper
import com.licencereclaim.google.RollingCountSignal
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
    fun `a 90-day threshold samples four report dates, 28 days apart, newest first`() {
        val dates = ReclamationCalculator.sampleDates(LocalDate.of(2026, 10, 16), 90)

        assertThat(dates).containsExactly(
            LocalDate.of(2026, 10, 16),
            LocalDate.of(2026, 9, 18),
            LocalDate.of(2026, 8, 21),
            LocalDate.of(2026, 7, 24),
        )
    }

    /** The step is the shortest rolling span the mapper reads; a longer step leaves days no report observes. */
    @Test
    fun `the sample step is the shortest rolling-count span the mapper reads`() {
        val shortest = ActivitySignalMapper.DEFAULT_SIGNALS.filterIsInstance<RollingCountSignal>().minOf { it.days }
        assertThat(ReclamationCalculator.SAMPLE_STEP_DAYS).isEqualTo(shortest)
    }

    /**
     * The 2026-10-25 audit: with 30-day steps the 28-day Chat counts observed no report for the
     * 28th and 29th day before each sample, so Chat-only use on those days read as dormancy. For
     * every allowed threshold, every day from the cutoff to the snapshot must fall inside some
     * sampled report's rolling span.
     */
    @Test
    fun `every day inside any allowed threshold is covered by some sampled report's rolling span`() {
        val snapshot = LocalDate.of(2026, 10, 16)
        val span = ReclamationCalculator.SAMPLE_STEP_DAYS.toLong()
        for (threshold in DormancyEngine.MIN_THRESHOLD_DAYS..DormancyEngine.MAX_THRESHOLD_DAYS) {
            val covered = ReclamationCalculator.sampleDates(snapshot, threshold)
                .flatMap { date -> (0 until span).map { date.minusDays(it) } }
                .toSet()
            val cutoff = snapshot.minusDays(threshold.toLong())
            val uncovered = generateSequence(cutoff) { it.plusDays(1) }.takeWhile { !it.isAfter(snapshot) }.filter { it !in covered }.toList()
            assertThat(uncovered).describedAs("days no report observes at threshold $threshold").isEmpty()
        }
    }

    @Test
    fun `the longest threshold samples seven dates and asks for nothing older than 168 days`() {
        val snapshot = LocalDate.of(2026, 10, 16)
        val dates = ReclamationCalculator.sampleDates(snapshot, DormancyEngine.MAX_THRESHOLD_DAYS)
        assertThat(dates).hasSize(7).first().isEqualTo(snapshot)
        assertThat(dates.last()).isEqualTo(snapshot.minusDays(168))
    }
}
