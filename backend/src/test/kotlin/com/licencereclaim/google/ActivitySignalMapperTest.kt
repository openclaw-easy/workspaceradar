package com.licencereclaim.google

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate

class ActivitySignalMapperTest {

    private val date: LocalDate = LocalDate.of(2026, 9, 16)
    private val mapper = ActivitySignalMapper(
        listOf(TimestampSignal("gmail:timestamp_last_interaction"), CountSignal("gmail:num_emails_sent")),
    )

    @Test
    fun `reads a timestamp signal given epoch milliseconds`() {
        val instant = Instant.parse("2026-09-14T10:15:00Z")
        val signals = mapper.map(UsageReportRow("u1", mapOf("gmail:timestamp_last_interaction" to instant.toEpochMilli().toString())), date)
        assertThat(signals).singleElement().satisfies({
            assertThat(it.signalKey).isEqualTo("gmail:timestamp_last_interaction")
            assertThat(it.lastActiveAt).isEqualTo(instant)
        })
    }

    @Test
    fun `reads a timestamp signal given an ISO-8601 string`() {
        val signals = mapper.map(UsageReportRow("u1", mapOf("gmail:timestamp_last_interaction" to "2026-09-14T10:15:00Z")), date)
        assertThat(signals.single().lastActiveAt).isEqualTo(Instant.parse("2026-09-14T10:15:00Z"))
    }

    @Test
    fun `a positive count means activity on the report date`() {
        val signals = mapper.map(UsageReportRow("u1", mapOf("gmail:num_emails_sent" to "4")), date)
        assertThat(signals.single().lastActiveAt).isEqualTo(date.atStartOfDay(java.time.ZoneOffset.UTC).toInstant())
    }

    @Test
    fun `a zero count is reported as no interaction, not as activity`() {
        val signals = mapper.map(UsageReportRow("u1", mapOf("gmail:num_emails_sent" to "0")), date)
        assertThat(signals.single().lastActiveAt).isNull()
    }

    @Test
    fun `an absent parameter produces no signal at all`() {
        assertThat(mapper.map(UsageReportRow("u1", emptyMap()), date)).isEmpty()
    }

    @Test
    fun `an unparseable value is treated as no interaction rather than throwing`() {
        val signals = mapper.map(UsageReportRow("u1", mapOf("gmail:timestamp_last_interaction" to "not-a-time")), date)
        assertThat(signals.single().lastActiveAt).isNull()
    }

    @Test
    fun `a positive 28-day rolling count dates activity at the start of its window, never later`() {
        // B2: Chat's counts cover [date - 27, date]. The activity is somewhere in there, so the
        // earliest day is the only date the count proves -- dating it on the report day would
        // overstate how recent it was.
        val rolling = ActivitySignalMapper(listOf(RollingCountSignal("chat:num_28day_conversations_read", 28)))
        val signals = rolling.map(UsageReportRow("u1", mapOf("chat:num_28day_conversations_read" to "3")), date)
        assertThat(signals.single().lastActiveAt).isEqualTo(date.minusDays(27).atStartOfDay(java.time.ZoneOffset.UTC).toInstant())
    }

    @Test
    fun `a zero rolling count is no interaction`() {
        val rolling = ActivitySignalMapper(listOf(RollingCountSignal("chat:num_28day_conversations_read", 28)))
        assertThat(rolling.map(UsageReportRow("u1", mapOf("chat:num_28day_conversations_read" to "0")), date).single().lastActiveAt).isNull()
    }

    @Test
    fun `the default signals read Chat, and never a Calendar or Meet key the user report would reject`() {
        val keys = ActivitySignalMapper().parameterNames()
        assertThat(keys).contains("chat:num_28day_conversations_read", "chat:num_28day_messages_and_reactions_sent")
        assertThat(keys).noneMatch { it.startsWith("calendar:") || it.startsWith("meet:") }
    }
}
