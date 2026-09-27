package com.licencereclaim.google

import java.time.Instant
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

    /**
     * Whether Google has usage data for [date], from a single one-row page (audit B10). The
     * same rule as [UsageReport.hasData]: a date not landed, empty, or flagged partial is no data.
     */
    fun hasUsageData(date: LocalDate): Boolean

    /** Paid AI add-on assignments. Never throws for a readable-but-refused listing: it reports
     *  `fetched = false` instead, so the core scan is never failed by the AI view. */
    fun listAiAddOnAssignments(): AiAddOnListing

    /** Gemini-in-Workspace-apps activity over `[start, end)` for [userEmails] only -- the add-on
     *  holders being judged, never the whole domain (audit B9). Same contract as
     *  [listAiAddOnAssignments]: unavailability is reported, not thrown. */
    fun getGeminiActivity(start: Instant, end: Instant, userEmails: Collection<String>): GeminiActivity
}
