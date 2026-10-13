package com.licencereclaim.google

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.LocalDate

class SnapshotDateResolverTest {

    private val today: LocalDate = LocalDate.of(2026, 9, 21)

    private val rows = listOf(UsageReportRow("u1", mapOf("accounts:last_login_time" to "1")))

    private fun clientWithDataOn(vararg dates: LocalDate): FakeGoogleWorkspaceClient =
        FakeGoogleWorkspaceClient(emptyList(), emptyList(), dates.associateWith { rows })

    /** [complete] fully landed, [partial] carrying Google's partial-data warning. */
    private fun client(complete: List<LocalDate>, partial: List<LocalDate>) =
        FakeGoogleWorkspaceClient(emptyList(), emptyList(), (complete + partial).associateWith { rows }, partialDates = partial.toSet())

    @Test
    fun `returns the freshest date that actually has data`() {
        val client = clientWithDataOn(today.minusDays(2), today.minusDays(3))
        assertThat(SnapshotDateResolver(client).resolve(today)).isEqualTo(today.minusDays(2))
    }

    @Test
    fun `walks back past empty dates`() {
        val client = clientWithDataOn(today.minusDays(5))
        assertThat(SnapshotDateResolver(client).resolve(today)).isEqualTo(today.minusDays(5))
    }

    @Test
    fun `probes each date instead of downloading its report`() {
        val client = clientWithDataOn(today.minusDays(4))
        SnapshotDateResolver(client).resolve(today)
        assertThat(client.probedDates).containsExactly(today.minusDays(2), today.minusDays(3), today.minusDays(4))
        assertThat(client.reportDates).isEmpty()
    }

    /** 2026-10-10 audit: the probe asks for what the scan will read, not one Accounts parameter. */
    @Test
    fun `probes with the parameters it was given`() {
        val client = clientWithDataOn(today.minusDays(2))
        val params = listOf("accounts:last_login_time", "gmail:num_emails_sent")
        SnapshotDateResolver(client, params).resolve(today)
        assertThat(client.probedParameters).containsExactly(params)
    }

    @Test
    fun `never asks for today or yesterday`() {
        val client = clientWithDataOn(today.minusDays(4))
        SnapshotDateResolver(client).resolve(today)
        assertThat(client.requestedDates).doesNotContain(today, today.minusDays(1))
    }

    @Test
    fun `fails loudly when no date has data, rather than reporting a dormant domain`() {
        val client = clientWithDataOn()
        assertThatThrownBy { SnapshotDateResolver(client).resolve(today) }
            .isInstanceOf(NoUsageDataException::class.java)
            .hasMessageContaining(today.minusDays(7).toString())
    }

    @Test
    fun `prefers an older date that fully landed to a fresher one only partly landed`() {
        val client = client(complete = listOf(today.minusDays(5)), partial = listOf(today.minusDays(2), today.minusDays(3)))
        assertThat(SnapshotDateResolver(client).resolve(today)).isEqualTo(today.minusDays(5))
        assertThat(client.probedDates).containsExactly(today.minusDays(2), today.minusDays(3), today.minusDays(4), today.minusDays(5))
    }

    /** Live scan, 2026-10-13: Gmail stayed partial on every date, and refusing them failed the scan. */
    @Test
    fun `settles for the freshest partly landed date when no date in the window fully landed`() {
        val client = client(complete = emptyList(), partial = (3L..7L).map { today.minusDays(it) })
        assertThat(SnapshotDateResolver(client).resolve(today)).isEqualTo(today.minusDays(3))
        assertThat(client.probedDates).describedAs("searched the whole window for a complete date first").hasSize(6)
    }

    @Test
    fun `a partly landed date outside the window does not stop the failure`() {
        val client = client(complete = emptyList(), partial = listOf(today.minusDays(8)))
        assertThatThrownBy { SnapshotDateResolver(client).resolve(today) }.isInstanceOf(NoUsageDataException::class.java)
    }

    @Test
    fun `gives up after seven days rather than searching indefinitely`() {
        val client = clientWithDataOn(today.minusDays(30))
        assertThatThrownBy { SnapshotDateResolver(client).resolve(today) }
            .isInstanceOf(NoUsageDataException::class.java)
        assertThat(client.requestedDates).hasSize(6)
    }
}
