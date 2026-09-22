package com.licencereclaim.google

import java.time.LocalDate

/** Raised when no recent date has usage data. Fails the scan; never degrades to "all dormant". */
class NoUsageDataException(message: String) : RuntimeException(message)

/**
 * Finds the freshest date for which Google actually has usage data.
 *
 * Usage reports lag 1-5 days (Accounts) and 1-3 days (Gmail/Drive/Calendar), so the freshest
 * usable date is never today. Asking for a date whose data has not landed returns an empty
 * report, and an empty report would make every seat look dormant -- so exhausting the search
 * is a hard failure, not a result.
 */
class SnapshotDateResolver(private val client: GoogleWorkspaceClient) {

    fun resolve(today: LocalDate): LocalDate {
        for (lag in OLDEST_LAG_DAYS..GIVE_UP_LAG_DAYS) {
            val candidate = today.minusDays(lag.toLong())
            if (client.getUserUsageReport(candidate, PROBE_PARAMETERS).hasData) return candidate
        }
        throw NoUsageDataException(
            "no usage data between ${today.minusDays(GIVE_UP_LAG_DAYS.toLong())} and " +
                "${today.minusDays(OLDEST_LAG_DAYS.toLong())}; refusing to report dormancy from missing data",
        )
    }

    companion object {
        const val OLDEST_LAG_DAYS = 2
        const val GIVE_UP_LAG_DAYS = 7
        private val PROBE_PARAMETERS = listOf("accounts:last_login_time")
    }
}
