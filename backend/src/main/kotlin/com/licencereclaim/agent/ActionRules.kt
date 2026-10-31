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
     * The writer's worst case: two calls (the read, then the write), each at most 3 attempts; an
     * attempt is a token refresh and the request, each at most a 5 s connect plus a 30 s read
     * timeout (70 s); between attempts the longest wait is the writer's 30 s `Retry-After` cap
     * (its backoff is under 3 s). Per call 3 × 70 + 2 × 30 = 270 s; per execution 540 s, 9
     * minutes. 30 minutes is more than three times that, so only a dead process is reaped.
     * The writer's own test recomputes this from the constants and fails if it drifts.
     */
    val CLAIM_TIMEOUT: Duration = Duration.ofMinutes(30)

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

    /** The Directory write scope (spec §4.5) is needed only to change a user's suspended flag. */
    fun needsDirectoryWrite(kind: ProposalKind): Boolean = kind == ProposalKind.SUSPEND_USER || kind == ProposalKind.UNSUSPEND_USER

    /**
     * Spec §4.4: a done release is undoable for [UNDO_WINDOW]; a done suspension while no later
     * action touched the seat. Nothing else is undoable, nothing that was not DONE, and nothing
     * settled DONE only because the seat was gone ([SETTLED_SEAT_GONE]).
     */
    fun undoable(action: ActionRecord, laterOnSeat: Boolean, now: Instant): Boolean {
        if (action.outcome != ActionOutcome.DONE || laterOnSeat || inverseKind(action.kind) == null) return false
        // Settled by a scan that no longer saw the account: whether the write landed cannot be told, and there is no one to undo it on.
        if (action.reason == SETTLED_SEAT_GONE) return false
        val finished = action.finishedAt ?: return false
        return action.kind != ProposalKind.RELEASE_LICENCE || finished.plus(UNDO_WINDOW).isAfter(now)
    }
}
