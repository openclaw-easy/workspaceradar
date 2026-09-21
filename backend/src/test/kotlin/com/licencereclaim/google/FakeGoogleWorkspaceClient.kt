package com.licencereclaim.google

import java.time.LocalDate

/**
 * Fixture-driven implementation. [availableDates] models Google's reporting lag: a request
 * for a date outside it returns an empty report, exactly as the real API does.
 */
class FakeGoogleWorkspaceClient(
    private val users: List<GoogleUser>,
    private val licences: List<LicenceAssignment>,
    private val usageByDate: Map<LocalDate, List<UsageReportRow>>,
    private val availableDates: Set<LocalDate> = usageByDate.keys,
) : GoogleWorkspaceClient {

    val requestedDates: MutableList<LocalDate> = mutableListOf()

    override fun listUsers(): List<GoogleUser> = users

    override fun listLicenceAssignments(): List<LicenceAssignment> = licences

    override fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport {
        requestedDates += date
        if (date !in availableDates) return UsageReport(date, emptyList())
        val rows = usageByDate[date].orEmpty().map { row ->
            UsageReportRow(row.userId, row.parameters.filterKeys { it in parameters })
        }
        return UsageReport(date, rows)
    }
}
