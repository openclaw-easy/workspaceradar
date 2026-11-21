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
    /** Held, asked, and Google answered that the token may not read alerts (ruling 924): the section offers the grant again. */
    NOT_ALLOWED,
    READ,
    PARTIAL,
    REFUSED,
    NOT_READABLE,
    UNREAD,
}

/** Rulings 910, 923: why an alert type is said elsewhere too, on this scan. */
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

    /**
     * Ruling 923: where else this scan says [type] of [source]: only a mapped type, and only when every audit-log name that reports it
     * is among [readNames] (what this scan's admin and login reads read). Otherwise null: the alert is counted here.
     */
    fun overlap(source: String, type: String, readNames: Set<String>): AlertOverlap? {
        val key = source to type
        AlertCenterRead.ACCOUNT_WARNINGS[key]?.let { if (readNames.containsAll(it)) return AlertOverlap.ACCOUNT_WARNING }
        AlertCenterRead.ADMIN_CHANGES[key]?.let { if (readNames.containsAll(it)) return AlertOverlap.ADMIN_CHANGE }
        return null
    }

    /** Spec §5.1: one row per type and source, the highest severity first, then the most alerts, then the most recent. */
    fun groups(alerts: List<AlertRow>, readNames: Set<String>): List<AlertGroup> =
        alerts.groupBy { it.type to it.source }.map { (key, rows) ->
            AlertGroup(
                type = key.first, source = key.second, count = rows.size, latestAt = rows.maxOf { it.createdAt },
                severity = rows.mapNotNull { it.severity }.maxByOrNull { SEVERITY_RANK[it] ?: 0 },
                open = rows.count { it.status == "NOT_STARTED" || it.status == "IN_PROGRESS" },
                closed = rows.count { it.status == "CLOSED" },
                statusUnknown = rows.count { it.status == null },
                overlap = overlap(key.second, key.first, readNames),
            )
        }.sortedWith(
            compareByDescending<AlertGroup> { SEVERITY_RANK[it.severity] ?: 0 }.thenByDescending { it.count }
                .thenByDescending { it.latestAt }.thenBy { it.type.lowercase() },
        )

    /**
     * Rulings 923, 925: the alerts the briefing and Home count: new ([isNew]) and not said by another part on this scan.
     */
    fun ownNews(alerts: List<AlertRow>, readNames: Set<String>, isNew: (AlertRow) -> Boolean): List<AlertRow> =
        alerts.filter { overlap(it.source, it.type, readNames) == null && isNew(it) }
}
