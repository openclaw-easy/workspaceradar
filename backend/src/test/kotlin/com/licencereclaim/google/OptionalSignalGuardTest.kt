package com.licencereclaim.google

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate

class OptionalSignalGuardTest {
    private val today = LocalDate.of(2026, 9, 21)

    /** Answers each probed date from [answers] (lag in days -> answer), NOT_LANDED otherwise, and records what was asked. */
    private class Scripted(private val today: LocalDate, private val answers: Map<Int, ParameterProbe>) :
        GoogleWorkspaceClient by FixtureDomain.client {
        val asked = mutableListOf<Pair<LocalDate, List<String>>>()
        override fun probeUsageParameters(date: LocalDate, parameters: List<String>): ParameterProbe {
            asked += date to parameters
            return answers[java.time.temporal.ChronoUnit.DAYS.between(date, today).toInt()] ?: ParameterProbe.NOT_LANDED
        }
    }

    @Test
    fun `the probe walks past not-landed dates to the first decisive answer`() {
        val client = Scripted(today, mapOf(4 to ParameterProbe.REJECTED, 5 to ParameterProbe.ACCEPTED))
        val selection = OptionalSignalGuard.select(client, today, ActivitySignalMapper())
        assertThat(selection.dropped).isTrue()
        assertThat(selection.mapper.parameterNames()).doesNotContainAnyElementsOf(ActivitySignalMapper.MAIL_APP_SIGNAL_KEYS)
        assertThat(client.asked.map { it.first }).containsExactly(today.minusDays(2), today.minusDays(3), today.minusDays(4))
        assertThat(client.asked).allSatisfy { assertThat(it.second).containsExactlyElementsOf(ActivitySignalMapper.MAIL_APP_SIGNAL_KEYS) }
    }

    @Test
    fun `an accepted answer keeps every key`() {
        val selection = OptionalSignalGuard.select(Scripted(today, mapOf(3 to ParameterProbe.ACCEPTED)), today, ActivitySignalMapper())
        assertThat(selection.dropped).isFalse()
        assertThat(selection.mapper.parameterNames()).containsAll(ActivitySignalMapper.MAIL_APP_SIGNAL_KEYS)
    }

    @Test
    fun `an unavailable answer, or no landed date at all, keeps them, the guard never makes a scan weaker over a blip`() {
        assertThat(OptionalSignalGuard.select(Scripted(today, mapOf(2 to ParameterProbe.UNAVAILABLE)), today, ActivitySignalMapper()).dropped).isFalse()
        val none = Scripted(today, emptyMap())
        assertThat(OptionalSignalGuard.select(none, today, ActivitySignalMapper()).dropped).isFalse()
        assertThat(none.asked).hasSize(SnapshotDateResolver.GIVE_UP_LAG_DAYS - SnapshotDateResolver.OLDEST_LAG_DAYS + 1)
    }

    @Test
    fun `a mapper with no optional key asks nothing`() {
        val client = Scripted(today, emptyMap())
        val selection = OptionalSignalGuard.select(client, today, ActivitySignalMapper().withoutOptional())
        assertThat(selection.dropped).isFalse()
        assertThat(client.asked).isEmpty()
    }
}
