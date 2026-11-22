package com.licencereclaim.agent

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

enum class ActionOutcome { RUNNING, DONE, FAILED, UNKNOWN_OUTCOME, SKIPPED_CHANGED }

/**
 * Why an APPROVED proposal has not run (spec §4.3). SCOPE_REQUIRED, RATE_LIMITED, SCAN_STALE and NOT_PAID are re-judged on each
 * run. UNKNOWN_OUTCOME waits for a scan; SCHEDULE_MISSED and PLAN_CHANGED wait for the admin (scheduled actions spec §3.2,
 * ruling 612), so none of those three is run again by the sweep.
 */
enum class HoldReason {
    SCOPE_REQUIRED, RATE_LIMITED, SCAN_STALE, UNKNOWN_OUTCOME, NOT_PAID, PLAN_CHANGED, SCHEDULE_MISSED,
    /** Ruling 1093 (M-8): a release of a seat whose file transfer is not over waits for it; re-judged on each run. */
    TRANSFER_UNFINISHED;

    companion object {
        /** The holds the runner never picks up again: only a scan ([UNKNOWN_OUTCOME]) or the admin (the other two) ends them. */
        val NOT_RUN_AGAIN: Set<HoldReason> = setOf(UNKNOWN_OUTCOME, SCHEDULE_MISSED, PLAN_CHANGED)
    }
}

/** How far an HTTP call got: Google answered; it never left; or it left and no answer came back. */
enum class Transport { ANSWERED, NOT_SENT, MAY_HAVE_BEEN_SENT }

/** One Google call as it happened; [requestJson] and [responseJson] are stored verbatim (jsonb). */
data class RecordedCall(val endpoint: String, val verb: String, val requestJson: String, val status: Int?, val responseJson: String?)

data class ActionRecord(
    val id: UUID,
    val tenantId: UUID,
    val proposalId: UUID,
    val kind: ProposalKind,
    val subjectId: UUID?,
    val skuId: String?,
    val productId: String?,
    val precheck: RecordedCall?,
    val write: RecordedCall?,
    val outcome: ActionOutcome,
    val reason: String?,
    val approvedBy: String?,
    val approvedAt: Instant?,
    val undoOfActionId: UUID?,
    val startedAt: Instant,
    val finishedAt: Instant?,
    /** The Directory read before a licence write ([ActionRules.freshUser]); null when the action made none. */
    val identity: RecordedCall? = null,
    /** When a scan first showed a suspended seat unsuspended again: from then on undoing this suspension would reverse someone else's. */
    val undoClosedAt: Instant? = null,
    /** The schedule the action ran or was skipped under, copied by the claim (scheduled actions spec §3.2); null for an immediate approval. */
    val scheduled: ActionSchedule? = null,
    /** When the admin chose Run now on the approval's schedule (ruling 657), copied by the claim; null otherwise. */
    val runNowAt: Instant? = null,
    /** A data transfer's calls beyond the three slots, in the order made (V54): the recipient's read, the applications list. */
    val moreCalls: List<RecordedCall> = emptyList(),
)

/** What an evidence row keeps of its proposal's [Schedule] (V47): the date, the zone, when it was due, when the date was set. */
data class ActionSchedule(val scheduledFor: LocalDate, val zone: ZoneId, val dueAt: Instant, val scheduledAt: Instant)
