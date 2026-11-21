package com.licencereclaim.agent

/**
 * Spec 2026-11-20 §5: an action's title, in the words of Activity's list (`actionTitle` in `frontend/src/lib/actions.ts`), so the
 * CSV export says what the screen says. A change reads as done only when it landed: DONE, and not settled because the account
 * had gone (ruling 26). `ActionTextTest` and `actionTitles.test.ts` read one fixture; change both sides together (ruling 463).
 */
object ActionText {
    fun title(kind: ProposalKind, skuName: String?, outcome: ActionOutcome, reason: String?): String {
        val licence = skuName?.takeIf { it.isNotEmpty() }?.let { "the $it licence" } ?: "the licence"
        val landed = outcome == ActionOutcome.DONE && reason != SEAT_GONE
        return when (kind) {
            ProposalKind.RELEASE_LICENCE -> if (landed) "Released $licence" else "Release of $licence"
            ProposalKind.SUSPEND_USER -> if (landed) "Suspended the account" else "Suspension of the account"
            ProposalKind.REASSIGN_LICENCE -> if (landed) "Re-assigned $licence (undo)" else "Re-assignment of $licence (undo)"
            ProposalKind.UNSUSPEND_USER -> if (landed) "Unsuspended the account (undo)" else "Unsuspension of the account (undo)"
            ProposalKind.REVIEW -> "Review"
            // Data transfer spec §7.3: done means Google accepted the request, never that the files have moved.
            ProposalKind.TRANSFER_DATA -> if (landed) "Asked Google to transfer the files" else "Transfer of the files"
        }
    }

    /** A DONE row a scan settled because the account was gone: whether the change landed cannot be told. */
    const val SEAT_GONE = "SETTLED_BY_SCAN_SEAT_GONE"
}
