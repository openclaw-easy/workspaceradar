package com.licencereclaim.insight

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZoneOffset

class AtRiskProjectorTest {
    private val snapshot = LocalDate.of(2026, 9, 16)
    private val today = LocalDate.of(2026, 9, 21)
    private fun daysBeforeSnapshot(d: Long) = snapshot.minusDays(d).atStartOfDay().toInstant(ZoneOffset.UTC)
    private fun project(
        lastDaysBefore: Long?, renewal: LocalDate? = null,
        state: DormancyState = DormancyState.ACTIVE, confidence: Confidence = Confidence.HIGH,
    ) = AtRiskProjector.project(state, confidence, lastDaysBefore?.let(::daysBeforeSnapshot), 90, snapshot, renewal, today)

    @Test fun `exactly 30 days is not at risk, 31 is`() {
        assertThat(project(30)).isNull()
        assertThat(project(31)).isNotNull
    }

    @Test fun `projected date is last activity plus the threshold`() {
        assertThat(project(40)!!.projectedDormantOn).isEqualTo(snapshot.minusDays(40).plusDays(90))
    }

    @Test fun `projected date equal to the renewal date counts as before renewal`() {
        val projected = snapshot.minusDays(40).plusDays(90)
        assertThat(project(40, renewal = projected)!!.beforeRenewal).isTrue()
        assertThat(project(40, renewal = projected.minusDays(1))!!.beforeRenewal).isFalse()
    }

    @Test fun `no renewal date, or one already past, is never before renewal`() {
        assertThat(project(40)!!.beforeRenewal).isFalse()
        assertThat(project(40, renewal = today.minusDays(1))!!.beforeRenewal).isFalse()
    }

    @Test fun `only confident active seats with a known last activity qualify`() {
        assertThat(project(40, state = DormancyState.DORMANT)).isNull()
        assertThat(project(40, state = DormancyState.UNKNOWN)).isNull()
        assertThat(project(40, confidence = Confidence.DEGRADED)).isNull()
        assertThat(project(null)).isNull()
        assertThat(AtRiskProjector.project(DormancyState.ACTIVE, Confidence.HIGH, daysBeforeSnapshot(40), 90, null, null, today)).isNull()
    }
}
