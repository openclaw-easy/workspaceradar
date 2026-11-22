package com.licencereclaim.agent

import com.fasterxml.jackson.databind.ObjectMapper
import java.time.Duration
import java.time.Instant

/**
 * The deterministic part of acting (spec §4.3, §4.4): how far a Google call got and what that
 * makes of the action, whether the precondition read allows the write, which kind undoes which,
 * and when an undo is still offered. Pure: no Spring, no clock, no I/O ([com.licencereclaim.ArchitectureTest]).
 */
object ActionRules {
    /** Spec §4.3: at most this many actions per tenant per day; above it, approvals wait. */
    const val MAX_PER_DAY = 50
    /** The newest finished scan must be at most this old for an approval to run. */
    val MAX_SCAN_AGE: Duration = Duration.ofDays(8)
    /** Spec §4.4: a release can be undone (re-assigned) for this long. */
    val UNDO_WINDOW: Duration = Duration.ofDays(14)
    /**
     * A RUNNING claim older than this belongs to a process that died: reaped as UNKNOWN_OUTCOME.
     * It must outlast any live execution, or the sweep reaps a call still waiting for Google.
     * The writer's worst case for a licence or suspension write: three calls (the Directory read, the licence read, the write),
     * each at most 3 attempts; an attempt is a token refresh and the request, each cut off by the
     * writer's 35 s deadline, which covers a whole body as a read timeout does not (70 s); between attempts the longest wait is the writer's
     * 30 s `Retry-After` cap (its backoff is under 3 s). Per call 3 × 70 + 2 × 30 = 270 s; per
     * execution 810 s, 13.5 minutes. 30 minutes is more than twice that, so only a dead process is reaped.
     * A data transfer has its own, longer one ([TRANSFER_CLAIM_TIMEOUT], ruling 1068 as amended by 1087).
     * The writer's own test recomputes both from the constants and fails if they drift.
     */
    val CLAIM_TIMEOUT: Duration = Duration.ofMinutes(30)

    /**
     * Ruling 1087 (M-6): a data transfer's five calls (the leaver's Directory read, the recipient's, the applications list, the
     * transfer list, the request) at 270 s each are 1350 s, 22.5 minutes; 60 minutes is more than twice that. Only this kind waits
     * that long, so a release or suspension whose process died is reaped after 30 minutes as before.
     */
    val TRANSFER_CLAIM_TIMEOUT: Duration = Duration.ofMinutes(60)

    /** The claim timeout of [kind]. */
    fun claimTimeout(kind: ProposalKind): Duration = if (kind == ProposalKind.TRANSFER_DATA) TRANSFER_CLAIM_TIMEOUT else CLAIM_TIMEOUT

    /**
     * Ruling 26: a scan that left a Licensing assignment of a release's SKU unmatched (named no Directory user) does not
     * settle that release from the licence being absent, but only while the scan started within this long of the unknown
     * action's end. Licensing catches up with a rename within days; after this, an unrelated unmatched assignment of the
     * same SKU would hold the release for ever, so the scan settles from what it measured.
     */
    val UNMATCHED_SKU_WAIT: Duration = Duration.ofDays(14)

    /** The reason on a DONE row settled by a scan in which the seat no longer appears (ruling 26): not undoable. */
    const val SETTLED_SEAT_GONE = "SETTLED_BY_SCAN_SEAT_GONE"

    private val json = ObjectMapper()

    /** The reason on the SKIPPED_CHANGED row of a seat the newest scan rules out ([ProposalRules.writeBlocker]). */
    fun skipReason(blocker: ProposalRules.Blocker): String = when (blocker) {
        ProposalRules.Blocker.ADMIN_SEAT -> "SEAT_IS_ADMIN"
        ProposalRules.Blocker.CONNECTED_ADMIN -> "SEAT_IS_CONNECTED_ADMIN"
        ProposalRules.Blocker.ACTIVE -> "SEAT_ACTIVE"
        ProposalRules.Blocker.DEGRADED -> "SEAT_NOT_JUDGED"
        else -> "SEAT_NOT_ELIGIBLE"
    }

    /**
     * What a write's transport and status make of the action. A 2xx is done. Any 4xx is a refusal
     * Google made before changing anything (429 included: the HTTP layer has already retried it),
     * so it failed cleanly. A 5xx, or no answer after the request left, may have changed the
     * domain: unknown, never retried (spec §4.3). A request that never left failed cleanly.
     */
    fun outcomeOf(status: Int?, transport: Transport): Pair<ActionOutcome, String?> = when (transport) {
        Transport.NOT_SENT -> ActionOutcome.FAILED to "UNREACHABLE"
        Transport.MAY_HAVE_BEEN_SENT -> ActionOutcome.UNKNOWN_OUTCOME to "NO_ANSWER"
        Transport.ANSWERED -> when {
            status == null -> ActionOutcome.UNKNOWN_OUTCOME to "NO_ANSWER"
            status in 200..299 -> ActionOutcome.DONE to null
            status in 400..499 -> ActionOutcome.FAILED to "HTTP_$status"
            else -> ActionOutcome.UNKNOWN_OUTCOME to "HTTP_$status"
        }
    }

    /**
     * A refusal worth naming, or null for the plain status. Google's licensing API answers 400 with "Combination of product and
     * sku is invalid or the product has auto-assigned feature enabled" when automatic licensing is on (first seen live 2026-11-03).
     * The sentence has two halves, and only the second can be the case here: the read just before the write found the assignment
     * under that same product and SKU.
     */
    fun refusalReason(status: Int?, responseJson: String?): String? {
        if (status != 400) return null
        val message = try {
            json.readTree(responseJson ?: return null)?.get("error")?.get("message")?.takeIf { it.isTextual }?.textValue()
        } catch (e: Exception) {
            null
        }
        return if (message?.contains("auto-assigned", ignoreCase = true) == true) "AUTO_LICENSING_ON" else null
    }

    /**
     * Why a call that never left was not sent. The writer records `{"error":"<ExceptionSimpleName>"}` when the
     * access token could not be had or the URL was malformed; a rejected credential (the admin's grant is gone)
     * is told apart from a plain connection failure so the admin is sent to reconnect, not to wait.
     */
    fun notSentReason(responseJson: String?): String {
        val error = try {
            json.readTree(responseJson ?: return "UNREACHABLE")?.get("error")?.takeIf { it.isTextual }?.textValue()
        } catch (e: Exception) {
            null
        }
        return if (error == "GoogleCredentialRejectedException") "CREDENTIAL_REJECTED" else "UNREACHABLE"
    }

    /** What the fresh Directory read says about the person a write is for. */
    enum class FreshUser {
        /** The user is there, and nothing here stands in the way. */
        FINE,
        /** 404: the account no longer exists. */
        GONE,
        /** The address the licence call would use now names someone else, or the same person under a new address: not what was approved. */
        ADDRESS_CHANGED,
        /** The user holds an admin role since the last scan (spec §4.2). */
        ADMIN,
        /** The read did not answer the question: any other status, or a body without the fields. Nothing is written. */
        UNREADABLE,
    }

    /**
     * Judges the Directory read (`users.get`) before a write. [expectedEmail] is the address a licence call would use; null
     * for a call addressed by the immutable Google id, where a changed address does not matter. An undo is not refused for
     * an admin role: it puts back what this app changed. "Not an admin" needs Google to have said no to both flags, as the
     * roster reads them: when in doubt nothing is written.
     */
    fun freshUser(kind: ProposalKind, status: Int?, body: String?, expectedEmail: String?): FreshUser {
        if (status == 404) return FreshUser.GONE
        if (status != 200) return FreshUser.UNREADABLE
        val user = try { json.readTree(body ?: return FreshUser.UNREADABLE) } catch (e: Exception) { return FreshUser.UNREADABLE }
        if (user == null || !user.isObject) return FreshUser.UNREADABLE
        if (expectedEmail != null) {
            val email = user.get("primaryEmail")?.takeIf { it.isTextual }?.textValue() ?: return FreshUser.UNREADABLE
            if (!email.trim().equals(expectedEmail.trim(), ignoreCase = true)) return FreshUser.ADDRESS_CHANGED
        }
        if (kind == ProposalKind.RELEASE_LICENCE || kind == ProposalKind.SUSPEND_USER) {
            val flags = listOf("isAdmin", "isDelegatedAdmin").map { user.get(it)?.takeIf { f -> f.isBoolean }?.booleanValue() }
            if (flags.any { it == true }) return FreshUser.ADMIN
            if (flags.any { it == null }) return FreshUser.UNREADABLE
        }
        return FreshUser.FINE
    }

    /**
     * Whether the fresh read says the write still makes sense: true to go ahead, false to skip
     * ([ActionOutcome.SKIPPED_CHANGED]), null when the read itself did not answer the question
     * (a 5xx, an unparseable body), in which case nothing is written and the action fails.
     * The Licensing GET answers 200 with the assignment or 404 when there is none; the Directory
     * GET answers the user with its `suspended` flag.
     */
    fun preconditionHolds(kind: ProposalKind, status: Int?, body: String?): Boolean? = when (kind) {
        ProposalKind.RELEASE_LICENCE -> when (status) { 200 -> true; 404 -> false; else -> null }
        ProposalKind.REASSIGN_LICENCE -> when (status) { 404 -> true; 200 -> false; else -> null }
        ProposalKind.SUSPEND_USER, ProposalKind.UNSUSPEND_USER -> when (status) {
            200 -> suspendedFlag(body)?.let { suspended -> if (kind == ProposalKind.SUSPEND_USER) !suspended else suspended }
            404 -> false
            else -> null
        }
        ProposalKind.REVIEW -> null
        // A transfer's checks are DataTransferRules': its executor branch never asks this.
        ProposalKind.TRANSFER_DATA -> null
    }

    private fun suspendedFlag(body: String?): Boolean? = try {
        json.readTree(body ?: return null)?.get("suspended")?.takeIf { it.isBoolean }?.booleanValue()
    } catch (e: Exception) {
        null
    }

    fun inverseKind(kind: ProposalKind): ProposalKind? = when (kind) {
        ProposalKind.RELEASE_LICENCE -> ProposalKind.REASSIGN_LICENCE
        ProposalKind.SUSPEND_USER -> ProposalKind.UNSUSPEND_USER
        else -> null
    }

    /** Data transfer spec §6: the Data Transfer scope is needed only to request a transfer and read where it stands. */
    fun needsDataTransfer(kind: ProposalKind): Boolean = kind == ProposalKind.TRANSFER_DATA

    /** The Directory write scope (spec §4.5) is needed only to change a user's suspended flag. */
    fun needsDirectoryWrite(kind: ProposalKind): Boolean = kind == ProposalKind.SUSPEND_USER || kind == ProposalKind.UNSUSPEND_USER

    /**
     * Spec §4.4: a done release is undoable for [UNDO_WINDOW] while no later action touched that licence; a done suspension
     * while no later action touched the seat and no scan has shown the seat unsuspended since ([ActionRecord.undoClosedAt]:
     * someone unsuspended it, so a suspension there now is theirs, not this app's). Nothing else is undoable, nothing that
     * was not DONE, and nothing settled DONE only because the seat was gone ([SETTLED_SEAT_GONE]).
     * [laterAction] is [com.licencereclaim.persistence.ActionRepository.laterActionBlocksUndo], which knows the difference.
     */
    fun undoable(action: ActionRecord, laterAction: Boolean, now: Instant): Boolean {
        if (action.outcome != ActionOutcome.DONE || laterAction || inverseKind(action.kind) == null) return false
        if (action.undoClosedAt != null) return false
        // Settled by a scan that no longer saw the account: whether the write landed cannot be told, and there is no one to undo it on.
        if (action.reason == SETTLED_SEAT_GONE) return false
        val finished = action.finishedAt ?: return false
        return action.kind != ProposalKind.RELEASE_LICENCE || finished.plus(UNDO_WINDOW).isAfter(now)
    }
}
