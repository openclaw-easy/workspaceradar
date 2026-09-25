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
 *    seat last week is not "not using it".
 */
enum class AiSeatVerdict { IN_USE, NO_ACTIVITY_IN_APPS, NOT_JUDGED }

enum class NotJudgedReason { ACTIVITY_UNAVAILABLE, ACCOUNT_TOO_NEW }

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
     */
    fun judge(
        tenantId: UUID,
        assignments: List<LicenceAssignment>,
        users: List<GoogleUser>,
        activity: GeminiActivity,
        seatIdFor: (UUID, String) -> UUID,
    ): List<AiSeatJudgement> {
        val byEmail = users.associateBy { it.primaryEmail.lowercase() }
        val byId = users.associateBy { it.id }
        return assignments.mapNotNull { assignment ->
            val user = byEmail[assignment.userId.lowercase()] ?: byId[assignment.userId] ?: return@mapNotNull null
            val used = activity.byUserEmail[user.primaryEmail.lowercase()]
            val (verdict, reason) = when {
                !activity.fetched -> AiSeatVerdict.NOT_JUDGED to NotJudgedReason.ACTIVITY_UNAVAILABLE
                used != null && used.eventCount > 0 -> AiSeatVerdict.IN_USE to null
                // Younger than the window and nothing yet: too soon to say, not "not using it".
                user.creationTime.isAfter(activity.windowStart) -> AiSeatVerdict.NOT_JUDGED to NotJudgedReason.ACCOUNT_TOO_NEW
                else -> AiSeatVerdict.NO_ACTIVITY_IN_APPS to null
            }
            AiSeatJudgement(
                seatId = seatIdFor(tenantId, user.id),
                primaryEmail = user.primaryEmail,
                productId = assignment.productId,
                skuId = assignment.skuId,
                skuName = assignment.skuName,
                verdict = verdict,
                notJudgedReason = reason,
                eventCount = if (activity.fetched) used?.eventCount ?: 0 else null,
                lastActivityAt = used?.lastActivityAt,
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
