package com.licencereclaim.google

import com.licencereclaim.dormancy.ActivitySignal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

sealed interface SignalSpec {
    val key: String
    /**
     * A key Google may refuse (spec 2026-11-19 §1). A refused parameter fails the whole usage request, so the scan asks
     * about these first ([OptionalSignalGuard]) and reads without them rather than fail.
     */
    val optional: Boolean get() = false
}

/**
 * A parameter whose value is the moment of last interaction. [aliases] are other names Google
 * returns the same value under; the signal is still recorded under [key], so evidence, verdicts
 * and the UI see one name whichever one Google used.
 */
data class TimestampSignal(
    override val key: String,
    val aliases: List<String> = emptyList(),
    override val optional: Boolean = false,
) : SignalSpec

/** A parameter whose value is a count; any positive count is activity on the report date. */
data class CountSignal(override val key: String) : SignalSpec

/**
 * A count over a rolling window ending on the report date, e.g. Chat's 28-day counts. A positive
 * count proves activity somewhere in `[date - (days - 1), date]`, so it is dated at the start of
 * that span: the only day the count actually proves, and the one that never overstates recency.
 * Never before the account existed, though: for an account younger than the span, the span
 * starts on its creation day (live scan, 2026-10-13: a 9-day-old account showed Chat use dated
 * three weeks before it was created).
 */
data class RollingCountSignal(override val key: String, val days: Int) : SignalSpec

/**
 * A count of something that happens TO the account rather than BY its holder: mail received
 * (2026-10-10 audit). Read and stored like a [CountSignal], because the shared-mailbox check
 * needs to know an inbox receives mail, but never use: a leaver's mailbox goes on receiving
 * newsletters, and counting that kept every such seat ACTIVE.
 */
data class PassiveCountSignal(override val key: String) : SignalSpec

/**
 * Turns raw usage-report parameters into activity signals.
 *
 * Signal keys are data, not hardcoded strings, so a key that Google rejects degrades one
 * signal rather than breaking a scan. Every key below was verified against Google's published
 * user-usage parameter reference on 2026-09-22 (spec section 14, risk 1 -- now closed).
 */
class ActivitySignalMapper(private val specs: List<SignalSpec> = DEFAULT_SIGNALS) {

    fun parameterNames(): List<String> = specs.map { it.key }

    /** The keys [OptionalSignalGuard] asks Google about before a scan. */
    fun optionalParameterNames(): List<String> = specs.filter { it.optional }.map { it.key }

    /** This mapper without its optional keys: what a scan reads when Google refused them. */
    fun withoutOptional(): ActivitySignalMapper = ActivitySignalMapper(specs.filterNot { it.optional })

    /** [accountCreated], when known, is the earliest day a [RollingCountSignal] can be dated. */
    fun map(row: UsageReportRow, reportDate: LocalDate, accountCreated: LocalDate? = null): List<ActivitySignal> =
        specs.mapNotNull { spec ->
            val name = namesOf(spec).firstOrNull { row.parameters.containsKey(it) } ?: return@mapNotNull null
            val raw = row.parameters[name]
            val lastActive = when (spec) {
                is TimestampSignal -> parseInstant(raw)
                is CountSignal, is PassiveCountSignal ->
                    if (positive(raw)) reportDate.atStartOfDay(ZoneOffset.UTC).toInstant() else null
                is RollingCountSignal ->
                    if (positive(raw)) {
                        val spanStart = reportDate.minusDays(spec.days - 1L)
                        // Clamped to the report date too: a creation date after it is bad data, not a reason to date use later.
                        val earliest = accountCreated?.coerceAtMost(reportDate) ?: spanStart
                        maxOf(spanStart, earliest).atStartOfDay(ZoneOffset.UTC).toInstant()
                    } else {
                        null
                    }
            }
            ActivitySignal(spec.key, reportDate, lastActive, countsAsUse = spec !is PassiveCountSignal)
        }

    /** The documented name first: when Google sends both, it is the one this product was built on. */
    private fun namesOf(spec: SignalSpec): List<String> =
        if (spec is TimestampSignal) listOf(spec.key) + spec.aliases else listOf(spec.key)

    private fun positive(raw: String?) = (raw?.toLongOrNull() ?: 0L) > 0L

    /** An integer epoch timestamp ([fromEpochInteger]) or RFC 3339. Google's "never" sentinel
     *  reads as null ([orNullIfNever]). */
    private fun parseInstant(raw: String?): Instant? {
        if (raw.isNullOrBlank()) return null
        val integer = raw.toLongOrNull()
        val instant = if (integer != null) fromEpochInteger(integer) else runCatching { Instant.parse(raw) }.getOrNull()
        return instant?.orNullIfNever()
    }

    companion object {
        /** Keys read and stored but never use (see [PassiveCountSignal]). SQL that asks "did this
         *  seat do anything" over `seat_activity` has to leave them out as well. */
        val PASSIVE_SIGNAL_KEYS: Set<String> = setOf("gmail:num_emails_received")

        /**
         * Google documents `gmail:timestamp_last_interaction` and `drive:timestamp_last_active_usage`
         * only as "integer", never their unit (2026-10-10 audit). Assuming milliseconds turned
         * seconds into January 1970 -- a long-dormant seat -- and microseconds into year 50,000.
         * The unit is told apart by magnitude instead: from 1e9 seconds (2001) up, the three
         * ranges below cannot overlap for any date this product will see. `0` stays Google's
         * "never" ([orNullIfNever]); anything else outside the ranges is no signal, never a date.
         */
        internal fun fromEpochInteger(value: Long): Instant? = when (value) {
            0L -> Instant.EPOCH
            in 1_000_000_000L until 100_000_000_000L -> Instant.ofEpochSecond(value)
            in 100_000_000_000L until 100_000_000_000_000L -> Instant.ofEpochMilli(value)
            in 100_000_000_000_000L until 100_000_000_000_000_000L ->
                Instant.ofEpochSecond(value / 1_000_000, (value % 1_000_000) * 1_000)
            else -> null
        }

        /**
         * Mail read in a mail client (IMAP, POP) or on the web (spec 2026-11-19 §1). Google's Gmail parameter page lists
         * them apart from `timestamp_last_interaction` and does not say whether that one includes IMAP or POP, so a person
         * who only reads mail in Outlook or Apple Mail could show no use at all. Each covers the last 30 days, inside the
         * shortest threshold, so a value present is inside the window and absence proves nothing, as for every timestamp.
         * `gmail:timestamp_last_access` is not read: Google says mail delivery can move it.
         */
        val MAIL_APP_SIGNAL_KEYS: List<String> = listOf("gmail:timestamp_last_imap", "gmail:timestamp_last_pop", "gmail:timestamp_last_webmail")

        /**
         * Verified 2026-09-22 against Google's user-usage parameter reference.
         *
         * The user usage report's application types are Accounts, Chat, Classroom, Drive/Docs
         * and Gmail. Calendar and Meet are NOT among them -- those prefixes
         * exist only on the CUSTOMER usage report, so a `calendar:` parameter here is rejected
         * and would fail the whole request. Classroom is valid but not used.
         *
         * Chat (audit B2, verified 2026-09-27): only 28-day rolling counts exist, hence
         * [RollingCountSignal]. Calendar and Meet activity is only in the audit activity log,
         * behind an optional scope, so it is not a dormancy signal; the UI states that limit.
         *
         * `gmail:num_emails_received` is a [PassiveCountSignal] since the 2026-10-10 audit: still
         * fetched for the shared-mailbox check, no longer a reason to call a seat ACTIVE.
         *
         * Aliases (first live scan, 2026-10-10): asked for `gmail:timestamp_last_interaction`,
         * Google answered with `gmail:last_interaction_time`, an RFC 3339 `datetimeValue`, and
         * nothing under the documented name. Unread, Gmail use was invisible. Drive's
         * `timestamp_last_active_usage` is given the same `last_..._time` form, which is also how
         * Google documents its Docs parameter; any other unknown name still degrades one signal,
         * never the scan.
         */
        val DEFAULT_SIGNALS: List<SignalSpec> = listOf(
            TimestampSignal("accounts:last_login_time"),
            TimestampSignal("gmail:timestamp_last_interaction", aliases = listOf("gmail:last_interaction_time")),
            CountSignal("gmail:num_emails_sent"),
            PassiveCountSignal("gmail:num_emails_received"),
            TimestampSignal("drive:timestamp_last_active_usage", aliases = listOf("drive:last_active_usage_time")),
            CountSignal("drive:num_items_created"),
            RollingCountSignal("chat:num_28day_conversations_read", 28),
            RollingCountSignal("chat:num_28day_messages_and_reactions_sent", 28),
            TimestampSignal("gmail:timestamp_last_imap", aliases = listOf("gmail:last_imap_time"), optional = true),
            TimestampSignal("gmail:timestamp_last_pop", aliases = listOf("gmail:last_pop_time"), optional = true),
            TimestampSignal("gmail:timestamp_last_webmail", aliases = listOf("gmail:last_webmail_time"), optional = true),
        )
    }
}
