package com.licencereclaim.google

import com.licencereclaim.dormancy.ActivitySignal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

sealed interface SignalSpec { val key: String }

/** A parameter whose value is the moment of last interaction. */
data class TimestampSignal(override val key: String) : SignalSpec

/** A parameter whose value is a count; any positive count is activity on the report date. */
data class CountSignal(override val key: String) : SignalSpec

/**
 * Turns raw usage-report parameters into activity signals.
 *
 * Signal keys are data, not hardcoded strings, so a key that Google rejects degrades one
 * signal rather than breaking a scan. Every key below was verified against Google's published
 * user-usage parameter reference on 2026-09-22 (spec section 14, risk 1 -- now closed).
 */
class ActivitySignalMapper(private val specs: List<SignalSpec> = DEFAULT_SIGNALS) {

    fun parameterNames(): List<String> = specs.map { it.key }

    fun map(row: UsageReportRow, reportDate: LocalDate): List<ActivitySignal> =
        specs.mapNotNull { spec ->
            if (!row.parameters.containsKey(spec.key)) return@mapNotNull null
            val raw = row.parameters[spec.key]
            val lastActive = when (spec) {
                is TimestampSignal -> parseInstant(raw)
                is CountSignal -> if ((raw?.toLongOrNull() ?: 0L) > 0L) reportDate.atStartOfDay(ZoneOffset.UTC).toInstant() else null
            }
            ActivitySignal(spec.key, reportDate, lastActive)
        }

    private fun parseInstant(raw: String?): Instant? {
        if (raw.isNullOrBlank()) return null
        raw.toLongOrNull()?.let { return if (it <= 0L) null else Instant.ofEpochMilli(it) }
        return runCatching { Instant.parse(raw) }.getOrNull()
    }

    companion object {
        /**
         * Verified 2026-09-22 against Google's user-usage parameter reference.
         *
         * The user usage report has exactly six application types: Accounts, Chat, Classroom,
         * Drive/Docs, Gmail and Google+. Calendar and Meet are NOT among them -- those prefixes
         * exist only on the CUSTOMER usage report, so a `calendar:` parameter here is rejected
         * and would fail the whole request. Chat and Classroom are valid but not yet used.
         */
        val DEFAULT_SIGNALS: List<SignalSpec> = listOf(
            TimestampSignal("accounts:last_login_time"),
            TimestampSignal("gmail:timestamp_last_interaction"),
            CountSignal("gmail:num_emails_sent"),
            CountSignal("gmail:num_emails_received"),
            TimestampSignal("drive:timestamp_last_active_usage"),
            CountSignal("drive:num_items_created"),
        )
    }
}
