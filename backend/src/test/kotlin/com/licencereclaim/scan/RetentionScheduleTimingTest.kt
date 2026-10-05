package com.licencereclaim.scan

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.scheduling.annotation.Scheduled
import java.time.Duration

/**
 * Every retention sweep must first run soon after a start, not a full interval later. With
 * initialDelay equal to the 24h interval, each restart pushed the next sweep another day out, so
 * frequent deploys (one restart each on Lightsail) could postpone pruning indefinitely and break
 * the retention the privacy policy states (review 2026-10-05).
 */
class RetentionScheduleTimingTest {

    @Test
    fun `every retention sweep runs within minutes of a start, then daily`() {
        val sweeps = RetentionScheduler::class.java.declaredMethods.mapNotNull { m ->
            m.getAnnotation(Scheduled::class.java)?.let { m.name to it }
        }

        assertThat(sweeps).hasSizeGreaterThanOrEqualTo(4)
        sweeps.forEach { (name, scheduled) ->
            assertThat(Duration.ofMillis(scheduled.initialDelay)).describedAs(name).isLessThanOrEqualTo(Duration.ofMinutes(30))
            assertThat(Duration.ofMillis(scheduled.fixedDelay)).describedAs(name).isEqualTo(Duration.ofDays(1))
        }
    }
}
