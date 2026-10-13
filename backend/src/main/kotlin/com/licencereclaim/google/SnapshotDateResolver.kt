package com.licencereclaim.google

import java.time.LocalDate

/** Raised when no recent date has usage data. Fails the scan; never degrades to "all dormant". */
class NoUsageDataException(message: String) : RuntimeException(message)

/**
 * Finds the freshest date for which Google actually has usage data.
 *
 * Usage reports lag 1-5 days (Accounts) and 1-3 days (Gmail/Drive), so the freshest
 * usable date is never today. Asking for a date whose data has not landed returns an empty
 * report, and an empty report would make every seat look dormant -- so exhausting the search
 * is a hard failure, not a result.
 *
 * Probes with [parameters], the same list the scan will fetch (2026-10-10 audit). Probing
 * Accounts alone accepted a date whose Gmail/Drive data had only partly landed.
 *
 * Prefers a date where every application has landed ([UsageAvailability.COMPLETE]), even an
 * older one: on it, no activity means no activity. Only when no such date exists in the window
 * does it settle for the freshest [UsageAvailability.PARTIAL] one (live scan, 2026-10-13: a new
 * domain's Gmail was flagged partial on every date for a week, and refusing those dates failed
 * every scan). A partial snapshot is safe to scan from because
 * [com.licencereclaim.dormancy.DormancyEngine] never calls a seat dormant on it: the activity it
 * shows counts, the activity it lacks proves nothing.
 */
class SnapshotDateResolver(
    private val client: GoogleWorkspaceClient,
    private val parameters: List<String> = ActivitySignalMapper().parameterNames(),
) {

    fun resolve(today: LocalDate): LocalDate {
        var freshestPartial: LocalDate? = null
        for (lag in OLDEST_LAG_DAYS..GIVE_UP_LAG_DAYS) {
            val candidate = today.minusDays(lag.toLong())
            when (client.usageAvailability(candidate, parameters)) {
                UsageAvailability.COMPLETE -> return candidate
                UsageAvailability.PARTIAL -> if (freshestPartial == null) freshestPartial = candidate
                UsageAvailability.NONE -> Unit
            }
        }
        return freshestPartial ?: throw NoUsageDataException(
            "no usage data between ${today.minusDays(GIVE_UP_LAG_DAYS.toLong())} and " +
                "${today.minusDays(OLDEST_LAG_DAYS.toLong())}; refusing to report dormancy from missing data",
        )
    }

    companion object {
        const val OLDEST_LAG_DAYS = 2
        const val GIVE_UP_LAG_DAYS = 7
    }
}
