package com.licencereclaim.api.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.licencereclaim.agent.DataTransferRules.TransferStatus
import com.licencereclaim.agent.HoldReason
import com.licencereclaim.agent.TransferView
import java.time.Instant
import java.util.UUID

/** `GET /api/v1/agent/transfers/options?seatId=` (data transfer spec §3.1). */
data class TransferOptionsDto(
    val unavailable: String?,
    val recipients: List<TransferRecipientDto>,
    val needsGrant: Boolean,
    val paid: Boolean,
)

data class TransferRecipientDto(val seatId: UUID, val email: String)

/** `POST /api/v1/agent/transfers`: [confirmed] is the "cannot be undone" box the dialog makes the admin tick (ruling 1060). */
data class TransferRequestDto(val seatId: UUID?, val recipientSeatId: UUID?, val includeCalendar: Boolean = false, val confirmed: Boolean = false)

/** The answer to a transfer approval: the transfer as stored, and where to grant the scope when it is not yet held. */
data class TransferApprovalDto(val transfer: TransferDto, val grantUrl: String?)

/**
 * One transfer as the app shows it (spec §7.2). [status] is Radar's ([TransferStatus]); [googleStatus], [driveStatus] and
 * [calendarStatus] are Google's own codes, verbatim, or null when Google gave none.
 */
data class TransferDto(
    val proposalId: UUID,
    val seatId: UUID,
    val recipientSeatId: UUID,
    val recipientEmail: String?,
    val includeCalendar: Boolean,
    val status: TransferStatus,
    val googleStatus: String?,
    val driveStatus: String?,
    val calendarStatus: String?,
    val approvedBy: String?,
    val approvedAt: Instant?,
    val requestedAt: Instant?,
    val checkedAt: Instant?,
    val finishedAt: Instant?,
    val actionId: UUID?,
    val holdReason: HoldReason?,
    /** Approved and only waiting (held for the scope, the rate or a scan): the admin may still withdraw it. */
    val withdrawable: Boolean,
    /** The action's reason when it did not go through (`HTTP_400`, `SOURCE_NOT_SUSPENDED`, ...); null otherwise. */
    val reason: String? = null,
    /** When an approval that has not reached Google lapses (ruling 1095); null once it ran. */
    val expiresAt: Instant? = null,
    /** Ruling 1102: not over, and its status cannot be read for want of the Data Transfer permission; the row offers the grant. */
    val needsGrant: Boolean = false,
)

fun TransferView.toDto(withdrawable: Boolean = false) = TransferDto(
    proposalId = record.proposalId, seatId = record.sourceSeatId, recipientSeatId = record.recipientSeatId, recipientEmail = recipientEmail,
    includeCalendar = record.includeCalendar, status = shown, googleStatus = record.googleStatus, driveStatus = record.driveStatus,
    calendarStatus = record.calendarStatus, approvedBy = proposal?.decidedBy, approvedAt = proposal?.decidedAt, requestedAt = record.requestedAt,
    checkedAt = record.checkedAt, finishedAt = record.finishedAt, actionId = record.actionId, holdReason = proposal?.holdReason,
    withdrawable = withdrawable, reason = reason,
    expiresAt = proposal?.expiresAt?.takeIf { shown == TransferStatus.WAITING },
    needsGrant = needsGrant,
)

/**
 * A leaver's transfer, on the checklist (spec §7.2): [offer] is true while a transfer can be approved for them now, [latest] is
 * their newest transfer, whatever became of it. The whole object is absent while the feature is off for the tenant.
 */
data class LeaverTransferDto(
    val offer: Boolean,
    @get:JsonInclude(JsonInclude.Include.NON_NULL) val latest: TransferDto?,
)
