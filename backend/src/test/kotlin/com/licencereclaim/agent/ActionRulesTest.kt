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
    fun `a 400 naming the auto-assigned feature says automatic licensing is on, and any other refusal has no special reason`() {
        // Google's answer, verbatim, to the first live release (2026-11-03) on a domain with automatic licensing on.
        val autoAssigned = """{"error":{"code":400,"errors":[{"domain":"global","reason":"invalid","message":"Combination of product and sku is invalid or the product has auto-assigned feature enabled"}],"message":"Combination of product and sku is invalid or the product has auto-assigned feature enabled"}}"""
        assertThat(ActionRules.refusalReason(400, autoAssigned)).isEqualTo("AUTO_LICENSING_ON")
        assertThat(ActionRules.refusalReason(400, """{"error":{"code":400,"message":"Invalid value"}}""")).isNull()
        assertThat(ActionRules.refusalReason(403, autoAssigned)).describedAs("only a 400 means this").isNull()
        assertThat(ActionRules.refusalReason(400, "not json auto-assigned")).describedAs("an unreadable body says nothing").isNull()
        assertThat(ActionRules.refusalReason(400, null)).isNull()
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
        assertThat(ActionRules.undoable(release, laterAction = false, now = now)).isTrue()
        assertThat(ActionRules.undoable(release.copy(finishedAt = now.minus(Duration.ofDays(15))), laterAction = false, now = now)).isFalse()
        assertThat(ActionRules.undoable(release, laterAction = true, now = now)).isFalse()
        val suspend = done(ProposalKind.SUSPEND_USER, now.minus(Duration.ofDays(40)))
        assertThat(ActionRules.undoable(suspend, laterAction = false, now = now)).isTrue()
        assertThat(ActionRules.undoable(suspend.copy(outcome = ActionOutcome.FAILED), laterAction = false, now = now)).isFalse()
        assertThat(ActionRules.undoable(done(ProposalKind.REASSIGN_LICENCE, now), laterAction = false, now = now)).isFalse()
        // Settled by a scan that no longer saw the account: nothing to put a licence back on, and whether the write landed is unknown.
        assertThat(ActionRules.undoable(release.copy(reason = ActionRules.SETTLED_SEAT_GONE), laterAction = false, now = now)).isFalse()
        assertThat(ActionRules.undoable(suspend.copy(reason = ActionRules.SETTLED_SEAT_GONE), laterAction = false, now = now)).isFalse()
        assertThat(ActionRules.undoable(release.copy(reason = "SETTLED_BY_SCAN"), laterAction = false, now = now)).describedAs("seen landed by a scan").isTrue()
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

    private fun userBody(email: String? = "a@x.test", isAdmin: Boolean? = false, delegated: Boolean? = false) = buildList {
        add("\"id\":\"g\""); add("\"suspended\":false")
        email?.let { add("\"primaryEmail\":\"$it\"") }
        isAdmin?.let { add("\"isAdmin\":$it") }
        delegated?.let { add("\"isDelegatedAdmin\":$it") }
    }.joinToString(",", "{", "}")

    @Test
    fun `the fresh read refuses an admin, on either flag, for a release or a suspension`() {
        for (kind in listOf(ProposalKind.RELEASE_LICENCE, ProposalKind.SUSPEND_USER)) {
            assertThat(ActionRules.freshUser(kind, 200, userBody(), null)).isEqualTo(ActionRules.FreshUser.FINE)
            assertThat(ActionRules.freshUser(kind, 200, userBody(isAdmin = true), null)).isEqualTo(ActionRules.FreshUser.ADMIN)
            assertThat(ActionRules.freshUser(kind, 200, userBody(delegated = true), null)).isEqualTo(ActionRules.FreshUser.ADMIN)
            assertThat(ActionRules.freshUser(kind, 200, userBody(isAdmin = true, delegated = null), null)).describedAs("one yes is enough").isEqualTo(ActionRules.FreshUser.ADMIN)
        }
    }

    @Test
    fun `the fresh read takes "not an admin" only from Google saying no to both flags`() {
        val r = { b: String -> ActionRules.freshUser(ProposalKind.SUSPEND_USER, 200, b, null) }
        assertThat(r(userBody(isAdmin = null))).isEqualTo(ActionRules.FreshUser.UNREADABLE)
        assertThat(r(userBody(delegated = null))).isEqualTo(ActionRules.FreshUser.UNREADABLE)
        assertThat(r(userBody(isAdmin = null, delegated = null))).isEqualTo(ActionRules.FreshUser.UNREADABLE)
        assertThat(r("""{"isAdmin":"false","isDelegatedAdmin":false}""")).describedAs("not a boolean").isEqualTo(ActionRules.FreshUser.UNREADABLE)
        assertThat(r("""{"raw":"<html>"}""")).isEqualTo(ActionRules.FreshUser.UNREADABLE)
        assertThat(r("[]")).isEqualTo(ActionRules.FreshUser.UNREADABLE)
        assertThat(r("not json")).isEqualTo(ActionRules.FreshUser.UNREADABLE)
    }

    @Test
    fun `the fresh read compares the address a licence call would use, ignoring case, and only then`() {
        val r = { b: String, e: String? -> ActionRules.freshUser(ProposalKind.RELEASE_LICENCE, 200, b, e) }
        assertThat(r(userBody(email = "Jane@X.test"), "jane@x.test")).isEqualTo(ActionRules.FreshUser.FINE)
        assertThat(r(userBody(email = "new@x.test"), "jane@x.test")).isEqualTo(ActionRules.FreshUser.ADDRESS_CHANGED)
        assertThat(r(userBody(email = null), "jane@x.test")).isEqualTo(ActionRules.FreshUser.UNREADABLE)
        assertThat(r(userBody(email = "new@x.test"), null)).describedAs("a call by Google id is about the same person whatever the address").isEqualTo(ActionRules.FreshUser.FINE)
    }

    @Test
    fun `the fresh read does not refuse an undo for an admin role, but a re-assign still needs the same address`() {
        assertThat(ActionRules.freshUser(ProposalKind.UNSUSPEND_USER, 200, userBody(isAdmin = true), null)).isEqualTo(ActionRules.FreshUser.FINE)
        assertThat(ActionRules.freshUser(ProposalKind.REASSIGN_LICENCE, 200, userBody(isAdmin = true), "a@x.test")).isEqualTo(ActionRules.FreshUser.FINE)
        assertThat(ActionRules.freshUser(ProposalKind.REASSIGN_LICENCE, 200, userBody(email = "b@x.test"), "a@x.test")).isEqualTo(ActionRules.FreshUser.ADDRESS_CHANGED)
    }

    @Test
    fun `the fresh read's status decides first`() {
        assertThat(ActionRules.freshUser(ProposalKind.SUSPEND_USER, 404, "{}", null)).isEqualTo(ActionRules.FreshUser.GONE)
        for (status in listOf(null, 403, 500, 503)) {
            assertThat(ActionRules.freshUser(ProposalKind.SUSPEND_USER, status, userBody(), null)).describedAs("$status").isEqualTo(ActionRules.FreshUser.UNREADABLE)
        }
    }

    @Test
    fun `a suspension whose undo was closed by a scan is not undoable, and every blocker has its own skip reason`() {
        val suspend = done(ProposalKind.SUSPEND_USER, now.minus(Duration.ofDays(40)))
        assertThat(ActionRules.undoable(suspend.copy(undoClosedAt = now.minus(Duration.ofDays(1))), laterAction = false, now = now)).isFalse()
        assertThat(ActionRules.skipReason(ProposalRules.Blocker.ADMIN_SEAT)).isEqualTo("SEAT_IS_ADMIN")
        assertThat(ActionRules.skipReason(ProposalRules.Blocker.CONNECTED_ADMIN)).isEqualTo("SEAT_IS_CONNECTED_ADMIN")
        assertThat(ActionRules.skipReason(ProposalRules.Blocker.ACTIVE)).isEqualTo("SEAT_ACTIVE")
        assertThat(ActionRules.skipReason(ProposalRules.Blocker.DEGRADED)).isEqualTo("SEAT_NOT_JUDGED")
        assertThat(ActionRules.skipReason(ProposalRules.Blocker.IGNORED)).isEqualTo("SEAT_NOT_ELIGIBLE")
    }
}
