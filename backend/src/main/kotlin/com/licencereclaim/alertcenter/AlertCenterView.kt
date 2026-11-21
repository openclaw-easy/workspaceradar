package com.licencereclaim.alertcenter

import com.licencereclaim.google.AlertCenterRead
import com.licencereclaim.persistence.AlertRow
import java.time.Instant

/** Alert center spec §3: what Security's "Google's alerts" can say. */
enum class AlertCenterState {
    /** `ALERT_CENTER_ENABLED` off for the tenant: no section. */
    OFF,
    /** The scan has not finished. */
    WAITING,
    /** `apps.alerts` is not held: the section offers the grant (ruling 917). */
    OFFER,
    /** Held now, but this scan's token did not carry it: the next scan reads it (ruling 919). */
    NEXT_SCAN,
    READ,
    PARTIAL,
    REFUSED,
    NOT_READABLE,
    UNREAD,
}

/** Ruling 910: why an alert type is said elsewhere too. */
enum class AlertOverlap {
    /** Google's account verdicts, also under "Google's account warnings" from the login log (should-have #13). */
    ACCOUNT_WARNING,
    /** A notice of an admin's own change, which the admin log reports where it reads that change. */
    ADMIN_CHANGE,
}

/** One alert type of one source, as Security lists it (spec §5.1). */
data class AlertGroup(
    val type: String,
    val source: String,
    val count: Int,
    val latestAt: Instant,
    /** The highest severity Google gave any of them; null when it gave none. */
    val severity: String?,
    /** NOT_STARTED or IN_PROGRESS. */
    val open: Int,
    val closed: Int,
    /** Alerts Google gave no documented status for. */
    val statusUnknown: Int,
    val overlap: AlertOverlap?,
)

/** Pure: the stored alerts grouped for Security and counted for the briefing. */
object AlertCenterView {
    private val SEVERITY_RANK = mapOf("HIGH" to 3, "MEDIUM" to 2, "LOW" to 1)

    fun overlap(source: String): AlertOverlap? = when (source) {
        in AlertCenterRead.ACCOUNT_WARNING_SOURCES -> AlertOverlap.ACCOUNT_WARNING
        in AlertCenterRead.ADMIN_CHANGE_SOURCES -> AlertOverlap.ADMIN_CHANGE
        else -> null
    }

    /** Spec §5.1: one row per type and source, the highest severity first, then the most alerts, then the most recent. */
    fun groups(alerts: List<AlertRow>): List<AlertGroup> =
        alerts.groupBy { it.type to it.source }.map { (key, rows) ->
            AlertGroup(
                type = key.first, source = key.second, count = rows.size, latestAt = rows.maxOf { it.createdAt },
                severity = rows.mapNotNull { it.severity }.maxByOrNull { SEVERITY_RANK[it] ?: 0 },
                open = rows.count { it.status == "NOT_STARTED" || it.status == "IN_PROGRESS" },
                closed = rows.count { it.status == "CLOSED" },
                statusUnknown = rows.count { it.status == null },
                overlap = overlap(key.second),
            )
        }.sortedWith(
            compareByDescending<AlertGroup> { SEVERITY_RANK[it.severity] ?: 0 }.thenByDescending { it.count }
                .thenByDescending { it.latestAt }.thenBy { it.type.lowercase() },
        )

    /** Ruling 910: the alerts the briefing and Home count, those no other part already says. */
    fun ownNews(alerts: List<AlertRow>, since: Instant?): List<AlertRow> =
        alerts.filter { overlap(it.source) == null && (since == null || it.createdAt.isAfter(since)) }
}
