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

    /** Live scan, 2026-10-13: a 9-day-old account's Chat use was dated three weeks before it existed. */
    @Test
    fun `a rolling count is never dated before the account was created, nor after the report date`() {
        val rolling = ActivitySignalMapper(listOf(RollingCountSignal("chat:num_28day_conversations_read", 28)))
        val row = UsageReportRow("u1", mapOf("chat:num_28day_conversations_read" to "1"))
        fun dated(created: java.time.LocalDate?) = rolling.map(row, date, created).single().lastActiveAt
        fun day(d: java.time.LocalDate) = d.atStartOfDay(java.time.ZoneOffset.UTC).toInstant()

        assertThat(dated(date.minusDays(6))).describedAs("younger than the span").isEqualTo(day(date.minusDays(6)))
        assertThat(dated(date.minusDays(400))).describedAs("older than the span").isEqualTo(day(date.minusDays(27)))
        assertThat(dated(date.plusDays(3))).describedAs("a creation date after the report").isEqualTo(day(date))
        assertThat(dated(null)).describedAs("creation unknown").isEqualTo(day(date.minusDays(27)))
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

    /**
     * Google reports a never-signed-in account's `accounts:last_login_time` as the epoch. Read
     * as a date, the seat showed "last active 1 Jan 1970" and could never count as never used.
     */
    @Test
    fun `Google's 1970 sentinel for never is no activity, in either encoding`() {
        listOf("1970-01-01T00:00:00.000Z", "0", "1970-01-01T00:00:00Z").forEach { raw ->
            val signals = mapper.map(UsageReportRow("u1", mapOf("gmail:timestamp_last_interaction" to raw)), date)
            assertThat(signals.single().lastActiveAt).describedAs(raw).isNull()
        }
    }

    /**
     * Google documents these timestamps only as "integer" (2026-10-10 audit). Reading every
     * integer as epoch milliseconds turned seconds into January 1970 and microseconds into the
     * year 50,000; the unit is now told apart by magnitude, so all three land on the same moment.
     */
    @Test
    fun `an integer timestamp is read in seconds, milliseconds or microseconds by its magnitude`() {
        val instant = Instant.parse("2026-09-14T10:15:00Z")
        listOf(instant.epochSecond, instant.toEpochMilli(), instant.toEpochMilli() * 1_000).forEach { raw ->
            val signals = mapper.map(UsageReportRow("u1", mapOf("gmail:timestamp_last_interaction" to raw.toString())), date)
            assertThat(signals.single().lastActiveAt).describedAs(raw.toString()).isEqualTo(instant)
        }
    }

    /** Too small or too large for any unit's plausible date: no signal, never 1970 or year 50,000. */
    @Test
    fun `an integer timestamp outside every plausible unit's range is no activity`() {
        listOf("12345", "-1700000000", "999999999", "100000000000000000", Long.MAX_VALUE.toString()).forEach { raw ->
            val signals = mapper.map(UsageReportRow("u1", mapOf("gmail:timestamp_last_interaction" to raw)), date)
            assertThat(signals.single().lastActiveAt).describedAs(raw).isNull()
        }
    }

    /**
     * 2026-10-10 audit: receiving mail is passive -- a leaver's mailbox keeps getting newsletters.
     * The count is still read (the shared-mailbox check needs it) but never counts as use.
     */
    @Test
    fun `received mail is read as evidence but marked as not counting as use`() {
        val defaults = ActivitySignalMapper()
        assertThat(defaults.parameterNames()).contains("gmail:num_emails_received")
        val received = defaults.map(UsageReportRow("u1", mapOf("gmail:num_emails_received" to "40")), date).single()
        assertThat(received.lastActiveAt).describedAs("still recorded, for the shared-mailbox check").isNotNull()
        assertThat(received.countsAsUse).isFalse()
        assertThat(defaults.map(UsageReportRow("u1", mapOf("gmail:num_emails_sent" to "1")), date).single().countsAsUse).isTrue()
        assertThat(ActivitySignalMapper.PASSIVE_SIGNAL_KEYS).containsExactly("gmail:num_emails_received")
    }

    /**
     * The live answer for admin@workspaceradar.com on 2026-10-07 (scan_evidence, 2026-10-10):
     * asked for `gmail:timestamp_last_interaction`, Google returned `gmail:last_interaction_time`
     * as an RFC 3339 `datetimeValue` and no parameter under the asked-for name. Reading only the
     * documented name saw no Gmail use at all, so a person who reads mail but sends none would
     * have been called dormant (Rule 2).
     */
    @Test
    fun `Google's live last_interaction_time name is read as the Gmail interaction signal`() {
        val defaults = ActivitySignalMapper()
        val row = UsageReportRow(
            "107889812265867407281",
            mapOf(
                "accounts:last_login_time" to "2026-10-06T18:31:20.000Z",
                "gmail:last_interaction_time" to "2026-10-06T15:26:57.000Z",
                "gmail:num_emails_sent" to "0",
                "gmail:num_emails_received" to "0",
                "drive:num_items_created" to "0",
            ),
        )
        val gmail = defaults.map(row, LocalDate.of(2026, 10, 7)).single { it.signalKey == "gmail:timestamp_last_interaction" }
        assertThat(gmail.lastActiveAt).isEqualTo(Instant.parse("2026-10-06T15:26:57Z"))
        assertThat(gmail.countsAsUse).isTrue()
    }

    @Test
    fun `Drive's timestamp is read under the same live naming`() {
        val signals = ActivitySignalMapper().map(
            UsageReportRow("u1", mapOf("drive:last_active_usage_time" to "2026-10-06T09:00:00.000Z")),
            LocalDate.of(2026, 10, 7),
        )
        assertThat(signals.single { it.signalKey == "drive:timestamp_last_active_usage" }.lastActiveAt)
            .isEqualTo(Instant.parse("2026-10-06T09:00:00Z"))
    }

    @Test
    fun `with both names present, the documented one wins and only one signal is produced`() {
        val signals = ActivitySignalMapper().map(
            UsageReportRow(
                "u1",
                mapOf(
                    "gmail:timestamp_last_interaction" to Instant.parse("2026-10-05T08:00:00Z").epochSecond.toString(),
                    "gmail:last_interaction_time" to "2026-10-06T15:26:57.000Z",
                ),
            ),
            LocalDate.of(2026, 10, 7),
        ).filter { it.signalKey.startsWith("gmail:") }
        assertThat(signals).singleElement().satisfies({
            assertThat(it.lastActiveAt).isEqualTo(Instant.parse("2026-10-05T08:00:00Z"))
        })
    }

    @Test
    fun `mail read in a mail app or on the web counts as use, under the documented key or Google's last_time form`() {
        val date = java.time.LocalDate.of(2026, 9, 16)
        val signals = ActivitySignalMapper().map(
            UsageReportRow("u1", mapOf(
                "gmail:last_imap_time" to "2026-09-10T08:00:00Z",
                "gmail:timestamp_last_pop" to "1757491200",
                "gmail:last_webmail_time" to "2026-09-12T09:00:00Z",
            )),
            date,
        )
        val byKey = signals.associateBy { it.signalKey }
        assertThat(byKey.keys).contains("gmail:timestamp_last_imap", "gmail:timestamp_last_pop", "gmail:timestamp_last_webmail")
        assertThat(byKey.getValue("gmail:timestamp_last_imap").lastActiveAt).isEqualTo(java.time.Instant.parse("2026-09-10T08:00:00Z"))
        assertThat(byKey.getValue("gmail:timestamp_last_pop").lastActiveAt).isEqualTo(java.time.Instant.ofEpochSecond(1_757_491_200))
        assertThat(byKey.getValue("gmail:timestamp_last_webmail").lastActiveAt).isEqualTo(java.time.Instant.parse("2026-09-12T09:00:00Z"))
        assertThat(signals.filter { it.signalKey in ActivitySignalMapper.MAIL_APP_SIGNAL_KEYS }).allSatisfy { assertThat(it.countsAsUse).isTrue() }
    }

    @Test
    fun `Google's never sentinel on a mail-app key is no activity`() {
        val signals = ActivitySignalMapper().map(
            UsageReportRow("u1", mapOf("gmail:last_imap_time" to "1970-01-01T00:00:00.000Z", "gmail:timestamp_last_pop" to "0")),
            java.time.LocalDate.of(2026, 9, 16),
        )
        assertThat(signals.filter { it.signalKey in ActivitySignalMapper.MAIL_APP_SIGNAL_KEYS }).allSatisfy { assertThat(it.lastActiveAt).isNull() }
    }

    @Test
    fun `the mail-app keys are the only optional ones, and dropping them leaves exactly the signals read before`() {
        val all = ActivitySignalMapper()
        assertThat(all.optionalParameterNames()).containsExactlyElementsOf(ActivitySignalMapper.MAIL_APP_SIGNAL_KEYS)
        assertThat(all.withoutOptional().parameterNames()).containsExactly(
            "accounts:last_login_time", "gmail:timestamp_last_interaction", "gmail:num_emails_sent", "gmail:num_emails_received",
            "drive:timestamp_last_active_usage", "drive:num_items_created",
            "chat:num_28day_conversations_read", "chat:num_28day_messages_and_reactions_sent",
        )
        assertThat(all.withoutOptional().optionalParameterNames()).isEmpty()
    }

    @Test
    fun `last access is never asked for - mail delivery can move it`() {
        assertThat(ActivitySignalMapper().parameterNames()).doesNotContain("gmail:timestamp_last_access")
    }
}
