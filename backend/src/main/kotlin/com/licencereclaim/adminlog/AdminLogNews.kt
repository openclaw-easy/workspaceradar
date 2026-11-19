package com.licencereclaim.adminlog

import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.persistence.AdminLogEventRow
import com.licencereclaim.persistence.AdminLogScanRecord
import com.licencereclaim.persistence.EarlierAdminLogRead
import java.time.Duration
import java.time.Instant

/** Spec 2026-11-19 (admin log) §2.1 as corrected by ruling 199: what is new on a scan, once. Pure; no order is assumed (ruling 236). */
object AdminLogNews {
    /** Google's lag is minutes; an event that lands up to this late after a read is still reported, by the scan that sees it. */
    val LAG: Duration = Duration.ofHours(1)
    val FIRST_LOOK: Duration = Duration.ofDays(7)

    /** P for [name]: the latest earlier finished scan that read it. */
    fun previousEnd(name: String, earlier: List<EarlierAdminLogRead>): Instant? =
        earlier.filter { name in it.readEvents }.maxOfOrNull { it.windowEnd }

    /**
     * New on the scan whose read ended at [sEnd], with [pEnd] its P for the event's name (ruling 199). An event first stored
     * after [sEnd] (by a later scan, finished or failed) was not in that read and is never new on it, so asking again later
     * gives the same answer and the later scan alone reports it (ruling 245).
     */
    fun isNew(e: AdminLogEventRow, sEnd: Instant, pEnd: Instant?): Boolean = when {
        e.occurredAt.isAfter(sEnd) || e.firstSeenAt.isAfter(sEnd) -> false
        pEnd == null -> e.occurredAt.isAfter(sEnd.minus(FIRST_LOOK))
        else -> e.occurredAt.isAfter(pEnd.minus(LAG)) && (e.occurredAt.isAfter(pEnd) || e.firstSeenAt.isAfter(pEnd))
    }

    fun newOn(view: List<AdminLogEventRow>, scan: AdminLogScanRecord, earlier: List<EarlierAdminLogRead>): List<AdminLogEventRow> {
        val ends = scan.readEvents.associateWith { previousEnd(it, earlier) }
        return view.filter { it.name in scan.readEvents && isNew(it, scan.windowEnd, ends[it.name]) }
    }
}

/** The noisy settings group, read alike by the briefing and the timeline (rulings 210, 235). Pure. */
object AdminLogSettings {
    /** The application a setting event belongs to: email and Gmail settings are Gmail; "GMAIL" is Gmail; none is "". */
    fun application(e: AdminLogEventRow): String = when {
        e.name in AdminLogEvents.GMAIL_SETTINGS || e.name == "CHANGE_EMAIL_SETTING" -> "Gmail"
        else -> (e.details["application"] as? String)?.trim()?.takeIf { it.isNotEmpty() }?.let { if (it.equals("gmail", ignoreCase = true)) "Gmail" else it } ?: ""
    }

    fun setting(e: AdminLogEventRow): String = (e.details["setting"] as? String)?.trim().orEmpty()

    /** Ruling 235: one change per (application, setting, second); an email-setting event at the second of a Gmail application setting is that change. */
    fun deduped(events: List<AdminLogEventRow>): List<AdminLogEventRow> {
        val gmailSeconds = events.filter { it.name.endsWith("_APPLICATION_SETTING") && application(it) == "Gmail" }.map { it.occurredAt.epochSecond }.toSet()
        return events.filterNot { it.name == "CHANGE_EMAIL_SETTING" && it.occurredAt.epochSecond in gmailSeconds }
            .distinctBy { Triple(application(it).lowercase(), setting(it).lowercase(), it.occurredAt.epochSecond) }
    }
}
