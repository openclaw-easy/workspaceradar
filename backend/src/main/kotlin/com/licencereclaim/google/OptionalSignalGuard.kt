package com.licencereclaim.google

import org.slf4j.LoggerFactory
import java.time.LocalDate

/** What one scan reads (spec 2026-11-19 §1): every signal, or every signal but the optional ones Google refused. */
data class SignalSelection(val mapper: ActivitySignalMapper, val dropped: Boolean)

/**
 * Asks Google, before the snapshot date is resolved, whether it accepts the optional usage parameters. A parameter Google
 * does not accept fails the whole usage request with a 400, which would fail the scan; without the optional keys the scan
 * reads exactly what it read before them, so this can only stop a regression, never cause one.
 *
 * Walks the resolver's candidate dates (ruling 164): the newest is almost never landed, and Google's not-landed answer
 * says nothing about the names. Stops at the first decisive answer; a refusal drops the keys for this scan, said once.
 */
object OptionalSignalGuard {
    private val log = LoggerFactory.getLogger(OptionalSignalGuard::class.java)

    fun select(client: GoogleWorkspaceClient, today: LocalDate, mapper: ActivitySignalMapper): SignalSelection {
        val optional = mapper.optionalParameterNames()
        if (optional.isEmpty()) return SignalSelection(mapper, dropped = false)
        for (lag in SnapshotDateResolver.OLDEST_LAG_DAYS..SnapshotDateResolver.GIVE_UP_LAG_DAYS) {
            when (client.probeUsageParameters(today.minusDays(lag.toLong()), optional)) {
                ParameterProbe.ACCEPTED, ParameterProbe.UNAVAILABLE -> return SignalSelection(mapper, dropped = false)
                ParameterProbe.REJECTED -> {
                    log.warn("Google refused the optional usage parameters {}; this scan reads without them", optional)
                    return SignalSelection(mapper.withoutOptional(), dropped = true)
                }
                ParameterProbe.NOT_LANDED -> Unit
            }
        }
        return SignalSelection(mapper, dropped = false)
    }
}
