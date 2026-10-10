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
     * [parameters] are the ones the scan will then ask for (2026-10-10 audit): Accounts data
     * lands before Gmail/Drive's, so probing one Accounts parameter said "yes" for a date whose
     * full report Google then flagged partial.
     */
    fun hasUsageData(date: LocalDate, parameters: List<String>): Boolean

    /** Paid AI add-on assignments. Never throws for a readable-but-refused listing: it reports
     *  `fetched = false` instead, so the core scan is never failed by the AI view. */
    fun listAiAddOnAssignments(): AiAddOnListing

    /** Gemini-in-Workspace-apps activity over `[start, end)` for [userEmails] only -- the add-on
     *  holders being judged, never the whole domain (audit B9). Same contract as
     *  [listAiAddOnAssignments]: unavailability is reported, not thrown. */
    fun getGeminiActivity(start: Instant, end: Instant, userEmails: Collection<String>): GeminiActivity

    /**
     * Who turned on forwarding of their mail to an outside address in [start]..[end] (feature 14).
     * Optional like the Gemini log: a client that can't read it says "could not check".
     */
    fun getMailForwardingEvents(start: Instant, end: Instant): ForwardingActivity =
        ForwardingActivity.unavailable(start, end, "NOT_SUPPORTED")

    /** The domain's pooled storage on [date] (feature 15). Optional: unknown is never zero. */
    fun getCustomerStorage(date: LocalDate): CustomerStorage = CustomerStorage(false, null, null, null, "NOT_SUPPORTED")

    /**
     * Whether anyone used Google Vault in [start]..[end] (feature 15: Vault is a Business Plus
     * feature). Null when it could not be checked -- never read as "no".
     */
    fun hasVaultActivity(start: Instant, end: Instant): Boolean? = null
}
