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

    private fun judgeOne(u: GoogleUser, a: GeminiActivity) =
        engine.judge(tenant, listOf(aiSeat(u.primaryEmail)), listOf(u), a, seatIdFor).single()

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
        val byEmail = engine.judge(tenant, listOf(aiSeat("MIXED.CASE@ex.test")), listOf(u), activity(true, "mixed.case@ex.test" to 1), seatIdFor)
        val byId = engine.judge(tenant, listOf(aiSeat("gid-42")), listOf(u), activity(true, "mixed.case@ex.test" to 1), seatIdFor)
        assertThat(byEmail.single().verdict).isEqualTo(AiSeatVerdict.IN_USE)
        assertThat(byId.single().verdict).isEqualTo(AiSeatVerdict.IN_USE)
        assertThat(byEmail.single().seatId).isEqualTo(seatIdFor(tenant, "gid-42"))
    }

    @Test
    fun `an assignment for someone not on the roster is skipped, not guessed`() {
        val result = engine.judge(tenant, listOf(aiSeat("ghost@ex.test")), listOf(user("u1")), activity(true), seatIdFor)
        assertThat(result).isEmpty()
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
