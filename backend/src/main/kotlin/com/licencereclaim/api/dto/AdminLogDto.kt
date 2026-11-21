package com.licencereclaim.api.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.google.AdminLogGroup
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** `GET /api/v1/scans/{id}/admin-log` (spec §2.3). UNAVAILABLE: nothing of the log was read, never "no changes". */
data class AdminLogDto(
    val jobId: UUID,
    val state: HygieneViewState,
    val unavailableReason: String?,
    val windowEnd: Instant?,
    /** Each group's whole window (`?full=true`), else the last 30 days. */
    val full: Boolean,
    /** Groups with a name this scan could not read, in the enum's order. */
    val unreadGroups: List<AdminLogGroup>,
    val days: List<AdminLogDayDto>,
    val truncated: Boolean,
    /** Admin-log poll spec (2026-11-21) §4.1: what the daily read found since this scan; absent (not null) when none. */
    @get:JsonInclude(JsonInclude.Include.NON_NULL)
    val sinceScan: AdminLogSinceDto? = null,
)

/**
 * Spec §4.1: the daily read's rows after the scan. [checkedAt] is the read's time ([checkedOn] and [checkedTime] in the tenant's
 * zone); [unreadGroups] the groups with a name it could not read. No evidence link (ruling 861).
 */
data class AdminLogSinceDto(
    val checkedAt: Instant,
    val checkedOn: LocalDate,
    val checkedTime: String,
    val unreadGroups: List<AdminLogGroup>,
    val days: List<AdminLogDayDto>,
    /** More rows than the timeline shows (ruling 887, as the scan's own list). */
    val truncated: Boolean = false,
    /** A later day's check did not finish: these rows are from the last one that did (ruling 880). */
    val latestCheckFailed: Boolean = false,
)

data class AdminLogDayDto(val date: LocalDate, val rows: List<AdminLogRowDto>)

data class AdminLogRowDto(
    val at: Instant,
    /** "09:30", in the tenant's zone: the same zone the rows are grouped into days by. */
    val time: String,
    val group: AdminLogGroup,
    val eventNames: List<String>,
    val sentence: String,
    val settings: List<String>,
    val automatic: Boolean,
    /** Google's response behind the row, while this scan still keeps it (30 days); null otherwise. */
    val evidenceUrl: String?,
)

data class AdminLogEvidenceDto(val fetchedAt: Instant, val httpStatus: Int, val requestParams: JsonNode, val responseBody: JsonNode)

/**
 * `GET /api/v1/scans/{id}/google-flagged` (spec 2026-11-20 §4.3): Google's own warnings from its sign-in log, newest first.
 * UNAVAILABLE: none of the ten names was read, never "no warnings". [since]: the first day the rows cover; [incomplete]: some
 * names were not read, so the list may be missing some.
 */
data class GoogleFlaggedDto(
    val jobId: UUID,
    val state: HygieneViewState,
    val unavailableReason: String?,
    val months: Int,
    val since: LocalDate?,
    val incomplete: Boolean,
    val rows: List<GoogleFlaggedRowDto>,
    /** Admin-log poll spec (2026-11-21) §4.1: Google's warnings the daily read found since this scan; absent when none. */
    @get:JsonInclude(JsonInclude.Include.NON_NULL)
    val sinceScan: GoogleFlaggedSinceDto? = null,
)

/** Spec §4.1: the daily read's warnings after the scan, newest first; [incomplete] when one of the ten names was unread. */
data class GoogleFlaggedSinceDto(
    val checkedAt: Instant,
    val checkedOn: LocalDate,
    val checkedTime: String,
    val incomplete: Boolean,
    val rows: List<GoogleFlaggedRowDto>,
    /** A later day's check did not finish: these rows are from the last one that did (ruling 880). */
    val latestCheckFailed: Boolean = false,
)

/** One warning: the day in the tenant's zone, the sentence (naming the account as People does), and Google's event name. */
data class GoogleFlaggedRowDto(val at: Instant, val date: LocalDate, val eventName: String, val sentence: String, val seatId: UUID?)
