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
