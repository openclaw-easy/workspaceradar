package com.licencereclaim.agent

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.UUID

class ActionRulesTest {
    private val now = Instant.parse("2026-10-31T10:00:00Z")

    @Test
    fun `an answered 2xx is DONE, a 4xx is FAILED with its status, a 5xx is UNKNOWN`() {
        assertThat(ActionRules.outcomeOf(200, Transport.ANSWERED)).isEqualTo(ActionOutcome.DONE to null)
        assertThat(ActionRules.outcomeOf(204, Transport.ANSWERED)).isEqualTo(ActionOutcome.DONE to null)
        assertThat(ActionRules.outcomeOf(403, Transport.ANSWERED)).isEqualTo(ActionOutcome.FAILED to "HTTP_403")
        assertThat(ActionRules.outcomeOf(404, Transport.ANSWERED)).isEqualTo(ActionOutcome.FAILED to "HTTP_404")
        assertThat(ActionRules.outcomeOf(429, Transport.ANSWERED)).isEqualTo(ActionOutcome.FAILED to "HTTP_429")
        assertThat(ActionRules.outcomeOf(500, Transport.ANSWERED)).isEqualTo(ActionOutcome.UNKNOWN_OUTCOME to "HTTP_500")
        assertThat(ActionRules.outcomeOf(503, Transport.ANSWERED)).isEqualTo(ActionOutcome.UNKNOWN_OUTCOME to "HTTP_503")
    }

    @Test
    fun `a request that never left is FAILED as unreachable, one that may have left is UNKNOWN`() {
        assertThat(ActionRules.outcomeOf(null, Transport.NOT_SENT)).isEqualTo(ActionOutcome.FAILED to "UNREACHABLE")
        assertThat(ActionRules.outcomeOf(null, Transport.MAY_HAVE_BEEN_SENT)).isEqualTo(ActionOutcome.UNKNOWN_OUTCOME to "NO_ANSWER")
    }

    @Test
    fun `the precondition holds when the licence is assigned for a release and absent for a re-assign`() {
        assertThat(ActionRules.preconditionHolds(ProposalKind.RELEASE_LICENCE, 200, """{"userId":"a@x"}""")).isTrue()
        assertThat(ActionRules.preconditionHolds(ProposalKind.RELEASE_LICENCE, 404, """{"error":{"code":404}}""")).isFalse()
        assertThat(ActionRules.preconditionHolds(ProposalKind.REASSIGN_LICENCE, 404, "{}")).isTrue()
        assertThat(ActionRules.preconditionHolds(ProposalKind.REASSIGN_LICENCE, 200, "{}")).isFalse()
    }

    @Test
    fun `the precondition for suspending reads the user's suspended flag, and an unreadable answer is unknown`() {
        assertThat(ActionRules.preconditionHolds(ProposalKind.SUSPEND_USER, 200, """{"suspended":false}""")).isTrue()
        assertThat(ActionRules.preconditionHolds(ProposalKind.SUSPEND_USER, 200, """{"suspended":true}""")).isFalse()
        assertThat(ActionRules.preconditionHolds(ProposalKind.UNSUSPEND_USER, 200, """{"suspended":true}""")).isTrue()
        assertThat(ActionRules.preconditionHolds(ProposalKind.UNSUSPEND_USER, 200, """{"suspended":false}""")).isFalse()
        assertThat(ActionRules.preconditionHolds(ProposalKind.SUSPEND_USER, 500, "<html>")).isNull()
        assertThat(ActionRules.preconditionHolds(ProposalKind.SUSPEND_USER, 200, "not json")).isNull()
        assertThat(ActionRules.preconditionHolds(ProposalKind.SUSPEND_USER, 404, "{}")).isFalse()
    }

    @Test
    fun `only releases and suspensions have an inverse, and only the directory writes need the new scope`() {
        assertThat(ActionRules.inverseKind(ProposalKind.RELEASE_LICENCE)).isEqualTo(ProposalKind.REASSIGN_LICENCE)
        assertThat(ActionRules.inverseKind(ProposalKind.SUSPEND_USER)).isEqualTo(ProposalKind.UNSUSPEND_USER)
        assertThat(ActionRules.inverseKind(ProposalKind.REASSIGN_LICENCE)).isNull()
        assertThat(ActionRules.inverseKind(ProposalKind.REVIEW)).isNull()
        assertThat(ActionRules.needsDirectoryWrite(ProposalKind.SUSPEND_USER)).isTrue()
        assertThat(ActionRules.needsDirectoryWrite(ProposalKind.UNSUSPEND_USER)).isTrue()
        assertThat(ActionRules.needsDirectoryWrite(ProposalKind.RELEASE_LICENCE)).isFalse()
        assertThat(ActionRules.needsDirectoryWrite(ProposalKind.REASSIGN_LICENCE)).isFalse()
    }

    private fun done(kind: ProposalKind, finishedAt: Instant) = ActionRecord(
        UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), kind, UUID.randomUUID(), "sku", "Google-Apps",
        null, null, ActionOutcome.DONE, null, "admin@x", finishedAt, null, finishedAt, finishedAt,
    )

    @Test
    fun `a release is undoable for 14 days, a suspension while nothing later touched the seat, a failure never`() {
        val release = done(ProposalKind.RELEASE_LICENCE, now.minus(Duration.ofDays(13)))
        assertThat(ActionRules.undoable(release, laterOnSeat = false, now = now)).isTrue()
        assertThat(ActionRules.undoable(release.copy(finishedAt = now.minus(Duration.ofDays(15))), laterOnSeat = false, now = now)).isFalse()
        assertThat(ActionRules.undoable(release, laterOnSeat = true, now = now)).isFalse()
        val suspend = done(ProposalKind.SUSPEND_USER, now.minus(Duration.ofDays(40)))
        assertThat(ActionRules.undoable(suspend, laterOnSeat = false, now = now)).isTrue()
        assertThat(ActionRules.undoable(suspend.copy(outcome = ActionOutcome.FAILED), laterOnSeat = false, now = now)).isFalse()
        assertThat(ActionRules.undoable(done(ProposalKind.REASSIGN_LICENCE, now), laterOnSeat = false, now = now)).isFalse()
        // Settled by a scan that no longer saw the account: nothing to put a licence back on, and whether the write landed is unknown.
        assertThat(ActionRules.undoable(release.copy(reason = ActionRules.SETTLED_SEAT_GONE), laterOnSeat = false, now = now)).isFalse()
        assertThat(ActionRules.undoable(suspend.copy(reason = ActionRules.SETTLED_SEAT_GONE), laterOnSeat = false, now = now)).isFalse()
        assertThat(ActionRules.undoable(release.copy(reason = "SETTLED_BY_SCAN"), laterOnSeat = false, now = now)).describedAs("seen landed by a scan").isTrue()
    }

    @Test
    fun `a call that never left names the rejected credential, anything else is unreachable`() {
        assertThat(ActionRules.notSentReason("""{"error":"GoogleCredentialRejectedException"}""")).isEqualTo("CREDENTIAL_REJECTED")
        assertThat(ActionRules.notSentReason("""{"error":"ConnectException"}""")).isEqualTo("UNREACHABLE")
        assertThat(ActionRules.notSentReason("""{"error":"IllegalArgumentException"}""")).isEqualTo("UNREACHABLE")
        assertThat(ActionRules.notSentReason(null)).isEqualTo("UNREACHABLE")
        assertThat(ActionRules.notSentReason("not json")).isEqualTo("UNREACHABLE")
        assertThat(ActionRules.notSentReason("""{"error":{"code":401}}""")).isEqualTo("UNREACHABLE")
    }
}
