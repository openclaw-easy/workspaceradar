package com.licencereclaim.adminlog

import com.licencereclaim.google.AdminLogGroup
import com.licencereclaim.persistence.AdminLogActorKind
import com.licencereclaim.persistence.AdminLogEventRow
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

data class TimelineRow(
    val at: Instant,
    val group: AdminLogGroup,
    /** Google's event names, verbatim, so an admin can find the event in the Admin console's own log. */
    val eventNames: List<String>,
    val sentence: String,
    /** For a settings row, one line per setting; empty for any other row. */
    val settings: List<String>,
    /** Every event behind the row was automated (ruling 231). */
    val automatic: Boolean,
)

data class TimelineDay(val date: LocalDate, val rows: List<TimelineRow>)

data class Timeline(val days: List<TimelineDay>, val truncated: Boolean)

/** Spec §2.3, ruling 217: the scan's view as the Security screen shows it. Pure; no order of the input is assumed. */
object AdminLogTimeline {
    const val MAX_ROWS = 1000
    /** How far back the Security screen's default view reaches from the read's end; "Show 6 months" lifts it (ruling 366). */
    val RECENT: Duration = Duration.ofDays(30)

    fun build(view: List<AdminLogEventRow>, labels: AdminLogLabels, zone: ZoneId, max: Int = MAX_ROWS): Timeline {
        val (settings, others) = view.partition { it.group == AdminLogGroup.SETTINGS }
        val rows = others.map {
            TimelineRow(it.occurredAt, it.group, listOf(it.name), AdminLogSentences.sentence(it, labels, zone), emptyList(), it.actorKind == AdminLogActorKind.SYSTEM)
        } + AdminLogSettings.deduped(settings)
            .groupBy { Triple(it.occurredAt.atZone(zone).toLocalDate(), AdminLogSettings.application(it).lowercase(), labels.actor(it)) }
            .values.map { settingsRow(it, labels) }
        val sorted = rows.sortedWith(compareByDescending<TimelineRow> { it.at }.thenBy { it.sentence })
        val shown = sorted.take(max)
        val days = shown.groupBy { it.at.atZone(zone).toLocalDate() }.map { (date, rs) -> TimelineDay(date, rs) }.sortedByDescending { it.date }
        return Timeline(days, sorted.size > max)
    }

    private fun settingsRow(events: List<AdminLogEventRow>, labels: AdminLogLabels): TimelineRow {
        val app = AdminLogSettings.application(events.first()).ifEmpty { "app" }
        val bySetting = events.groupBy { AdminLogSettings.setting(it).lowercase() }
        val lines = bySetting.values.sortedBy { g -> g.minOf { it.occurredAt } }.map { g ->
            val ordered = g.sortedBy { it.occurredAt }
            AdminLogSentences.settingLine(AdminLogSettings.setting(ordered.first()).ifEmpty { "A setting" }, ordered.first().name, ordered.last().name, ordered.size)
        }
        val n = bySetting.size
        return TimelineRow(
            events.maxOf { it.occurredAt }, AdminLogGroup.SETTINGS, events.map { it.name }.distinct().sorted(),
            "${labels.actor(events.first())} changed $n $app ${if (n == 1) "setting" else "settings"}", lines,
            events.all { it.actorKind == AdminLogActorKind.SYSTEM },
        )
    }
}
