package com.licencereclaim.google

import java.time.Instant
import java.time.LocalDate

data class GoogleUser(
    val id: String,
    val primaryEmail: String,
    val suspended: Boolean,
    val archived: Boolean,
    val orgUnitPath: String,
    val creationTime: Instant,
    val lastLoginTime: Instant?,
)

/** From the Enterprise License Manager. Carries SKU identity only -- there is no price
 *  field in this API, which is why pricing is resolved separately (spec section 2.1). */
data class LicenceAssignment(
    val userId: String,
    val productId: String,
    val skuId: String,
    val skuName: String,
)

data class UsageReportRow(val userId: String, val parameters: Map<String, String?>)

data class UsageReport(val date: LocalDate, val rows: List<UsageReportRow>) {
    /** Google returns an empty report for a date whose data has not landed yet. */
    val hasData: Boolean get() = rows.isNotEmpty()
}

/**
 * Who holds a paid AI add-on (Gemini products `101047`/`101068`), read separately from the core
 * Workspace licences so that a domain without any AI product -- or a failure reading one -- can
 * never disturb the licence scan or its savings figure.
 *
 * [fetched] is false when the listing could not be read (permission refused, an unexpected
 * status). **`fetched = false` must never be read as "this domain has no AI seats"**: that is
 * exactly the absence-of-data-read-as-a-finding mistake the rest of the product refuses to make.
 */
data class AiAddOnListing(
    val assignments: List<LicenceAssignment>,
    val fetched: Boolean,
    val unavailableReason: String? = null,
)

/** One user's Gemini-in-Workspace-apps activity over a window: how many events, and the latest. */
data class GeminiUserActivity(val eventCount: Int, val lastActivityAt: Instant)

/**
 * Per-user Gemini activity in Workspace apps over `[windowStart, windowEnd)`, keyed by the
 * user's email lower-cased. Same honesty rule as [AiAddOnListing]: [fetched] false means we do
 * not know, never that nobody used Gemini.
 *
 * Coverage limit, stated wherever this is shown: the source log is Gemini *inside Workspace
 * apps*. Use of products it does not cover (e.g. NotebookLM, the standalone Gemini app) is
 * invisible here, so "no events" means "no Gemini activity in Workspace apps", not "unused".
 */
data class GeminiActivity(
    val byUserEmail: Map<String, GeminiUserActivity>,
    val fetched: Boolean,
    val windowStart: Instant,
    val windowEnd: Instant,
    val unavailableReason: String? = null,
)
