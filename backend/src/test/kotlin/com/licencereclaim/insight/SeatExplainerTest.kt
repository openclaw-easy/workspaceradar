package com.licencereclaim.insight

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

class SeatExplainerTest {
    private val june3 = Instant.parse("2026-06-03T10:00:00Z")
    private fun input(
        state: DormancyState = DormancyState.DORMANT,
        confidence: Confidence = Confidence.HIGH,
        suspended: Boolean = false,
        lastActivityAt: Instant? = june3,
        determiningSignal: String? = "gmail:timestamp_last_interaction",
        lastLoginMisleading: Boolean = false,
        latestByApp: Map<String, Instant?> = emptyMap(),
        stillReceivesMail: Boolean = false,
        holdsLicence: Boolean = true,
    ) = SeatExplanationInput(state, confidence, suspended, lastActivityAt, determiningSignal, lastLoginMisleading, latestByApp, stillReceivesMail, holdsLicence)

    /** The verdict is licence-blind; the sentence must not claim a licence the seat no longer holds (2026-10-25 audit). */
    @Test fun `a suspended seat is said to hold a licence only when it does`() {
        assertThat(SeatExplainer.explain(input(suspended = true))).isEqualTo("Suspended in Google Workspace, and still holding a licence.")
        assertThat(SeatExplainer.explain(input(suspended = true, holdsLicence = false)))
            .isEqualTo("Suspended in Google Workspace, with no licence left to release.")
    }

    @Test fun `an idle seat that still receives mail warns before the licence is removed`() {
        assertThat(SeatExplainer.explain(input(stillReceivesMail = true))).isEqualTo(
            "No activity since 3 June 2026 (last seen in Gmail). " +
                "Mail still arrives at this address: before removing the licence, keep it reachable " +
                "(an alias, a Google Group or forwarding), or that mail stops arriving.",
        )
    }

    @Test fun `the mail warning is only for idle seats`() {
        listOf(
            input(state = DormancyState.ACTIVE, stillReceivesMail = true),
            input(state = DormancyState.UNKNOWN, confidence = Confidence.DEGRADED, stillReceivesMail = true),
            input(suspended = true, stillReceivesMail = true),
        ).forEach { assertThat(SeatExplainer.explain(it)).doesNotContain("Mail still arrives") }
    }

    @Test fun `dormant with a last activity names the date and the app`() {
        assertThat(SeatExplainer.explain(input()))
            .isEqualTo("No activity since 3 June 2026 (last seen in Gmail).")
    }

    @Test fun `dormant with no activity at all says so`() {
        assertThat(SeatExplainer.explain(input(lastActivityAt = null, determiningSignal = null)))
            .isEqualTo("No recorded activity in any app we check.")
    }

    @Test fun `suspended wins over everything`() {
        assertThat(SeatExplainer.explain(input(suspended = true)))
            .isEqualTo("Suspended in Google Workspace, and still holding a licence.")
    }

    @Test fun `unknown is explained as not judged, never as inactive`() {
        assertThat(SeatExplainer.explain(input(state = DormancyState.UNKNOWN, confidence = Confidence.DEGRADED)))
            .isEqualTo("Couldn't be judged: Google's recent usage data for this person is missing or incomplete, and missing data is never counted as inactivity.")
    }

    @Test fun `a new account in its grace period is not judged yet`() {
        assertThat(SeatExplainer.explain(input(state = DormancyState.ACTIVE, determiningSignal = SeatExplainer.CREATION_SIGNAL)))
            .isEqualTo("A new account, created within the inactivity threshold, so it isn't judged yet.")
    }

    @Test fun `active names the app and date`() {
        assertThat(SeatExplainer.explain(input(state = DormancyState.ACTIVE, determiningSignal = "drive:timestamp_last_active_usage")))
            .isEqualTo("Last used Drive on 3 June 2026.")
    }

    @Test fun `an active seat with no recorded last activity is just in use`() {
        assertThat(SeatExplainer.explain(input(state = DormancyState.ACTIVE, lastActivityAt = null))).isEqualTo("In use.")
    }

    @Test fun `the sign-in sentence appears only for last-login-misleading seats`() {
        assertThat(SeatExplainer.explain(input(state = DormancyState.ACTIVE, lastLoginMisleading = true)))
            .isEqualTo(
                "Last used Gmail on 3 June 2026. The last sign-in is older than the threshold, " +
                    "so a tool that only checks sign-ins would call this seat inactive.",
            )
    }

    @Test fun `per-app detail lists each app, never when there was none`() {
        val text = SeatExplainer.explain(input(latestByApp = mapOf("Gmail" to june3, "Drive" to null)))
        assertThat(text).endsWith("Last used: Drive never, Gmail 3 June 2026.")
    }

    @Test fun `a sign-in is not listed as usage in the per-app detail`() {
        val text = SeatExplainer.explain(input(latestByApp = mapOf("Gmail" to june3, "Google (sign-in)" to june3)))
        assertThat(text).endsWith("Last used: Gmail 3 June 2026.").doesNotContain("sign-in")
        assertThat(SeatExplainer.explain(input(latestByApp = mapOf("Google (sign-in)" to june3)))).doesNotContain("Last used:")
    }

    @Test fun `degraded confidence is qualified`() {
        assertThat(SeatExplainer.explain(input(confidence = Confidence.DEGRADED)))
            .endsWith(" Some reports were missing or incomplete, so this is less certain.")
    }

    @Test fun `no pronoun is ever used for the person`() {
        val all = listOf(
            input(), input(suspended = true), input(state = DormancyState.ACTIVE, lastLoginMisleading = true),
            input(state = DormancyState.UNKNOWN), input(lastActivityAt = null),
        ).map(SeatExplainer::explain)
        all.forEach { assertThat(it).doesNotContainPattern("\\b(he|she|his|her|him|they|their)\\b") }
    }

    @Test fun `app names come from the signal key prefix`() {
        assertThat(SeatExplainer.appOf("chat:num_28day_conversations_read")).isEqualTo("Chat")
        assertThat(SeatExplainer.appOf("accounts:last_login_time")).isEqualTo("Google (sign-in)")
        assertThat(SeatExplainer.appOf(null)).isEqualTo("Workspace")
    }

    @Test
    fun `the three mail-app signals are named as the admin knows them`() {
        assertThat(SeatExplainer.appOf("gmail:timestamp_last_imap")).isEqualTo("Mail app (IMAP)")
        assertThat(SeatExplainer.appOf("gmail:timestamp_last_pop")).isEqualTo("Mail app (POP)")
        assertThat(SeatExplainer.appOf("gmail:timestamp_last_webmail")).isEqualTo("Gmail on the web")
        assertThat(SeatExplainer.appOf("gmail:timestamp_last_interaction")).isEqualTo("Gmail")
    }

    @Test
    fun `an active seat kept active by a mail app says so`() {
        val text = SeatExplainer.explain(
            SeatExplanationInput(
                DormancyState.ACTIVE, Confidence.HIGH, suspended = false,
                lastActivityAt = java.time.Instant.parse("2026-09-10T08:00:00Z"),
                determiningSignal = "gmail:timestamp_last_imap", lastLoginMisleading = false,
            ),
        )
        assertThat(text).startsWith("Last used Mail app (IMAP) on 10 September 2026.")
    }
}
