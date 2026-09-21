package com.licencereclaim.google

import java.time.LocalDate

/**
 * Every Google call the product makes. Read-only by construction: no method on this
 * interface mutates anything, which is how the "we read; we do not delete" rule is
 * enforced at the type level rather than by convention.
 */
interface GoogleWorkspaceClient {
    fun listUsers(): List<GoogleUser>
    fun listLicenceAssignments(): List<LicenceAssignment>
    fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport
}
