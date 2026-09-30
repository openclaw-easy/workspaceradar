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
 * A count over a rolling window ending on the report date, e.g. Chat's 28-day counts. A positive
 * count proves activity somewhere in `[date - (days - 1), date]`, so it is dated at the start of
 * that span: the only day the count actually proves, and the one that never overstates recency.
 */
data class RollingCountSignal(override val key: String, val days: Int) : SignalSpec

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
                is CountSignal -> if (positive(raw)) reportDate.atStartOfDay(ZoneOffset.UTC).toInstant() else null
                is RollingCountSignal ->
                    if (positive(raw)) reportDate.minusDays(spec.days - 1L).atStartOfDay(ZoneOffset.UTC).toInstant() else null
            }
            ActivitySignal(spec.key, reportDate, lastActive)
        }

    private fun positive(raw: String?) = (raw?.toLongOrNull() ?: 0L) > 0L

    /** Epoch milliseconds or RFC 3339. Google's "never" sentinel reads as null ([orNullIfNever]). */
    private fun parseInstant(raw: String?): Instant? {
        if (raw.isNullOrBlank()) return null
        val instant = raw.toLongOrNull()?.let { Instant.ofEpochMilli(it) }
            ?: runCatching { Instant.parse(raw) }.getOrNull()
        return instant?.orNullIfNever()
    }

    companion object {
        /**
         * Verified 2026-09-22 against Google's user-usage parameter reference.
         *
         * The user usage report has exactly six application types: Accounts, Chat, Classroom,
         * Drive/Docs, Gmail and Google+. Calendar and Meet are NOT among them -- those prefixes
         * exist only on the CUSTOMER usage report, so a `calendar:` parameter here is rejected
         * and would fail the whole request. Classroom is valid but not used.
         *
         * Chat (audit B2, verified 2026-09-27): only 28-day rolling counts exist, hence
         * [RollingCountSignal]. Calendar and Meet activity is only in the audit activity log,
         * behind an optional scope, so it is not a dormancy signal; the UI states that limit.
         */
        val DEFAULT_SIGNALS: List<SignalSpec> = listOf(
            TimestampSignal("accounts:last_login_time"),
            TimestampSignal("gmail:timestamp_last_interaction"),
            CountSignal("gmail:num_emails_sent"),
            CountSignal("gmail:num_emails_received"),
            TimestampSignal("drive:timestamp_last_active_usage"),
            CountSignal("drive:num_items_created"),
            RollingCountSignal("chat:num_28day_conversations_read", 28),
            RollingCountSignal("chat:num_28day_messages_and_reactions_sent", 28),
        )
    }
}
