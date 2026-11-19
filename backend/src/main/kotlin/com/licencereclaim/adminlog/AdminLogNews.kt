package com.licencereclaim.adminlog

import com.licencereclaim.agent.BriefingAdminLog
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.google.AdminLogGroup
import com.licencereclaim.persistence.AdminLogActorKind
import com.licencereclaim.persistence.AdminLogEventRow
import com.licencereclaim.persistence.AdminLogScanRecord
import com.licencereclaim.persistence.AdminLogTargetKind
import com.licencereclaim.persistence.EarlierAdminLogRead
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/** Spec 2026-11-19 (admin log) §2.1 as corrected by ruling 199: what is new on a scan, once. Pure; no order is assumed (ruling 236). */
object AdminLogNews {
    /** Google's lag is minutes; an event that lands up to this late after a read is still reported, by the scan that sees it. */
    val LAG: Duration = Duration.ofHours(1)
    val FIRST_LOOK: Duration = Duration.ofDays(7)

    /**
     * P for [name] on the scan whose read ended at [sEnd]: the latest of [earlier] that read it and ended before [sEnd]. Reads at
     * or after [sEnd] are dropped here, whatever the caller passed, so a later scan can never be taken for P.
     */
    fun previousEnd(name: String, earlier: List<EarlierAdminLogRead>, sEnd: Instant): Instant? =
        earlier.filter { name in it.readEvents && it.windowEnd.isBefore(sEnd) }.maxOfOrNull { it.windowEnd }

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

    /** The events of [view] new on [scan]; of [earlier], only reads that ended before [scan]'s are used (see [previousEnd]). */
    fun newOn(view: List<AdminLogEventRow>, scan: AdminLogScanRecord, earlier: List<EarlierAdminLogRead>): List<AdminLogEventRow> {
        val ends = scan.readEvents.associateWith { previousEnd(it, earlier, scan.windowEnd) }
        return view.filter { it.name in scan.readEvents && isNew(it, scan.windowEnd, ends[it.name]) }
    }

    /**
     * Where [scan]'s news for [name] starts: its P, but never before the name's group window, which is all the read
     * covered (ruling 246); with no P, the first look's 7 days.
     */
    fun coveredFrom(name: String, scan: AdminLogScanRecord, earlier: List<EarlierAdminLogRead>): Instant {
        val p = previousEnd(name, earlier, scan.windowEnd) ?: return scan.windowEnd.minus(FIRST_LOOK)
        val floor = AdminLogEvents.group(name)?.let(scan::windowStart) ?: return p
        return if (p.isBefore(floor)) floor else p
    }

    /**
     * Spec §2.2 bits, ruling 210's counting, ruling 231: an automated event (`callerType` other than `USER`, stored as
     * [AdminLogActorKind.SYSTEM]) is not an admin change. [previousRead]: the finished scan before this one read the log, which
     * alone lets a fully unread log be said (spec §2.2). [news] is [newOn]'s answer for [scan].
     */
    fun briefing(scan: AdminLogScanRecord?, news: List<AdminLogEventRow>, earlier: List<EarlierAdminLogRead>, zone: ZoneId, previousRead: Boolean): BriefingAdminLog {
        if (scan == null) return BriefingAdminLog.NONE
        if (scan.wholeLogUnread) return BriefingAdminLog(unreadWhole = previousRead)
        val counted = news.filter { it.actorKind != AdminLogActorKind.SYSTEM }
        fun count(names: Set<String>) = counted.count { it.name in names }
        // Distinct seats, plus each event whose target is not a seat Radar knows (unmatched, or a seat since deleted).
        fun targets(names: Set<String>): Int {
            val es = counted.filter { it.name in names }
            val seats = es.mapNotNull { e -> e.targetSeatId.takeIf { e.targetKind == AdminLogTargetKind.SEAT } }.toSet()
            return seats.size + es.count { it.targetKind != AdminLogTargetKind.SEAT || it.targetSeatId == null }
        }
        val settings = AdminLogSettings.deduped(counted.filter { it.group == AdminLogGroup.SETTINGS })
        val products = counted.filter { it.name in AdminLogEvents.AUTO_LICENSING }.map { (it.details["product"] as? String)?.lowercase() ?: it.key }.toSet()
        val firstLook = scan.readEvents.none { previousEnd(it, earlier, scan.windowEnd) != null }
        val since = scan.readEvents.minOfOrNull { coveredFrom(it, scan, earlier) }
        return BriefingAdminLog(
            autoLicensing = products.size,
            emailMonitors = count(setOf("CREATE_EMAIL_MONITOR")),
            mailboxExports = count(setOf("REQUEST_MAILBOX_DUMP")),
            adminGrants = targets(AdminLogEvents.GRANTS),
            apiClientsDelegated = counted.filter { it.name == "AUTHORIZE_API_CLIENT_ACCESS" }.map { (it.details["client"] as? String) ?: it.key }.toSet().size,
            twoSvOff = targets(setOf("TURN_OFF_2_STEP_VERIFICATION")),
            // Distinct changes, as API clients are (ruling 248): a setting changed twice on one scope, or an app installed again, is one.
            signInSettings = counted.filter { it.name in AdminLogEvents.SIGN_IN_SETTINGS }
                .map { listOf(it.name, (it.details["appName"] as? String)?.lowercase(), AdminLogSettings.scope(it)) }.toSet().size,
            appsInstalled = counted.filter { it.name == "ADD_APPLICATION" }.map { (it.details["application"] as? String)?.lowercase() ?: it.key }.toSet().size,
            suspended = targets(setOf("SUSPEND_USER")),
            deleted = targets(setOf("DELETE_USER")),
            transfers = count(setOf("CREATE_DATA_TRANSFER_REQUEST")),
            appSettings = settings.map { AdminLogSettings.application(it).lowercase() to AdminLogSettings.setting(it).lowercase() }.toSet().size,
            apps = settings.map { AdminLogSettings.application(it).lowercase() }.toSet().size,
            since = if (firstLook) null else since?.atZone(zone)?.toLocalDate(),
            firstLook = firstLook,
            incomplete = scan.unreadEvents.isNotEmpty() || scan.notReadableEvents.isNotEmpty(),
            adminAccessRead = AdminLogEvents.namesIn(AdminLogGroup.ADMIN_ACCESS).all { it in scan.readEvents },
        )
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

    /** Where the setting applies, as stored ("DOMAIN", "GROUP" or the org unit's name); "" when not stored. */
    fun scope(e: AdminLogEventRow): String = (e.details["scope"] as? String)?.trim().orEmpty()

    /**
     * Ruling 235: one change per (event name, application, setting, scope, second), application and setting compared without
     * case, so the copies Google logs once per edition merge. A `CHANGE_EMAIL_SETTING` at a second that also has a Gmail
     * application-setting event is that change and is dropped, whatever its setting or scope. Two events that differ in name (a delete and a create) or in
     * scope (two org units) stay two.
     */
    fun deduped(events: List<AdminLogEventRow>): List<AdminLogEventRow> {
        val gmailSeconds = events.filter { it.name.endsWith("_APPLICATION_SETTING") && application(it) == "Gmail" }.map { it.occurredAt.epochSecond }.toSet()
        return events.filterNot { it.name == "CHANGE_EMAIL_SETTING" && it.occurredAt.epochSecond in gmailSeconds }
            .distinctBy { listOf(it.name, application(it).lowercase(), setting(it).lowercase(), scope(it), it.occurredAt.epochSecond) }
    }
}
