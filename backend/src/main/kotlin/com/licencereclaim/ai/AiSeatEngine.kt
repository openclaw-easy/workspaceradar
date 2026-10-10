package com.licencereclaim.ai

import com.licencereclaim.google.GeminiActivity
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.google.LicenceAssignment
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/**
 * What a paid AI add-on seat is doing. Three verdicts, and the third one is what keeps the other
 * two honest:
 *
 *  - [IN_USE]: the Gemini-in-Workspace-apps log shows this person using Gemini in the window.
 *  - [NO_ACTIVITY_IN_APPS]: the log WAS read for the whole window and shows nothing for them.
 *    Named for exactly what it claims. The log covers Gemini inside Workspace apps only, so this
 *    is never presented as "unused": someone using only NotebookLM or the Gemini app would land
 *    here too, and the product must say so rather than imply otherwise.
 *  - [NOT_JUDGED]: we cannot say. Either the log was not readable (see [NotJudgedReason]), or
 *    the account is younger than the window and has shown nothing yet -- a new hire given an AI
 *    seat last week is not "not using it" -- or the add-on itself may be younger than the window.
 *
 * That last case needs history. The Licensing API gives no assignment date, and the Admin audit
 * log names a licence only by product name, not SKU id, and not per user for org-unit bulk
 * assignments -- too loose to price against. So the date comes from our own scans: the first
 * scan that saw a (seat, SKU) pair is a lower bound on when it was assigned.
 */
enum class AiSeatVerdict { IN_USE, NO_ACTIVITY_IN_APPS, NOT_JUDGED }

enum class NotJudgedReason {
    ACTIVITY_UNAVAILABLE,
    ACCOUNT_TOO_NEW,
    /** The tenant's first AI scan: every add-on's assignment date is unknown. */
    FIRST_OBSERVATION,
    /** First seen by a scan that started inside the window, so it may be younger than it. */
    ASSIGNED_RECENTLY,
}

data class AiSeatJudgement(
    val seatId: UUID,
    val primaryEmail: String,
    val productId: String,
    val skuId: String,
    val skuName: String,
    val verdict: AiSeatVerdict,
    val notJudgedReason: NotJudgedReason?,
    /** Events in the window; null when the log was not read (unknown, not zero). */
    val eventCount: Int?,
    val lastActivityAt: Instant?,
    /**
     * When our scans first saw this seat hold this SKU. Null means it was already held at the
     * tenant's first AI scan, so it predates our first look by an unknown amount.
     */
    val heldSince: Instant?,
)

/** The activity window, and whether it had to be shortened to data Google actually keeps. */
data class AiWindow(val start: Instant, val end: Instant, val degraded: Boolean)

/**
 * Pure: no I/O, no clock, no framework. `ArchitectureTest` keeps it that way, as it does for the
 * dormancy, pricing and savings engines.
 */
class AiSeatEngine {

    /**
     * `[today - thresholdDays, end of today)`, shortened if it reaches back before data Google
     * can return: the log only exists from [LOG_AVAILABLE_FROM], and keeps [RETENTION_DAYS]. A
     * shortened window is [AiWindow.degraded] -- a "no activity" verdict over a shorter span than
     * the admin asked for is weaker, and the product says so.
     */
    fun window(today: LocalDate, thresholdDays: Int): AiWindow {
        val end = today.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant()
        val requested = end.minus(Duration.ofDays(thresholdDays.toLong()))
        val earliestKept = end.minus(Duration.ofDays(RETENTION_DAYS))
        val start = maxOf(requested, LOG_AVAILABLE_FROM, earliestKept)
        return AiWindow(start, end, degraded = start.isAfter(requested))
    }

    /**
     * One judgement per AI add-on assignment that belongs to a user on the roster. An assignment
     * for someone not on the roster is skipped rather than guessed at; the caller counts those.
     *
     * The Licensing API names a user by email while test fixtures use Google's user id, so an
     * assignment is matched on either -- the same lesson as the per-seat evidence filter.
     *
     * [prior] is what the previous AI scan held: (seat, SKU) to its `heldSince`. Null when there
     * is no previous AI scan. A pair missing from it was assigned since, and is dated [now].
     */
    fun judge(
        tenantId: UUID,
        assignments: List<LicenceAssignment>,
        users: List<GoogleUser>,
        activity: GeminiActivity,
        seatIdFor: (UUID, String) -> UUID,
        prior: Map<Pair<UUID, String>, Instant?>?,
        now: Instant,
    ): List<AiSeatJudgement> {
        val byEmail = users.associateBy { it.primaryEmail.lowercase() }
        val byId = users.associateBy { it.id }
        return assignments.mapNotNull { assignment ->
            val user = byEmail[assignment.userId.lowercase()] ?: byId[assignment.userId] ?: return@mapNotNull null
            val seatId = seatIdFor(tenantId, user.id)
            val key = seatId to assignment.skuId
            val heldSince = when {
                prior == null -> null
                prior.containsKey(key) -> prior[key]
                else -> now
            }
            val used = activity.byUserEmail[user.primaryEmail.lowercase()]
            // This holder's own log unread while others' were (2026-10-10 audit): theirs is unknown.
            val read = activity.fetched && user.primaryEmail.lowercase() !in activity.unavailableUsers
            val (verdict, reason) = when {
                !read -> AiSeatVerdict.NOT_JUDGED to NotJudgedReason.ACTIVITY_UNAVAILABLE
                used != null && used.eventCount > 0 -> AiSeatVerdict.IN_USE to null
                // Younger than the window and nothing yet: too soon to say, not "not using it".
                user.creationTime.isAfter(activity.windowStart) -> AiSeatVerdict.NOT_JUDGED to NotJudgedReason.ACCOUNT_TOO_NEW
                prior == null -> AiSeatVerdict.NOT_JUDGED to NotJudgedReason.FIRST_OBSERVATION
                heldSince != null && heldSince.isAfter(activity.windowStart) ->
                    AiSeatVerdict.NOT_JUDGED to NotJudgedReason.ASSIGNED_RECENTLY
                else -> AiSeatVerdict.NO_ACTIVITY_IN_APPS to null
            }
            AiSeatJudgement(
                seatId = seatId,
                primaryEmail = user.primaryEmail,
                productId = assignment.productId,
                skuId = assignment.skuId,
                skuName = assignment.skuName,
                verdict = verdict,
                notJudgedReason = reason,
                eventCount = if (read) used?.eventCount ?: 0 else null,
                lastActivityAt = used?.lastActivityAt,
                heldSince = heldSince,
            )
        }
    }

    companion object {
        /** Google: "'Gemini in Workspace apps' logs will be available starting 2025-06-20". */
        val LOG_AVAILABLE_FROM: Instant = Instant.parse("2025-06-20T00:00:00Z")

        /** Google: "a rolling history of up to 180 days will be maintained". */
        const val RETENTION_DAYS = 180L
    }
}
