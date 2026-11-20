package com.licencereclaim.ask

import com.licencereclaim.adminlog.AdminLogLabels
import com.licencereclaim.adminlog.AdminLogTimeline
import com.licencereclaim.agent.BriefingAdminLog
import com.licencereclaim.agent.BriefingTemplate
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.persistence.AdminLogActorKind
import com.licencereclaim.persistence.AdminLogEventRow
import com.licencereclaim.persistence.AdminLogScanRecord
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/** [briefing]: `AdminLogReader.briefing` (Home's ADMIN_LOG facts); [newOn]: `AdminLogReader.newOn`, the events new on the scan. */
data class AdminChangesInputs(val scan: AdminLogScanRecord?, val briefing: BriefingAdminLog, val newOn: List<AdminLogEventRow>, val emails: Map<UUID, String>)

/** [view]: `AdminLogReader.view`, the scan's whole 180-day view. */
data class MailAccessInputs(val scan: AdminLogScanRecord?, val view: List<AdminLogEventRow>, val emails: Map<UUID, String>)

/** Spec 2026-11-20 §1.5: what Google's admin log shows, read through the timeline the Security screen builds. Pure. */
object AdminLogAnswers {
    val MAIL_ACCESS_EVENTS = setOf(
        "CREATE_EMAIL_MONITOR", "DELETE_EMAIL_MONITOR", "REQUEST_MAILBOX_DUMP", "MAIL_ROUTING_DESTINATION_ADDED", "MAIL_ROUTING_DESTINATION_REMOVED",
    )
    const val ADMIN_CHANGES_ANCHOR = "/security#admin-changes"
    /** Ruling 366: Security's Admin changes in its 6-month view, which holds every event of the scan's view. */
    const val ADMIN_CHANGES_FULL = "/security?adminLog=full#admin-changes"
    /** Ruling 341: Security's day heading ("d MMMM yyyy", the full month) and its row time ("HH:mm"); never "Sept". */
    private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMMM yyyy, HH:mm", Locale.ENGLISH)
    private val CHANGES = AskStep(AskStepKind.SECURITY, AskText.SEE_ADMIN_CHANGES, ADMIN_CHANGES_ANCHOR)
    private val CHANGES_FULL = AskStep(AskStepKind.SECURITY, AskText.SEE_ADMIN_CHANGES, ADMIN_CHANGES_FULL)

    private fun notRead(q: AskQuestion, s: AskScan, scan: AdminLogScanRecord?): AskAnswer? = when {
        scan == null -> AskAnswers.answer(q, AskState.UNKNOWN, AskText.ADMIN_LOG_NOT_READ, next = listOf(CHANGES))
        scan.wholeLogUnread -> AskAnswers.answer(q, AskState.UNKNOWN, AskText.adminLogUnread(s.agent), next = listOf(CHANGES))
        else -> null
    }

    /**
     * The timeline's rows (settings grouped as Security groups them), newest first, each "{d MMMM yyyy, HH:mm} · {sentence}".
     * For `ADMIN_CHANGES` they are built from the events new on this scan only (ruling 342), so a settings row can count fewer
     * settings than Security's row for the same day, which groups every event of the scan's view.
     */
    private fun timeline(events: List<AdminLogEventRow>, emails: Map<UUID, String>, zone: ZoneId): List<AskItem> =
        AdminLogTimeline.build(events, AdminLogLabels(emails), zone).days.flatMap { it.rows }.map { AskItem(it.at.atZone(zone).format(TIME), it.sentence) }

    fun adminChanges(s: AskScan, i: AdminChangesInputs): AskAnswer {
        val q = AskQuestion.ADMIN_CHANGES
        notRead(q, s, i.scan)?.let { return it }
        val b = i.briefing
        val since = b.since?.takeUnless { b.firstLook }?.let { "since ${AskText.date(it)}" } ?: AskText.IN_FIRST_LOOK
        // Ruling 231: what an automated process did is not a change a person made.
        val listed = i.newOn.filter { it.actorKind != AdminLogActorKind.SYSTEM }
        val items = timeline(listed, i.emails, s.zone)
        // Ruling 366: Security's default view keeps only what is later than 30 days before the read's end; a listed change at or
        // before that (news since a previous read more than 30 days back) is only in the 6-month view.
        val recentFrom = checkNotNull(i.scan) { "notRead answers a scan with no admin-log read" }.windowEnd.minus(AdminLogTimeline.RECENT)
        val step = if (listed.any { !it.occurredAt.isAfter(recentFrom) }) CHANGES_FULL else CHANGES
        val partial = if (b.incomplete) " ${BriefingTemplate.ADMIN_LOG_PARTIAL}" else ""
        // Ruling 290: Home's lead already says when part of the log was unread.
        val sentence = when {
            !b.empty -> BriefingTemplate.adminLogLead(b)
            // Ruling 331: a change none of the lead's bits counts is still a change: never "No admin changes" over a listed one.
            items.isNotEmpty() -> AskText.uncountedChanges(since) + partial
            b.incomplete -> AskText.noChangesInReadPart(s.agent, since)
            else -> AskText.noChanges(s.agent, since)
        }
        return AskAnswers.answer(
            q, if (b.incomplete) AskState.PARTIAL else AskState.ANSWERED, sentence, items = items,
            listHref = step.href, listLabel = AskText.SEE_ADMIN_CHANGES, next = listOf(step),
        )
    }

    fun mailAccess(s: AskScan, i: MailAccessInputs): AskAnswer {
        val q = AskQuestion.MAIL_ACCESS
        notRead(q, s, i.scan)?.let { return it }
        val scan = checkNotNull(i.scan) { "notRead answers a scan with no admin-log read" }
        val since = AskText.date(scan.readSince(MAIL_ACCESS_EVENTS, s.zone, s.today) ?: s.scanOn)
        val events = i.view.filter { it.name in MAIL_ACCESS_EVENTS }
        val exports = events.count { it.name == "REQUEST_MAILBOX_DUMP" }
        val monitors = events.count { it.name == "CREATE_EMAIL_MONITOR" }
        val routed = events.filter { it.name == "MAIL_ROUTING_DESTINATION_ADDED" }.map { it.targetSeatId?.toString() ?: it.key }.distinct().size
        val partial = !scan.readEvents.containsAll(MAIL_ACCESS_EVENTS + AdminLogEvents.RENAME_USER)
        val sentence = when {
            exports + monitors + routed > 0 -> AskText.mailAccess(since, exports, monitors, routed)
            // Ruling 332: removals alone are listed, so the answer never says "No …" over them.
            events.isNotEmpty() -> AskText.mailAccessRemovalsOnly(since)
            partial -> AskText.noMailAccessInReadPart(s.agent, since)
            else -> AskText.noMailAccess(since)
        }
        val items = timeline(events, i.emails, s.zone)
        return AskAnswers.answer(
            q, if (partial) AskState.PARTIAL else AskState.ANSWERED, sentence,
            listOfNotNull(if (partial) AskText.MAIL_ACCESS_PARTIAL else null, AskText.DELEGATION_NOTE),
            // Ruling 333: the count is of the listed events (removals too), each a row of Security's Admin changes timeline.
            listOf(AskAnswers.count(items.size, "event", "events", AskText.source("Security, Admin changes", s.scanOn))),
            // Ruling 366: and it is of the whole 180-day view, so the list opens in Security's 6-month view, not its 30 days.
            items, ADMIN_CHANGES_FULL, AskText.SEE_ADMIN_CHANGES, listOf(CHANGES_FULL),
        )
    }
}
