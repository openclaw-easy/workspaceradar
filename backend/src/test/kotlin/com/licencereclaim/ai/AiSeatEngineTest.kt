package com.licencereclaim.ai

import com.licencereclaim.google.GeminiActivity
import com.licencereclaim.google.GeminiUserActivity
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.google.LicenceAssignment
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

class AiSeatEngineTest {

    private val engine = AiSeatEngine()
    private val tenant = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val seatIdFor: (UUID, String) -> UUID = { t, id -> UUID.nameUUIDFromBytes("$t:$id".toByteArray()) }

    private val windowStart = Instant.parse("2026-06-25T00:00:00Z")
    private val windowEnd = Instant.parse("2026-09-23T00:00:00Z")

    private fun user(id: String, email: String = "$id@ex.test", created: String = "2024-01-01T00:00:00Z") = GoogleUser(
        id = id, primaryEmail = email, suspended = false, archived = false, orgUnitPath = "/",
        creationTime = Instant.parse(created), lastLoginTime = null,
    )

    private fun aiSeat(userId: String) = LicenceAssignment(userId, "101047", "1010470009", "AI Expanded Access")

    private fun activity(fetched: Boolean = true, vararg used: Pair<String, Int>) = GeminiActivity(
        byUserEmail = used.associate { (email, n) -> email to GeminiUserActivity(n, Instant.parse("2026-09-01T10:00:00Z")) },
        fetched = fetched, windowStart = windowStart, windowEnd = windowEnd,
    )

    private val now = Instant.parse("2026-09-22T12:00:00Z")

    /** Held at an earlier scan whose own start is unknown: the ordinary, judgeable case. */
    private fun heldBeforeBaseline(u: GoogleUser): Map<Pair<UUID, String>, Instant?> =
        mapOf((seatIdFor(tenant, u.id) to "1010470009") to null)

    private fun judgeOne(u: GoogleUser, a: GeminiActivity, prior: Map<Pair<UUID, String>, Instant?>? = heldBeforeBaseline(u)) =
        engine.judge(tenant, listOf(aiSeat(u.primaryEmail)), listOf(u), a, seatIdFor, prior, now).single()

    @Test
    fun `someone who used Gemini in the window is in use, with the count and time`() {
        val j = judgeOne(user("u1"), activity(true, "u1@ex.test" to 7))
        assertThat(j.verdict).isEqualTo(AiSeatVerdict.IN_USE)
        assertThat(j.eventCount).isEqualTo(7)
        assertThat(j.lastActivityAt).isEqualTo(Instant.parse("2026-09-01T10:00:00Z"))
    }

    @Test
    fun `a read log with nothing for them is no activity in apps -- a zero, not a null`() {
        val j = judgeOne(user("u1"), activity(true))
        assertThat(j.verdict).isEqualTo(AiSeatVerdict.NO_ACTIVITY_IN_APPS)
        assertThat(j.notJudgedReason).isNull()
        assertThat(j.eventCount).isEqualTo(0)
    }

    @Test
    fun `an unreadable log judges nobody -- absence of data is never absence of use`() {
        // The most important rule here. Without it, a tenant who has not granted the activity
        // permission would see every AI seat marked as unused.
        val j = judgeOne(user("u1"), activity(fetched = false))
        assertThat(j.verdict).isEqualTo(AiSeatVerdict.NOT_JUDGED)
        assertThat(j.notJudgedReason).isEqualTo(NotJudgedReason.ACTIVITY_UNAVAILABLE)
        assertThat(j.eventCount).describedAs("unknown, so null -- a 0 would claim we counted").isNull()
    }

    /** 2026-10-10 audit: one holder's log unreadable leaves that holder unjudged, not everyone. */
    @Test
    fun `a holder whose own log could not be read is not judged, the others are`() {
        val unread = user("u1")
        val read = user("u2")
        val activity = activity(true).copy(unavailableUsers = setOf("u1@ex.test"))
        val prior = heldBeforeBaseline(unread) + heldBeforeBaseline(read)
        val js = engine.judge(tenant, listOf(aiSeat("U1@ex.test"), aiSeat("u2@ex.test")), listOf(unread, read), activity, seatIdFor, prior, now)
            .associateBy { it.primaryEmail }

        assertThat(js.getValue("u1@ex.test").verdict).isEqualTo(AiSeatVerdict.NOT_JUDGED)
        assertThat(js.getValue("u1@ex.test").notJudgedReason).isEqualTo(NotJudgedReason.ACTIVITY_UNAVAILABLE)
        assertThat(js.getValue("u1@ex.test").eventCount).isNull()
        assertThat(js.getValue("u2@ex.test").verdict).isEqualTo(AiSeatVerdict.NO_ACTIVITY_IN_APPS)
    }

    @Test
    fun `an account younger than the window with nothing yet is too new, not unused`() {
        val newHire = user("u1", created = "2026-09-15T00:00:00Z")
        val j = judgeOne(newHire, activity(true))
        assertThat(j.verdict).isEqualTo(AiSeatVerdict.NOT_JUDGED)
        assertThat(j.notJudgedReason).isEqualTo(NotJudgedReason.ACCOUNT_TOO_NEW)
    }

    @Test
    fun `a new account that has already used Gemini is simply in use`() {
        val newHire = user("u1", created = "2026-09-15T00:00:00Z")
        assertThat(judgeOne(newHire, activity(true, "u1@ex.test" to 2)).verdict).isEqualTo(AiSeatVerdict.IN_USE)
    }

    @Test
    fun `matching is case-insensitive on email, and also works on Google's user id`() {
        val u = user("gid-42", email = "Mixed.Case@Ex.Test")
        val byEmail = engine.judge(tenant, listOf(aiSeat("MIXED.CASE@ex.test")), listOf(u), activity(true, "mixed.case@ex.test" to 1), seatIdFor, heldBeforeBaseline(u), now)
        val byId = engine.judge(tenant, listOf(aiSeat("gid-42")), listOf(u), activity(true, "mixed.case@ex.test" to 1), seatIdFor, heldBeforeBaseline(u), now)
        assertThat(byEmail.single().verdict).isEqualTo(AiSeatVerdict.IN_USE)
        assertThat(byId.single().verdict).isEqualTo(AiSeatVerdict.IN_USE)
        assertThat(byEmail.single().seatId).isEqualTo(seatIdFor(tenant, "gid-42"))
    }

    @Test
    fun `an assignment for someone not on the roster is skipped, not guessed`() {
        val result = engine.judge(tenant, listOf(aiSeat("ghost@ex.test")), listOf(user("u1")), activity(true), seatIdFor, emptyMap(), now)
        assertThat(result).isEmpty()
    }

    @Test
    fun `on the first AI scan nobody without activity is judged -- when the add-on was assigned is unknown`() {
        // B1: the Licensing API gives no assignment date. An add-on rolled out yesterday to a
        // long-standing account would otherwise show as "no activity", with its cost.
        val j = judgeOne(user("u1"), activity(true), prior = null)
        assertThat(j.verdict).isEqualTo(AiSeatVerdict.NOT_JUDGED)
        assertThat(j.notJudgedReason).isEqualTo(NotJudgedReason.FIRST_OBSERVATION)
        assertThat(j.heldSince).describedAs("held before our first look: start unknown").isNull()
    }

    @Test
    fun `on the first AI scan someone already using Gemini is still in use`() {
        assertThat(judgeOne(user("u1"), activity(true, "u1@ex.test" to 3), prior = null).verdict).isEqualTo(AiSeatVerdict.IN_USE)
    }

    @Test
    fun `an add-on that was not held at the previous scan is newly assigned, and dated now`() {
        val j = judgeOne(user("u1"), activity(true), prior = emptyMap())
        assertThat(j.verdict).isEqualTo(AiSeatVerdict.NOT_JUDGED)
        assertThat(j.notJudgedReason).isEqualTo(NotJudgedReason.ASSIGNED_RECENTLY)
        assertThat(j.heldSince).isEqualTo(now)
    }

    @Test
    fun `an add-on first seen inside the window is still too recent, and keeps its first-seen date`() {
        val u = user("u1")
        val firstSeen = windowStart.plusSeconds(86_400)
        val j = judgeOne(u, activity(true), prior = mapOf((seatIdFor(tenant, u.id) to "1010470009") to firstSeen))
        assertThat(j.notJudgedReason).isEqualTo(NotJudgedReason.ASSIGNED_RECENTLY)
        assertThat(j.heldSince).isEqualTo(firstSeen)
    }

    @Test
    fun `an add-on first seen before the window started is judged`() {
        val u = user("u1")
        val firstSeen = windowStart.minusSeconds(86_400)
        val j = judgeOne(u, activity(true), prior = mapOf((seatIdFor(tenant, u.id) to "1010470009") to firstSeen))
        assertThat(j.verdict).isEqualTo(AiSeatVerdict.NO_ACTIVITY_IN_APPS)
        assertThat(j.heldSince).isEqualTo(firstSeen)
    }

    @Test
    fun `an add-on held since before the first scan is judged from the second scan on`() {
        val j = judgeOne(user("u1"), activity(true))
        assertThat(j.verdict).isEqualTo(AiSeatVerdict.NO_ACTIVITY_IN_APPS)
        assertThat(j.heldSince).isNull()
    }

    @Test
    fun `the window covers the threshold and ends at the end of today`() {
        val w = engine.window(LocalDate.parse("2026-09-22"), 90)
        assertThat(w.end).isEqualTo(Instant.parse("2026-09-23T00:00:00Z"))
        assertThat(w.start).isEqualTo(Instant.parse("2026-06-25T00:00:00Z"))
        assertThat(w.degraded).isFalse()
    }

    @Test
    fun `a window reaching before the log existed is shortened and marked degraded`() {
        // 180 days back from 2025-09-01 reaches March 2025, before the log began on 2025-06-20.
        val w = engine.window(LocalDate.parse("2025-09-01"), 180)
        assertThat(w.start).isEqualTo(AiSeatEngine.LOG_AVAILABLE_FROM)
        assertThat(w.degraded).isTrue()
    }

    @Test
    fun `the longest threshold stays inside Google's 180-day retention, so it is not degraded`() {
        val w = engine.window(LocalDate.parse("2026-09-22"), 180)
        assertThat(w.degraded).isFalse()
    }
}
