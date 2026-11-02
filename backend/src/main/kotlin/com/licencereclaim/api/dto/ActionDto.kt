package com.licencereclaim.api.dto

import com.fasterxml.jackson.annotation.JsonRawValue
import com.licencereclaim.agent.ActionOutcome
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.money.Currency
import java.time.Instant
import java.util.UUID

/** One Google call, verbatim (Rule 8): `request` and `response` are the stored JSON, not re-serialised. */
data class ActionCallDto(val endpoint: String, val verb: String, @get:JsonRawValue val request: String, val status: Int?, @get:JsonRawValue val response: String?)

data class ActionSummaryDto(val id: UUID, val outcome: ActionOutcome, val reason: String?, val startedAt: Instant, val finishedAt: Instant?)

/** An action: what was done to whom, on whose approval, what Google answered, and whether it can be undone. */
data class ActionDto(
    val id: UUID, val proposalId: UUID, val kind: ProposalKind, val seatId: UUID?, val primaryEmail: String?,
    val skuId: String?, val skuName: String?, val monthlyMinor: Long?, val currency: Currency?,
    val outcome: ActionOutcome, val reason: String?, val approvedBy: String?, val approvedAt: Instant?,
    val startedAt: Instant, val finishedAt: Instant?, val undoable: Boolean, val undoOfActionId: UUID?, val undoneByActionId: UUID?,
    /** The calls only on `GET /actions/{id}`; the list sends null. */
    val precheck: ActionCallDto?, val write: ActionCallDto?,
    /** The Directory read before a licence write: the user, by Google's id. Null on an action with none. */
    val identity: ActionCallDto? = null,
)

/** An approval's answer: the proposal as it now stands, and where to send the admin to grant a missing scope (else null). */
data class ApprovalDto(val proposal: ProposalDto, val grantUrl: String?)
data class ApproveAllRequestDto(val ids: List<UUID> = emptyList())
data class RefusedDto(val id: UUID, val reason: String)
data class ApproveAllResponseDto(val approved: List<UUID>, val refused: List<RefusedDto>, val grantUrl: String?)
