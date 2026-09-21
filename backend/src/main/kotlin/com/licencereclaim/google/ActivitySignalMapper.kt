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
 * Signal keys are data, not hardcoded strings, because the Drive/Calendar/Meet parameter
 * names are unverified against the live API (spec section 14). A wrong key yields no signal
 * and degrades accuracy; it cannot crash a scan.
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
         * Accounts and Gmail keys are confirmed against Google's published reference.
         * The Drive/Calendar/Meet keys are UNVERIFIED -- confirm via live API discovery
         * before relying on them (spec section 14, risk 1).
         */
        val DEFAULT_SIGNALS: List<SignalSpec> = listOf(
            TimestampSignal("accounts:last_login_time"),
            TimestampSignal("gmail:timestamp_last_interaction"),
            CountSignal("gmail:num_emails_sent"),
            CountSignal("gmail:num_emails_received"),
            TimestampSignal("drive:timestamp_last_active_usage"),
            TimestampSignal("calendar:timestamp_last_interaction"),
        )
    }
}
