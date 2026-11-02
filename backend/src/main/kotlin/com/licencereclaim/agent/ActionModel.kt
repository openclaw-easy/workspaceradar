package com.licencereclaim.agent

import java.time.Instant
import java.util.UUID

enum class ActionOutcome { RUNNING, DONE, FAILED, UNKNOWN_OUTCOME, SKIPPED_CHANGED }

/** Why an APPROVED proposal has not run (spec §4.3). Every hold but UNKNOWN_OUTCOME is re-judged on each run. */
enum class HoldReason { SCOPE_REQUIRED, RATE_LIMITED, SCAN_STALE, UNKNOWN_OUTCOME }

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
)
