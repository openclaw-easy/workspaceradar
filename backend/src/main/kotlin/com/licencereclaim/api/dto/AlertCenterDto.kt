package com.licencereclaim.api.dto

import com.licencereclaim.alertcenter.AlertCenterState
import com.licencereclaim.alertcenter.AlertOverlap
import java.time.LocalDate

/**
 * Alert center spec §5.1: `GET /api/v1/scans/{jobId}/alert-center`, what Security's "Google's alerts" shows. No field can carry a
 * person or an alert's data: rows are per alert type, counts and days (ruling 908). [windowStart], [windowEnd]: the first and last
 * day read, in the tenant's zone. [partial]: the read was cut short, so every count is "at least". [reason]: a code for UNREAD
 * (`API_DISABLED`, `TRANSIENT_ERROR`, …); [refusedReason]: Google's status and reason code, never its message. [consoleUrl]: the
 * Admin console's alert center (ruling 914).
 */
data class AlertCenterDto(
    val state: AlertCenterState,
    val windowStart: LocalDate? = null,
    val windowEnd: LocalDate? = null,
    val groups: List<AlertGroupDto> = emptyList(),
    val total: Int = 0,
    val high: Int = 0,
    val open: Int = 0,
    val partial: Boolean = false,
    val reason: String? = null,
    val refusedReason: String? = null,
    val consoleUrl: String? = null,
)

/** One alert type (spec §5.1). [severity]: the highest Google gave, null when none; [overlap]: said elsewhere too (ruling 910). */
data class AlertGroupDto(
    val type: String,
    val source: String,
    val count: Int,
    val latestOn: LocalDate,
    val severity: String?,
    val open: Int,
    val closed: Int,
    val statusUnknown: Int,
    val overlap: AlertOverlap?,
)
