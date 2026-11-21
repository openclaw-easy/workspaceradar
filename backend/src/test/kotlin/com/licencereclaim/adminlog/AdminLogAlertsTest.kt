package com.licencereclaim.adminlog

import com.licencereclaim.agent.BriefingAdminLog
import com.licencereclaim.agent.BriefingEmail
import com.licencereclaim.agent.BriefingFlagged
import com.licencereclaim.agent.BriefingTemplate
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.persistence.AdminLogActorKind
import com.licencereclaim.persistence.AdminLogEventRow
import com.licencereclaim.persistence.AdminLogTargetKind
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** Admin-log poll spec (2026-11-21) §4.3, rulings 870 to 875: the fixed list, the counting and the text. Pure. */
class AdminLogAlertsTest {
    private val at = Instant.parse("2026-11-21T08:00:00Z")
    private val job = UUID.randomUUID()
    private val admin = UUID.randomUUID()
    private val bob = UUID.randomUUID()
    private val day = LocalDate.of(2026, 11, 21)

    private fun row(
        key: String, name: String, target: UUID? = null, actor: AdminLogActorKind = AdminLogActorKind.SEAT,
        details: Map<String, Any?> = emptyMap(),
    ) = AdminLogEventRow(
        key, name, AdminLogEvents.group(name)!!, at, actor, null, null,
        if (target != null) AdminLogTargetKind.SEAT else AdminLogTargetKind.UNMATCHED, target, details, job, at,
    )

    @Test
    fun `the list is the spec's, and nothing else is ever a candidate`() {
        assertThat(AdminLogAlerts.NAMES).containsExactlyInAnyOrder(
            "GRANT_ADMIN_PRIVILEGE", "GRANT_DELEGATED_ADMIN_PRIVILEGES", "ASSIGN_ROLE", "TURN_OFF_2_STEP_VERIFICATION",
            "CREATE_EMAIL_MONITOR", "REQUEST_MAILBOX_DUMP", "AUTHORIZE_API_CLIENT_ACCESS",
            "account_disabled_hijacked", "account_disabled_password_leak", "gov_attack_warning",
        )
        assertThat(AdminLogEvents.NAMES).containsAll(AdminLogAlerts.NAMES)
        val f = AdminLogAlerts.facts("x.test", day, listOf(row("s", "SUSPEND_USER", bob), row("c", "CHANGE_APPLICATION_SETTING")), emptySet())
        assertThat(f.empty).isTrue()
        assertThat(f.eventKeys).isEmpty()
    }

    @Test
    fun `grants count distinct accounts, unmatched ones each, and an automated admin event is never counted`() {
        val f = AdminLogAlerts.facts(
            "x.test", day,
            listOf(
                row("g1", "ASSIGN_ROLE", bob), row("g2", "GRANT_ADMIN_PRIVILEGE", bob), row("g3", "ASSIGN_ROLE", null),
                row("g4", "ASSIGN_ROLE", admin, actor = AdminLogActorKind.SYSTEM),
            ),
            emptySet(),
        )
        assertThat(f.adminGrants).isEqualTo(2)
        assertThat(f.eventKeys).containsExactly("g1", "g2", "g3")
        assertThat(f.bits).containsExactly("2 accounts given admin rights")
    }

    @Test
    fun `2-step off counts only on an admin, or on an account given admin rights in the same alert`() {
        val carol = UUID.randomUUID()
        val f = AdminLogAlerts.facts(
            "x.test", day,
            listOf(
                row("t1", "TURN_OFF_2_STEP_VERIFICATION", admin), row("t2", "TURN_OFF_2_STEP_VERIFICATION", bob),
                row("t3", "TURN_OFF_2_STEP_VERIFICATION", null), row("t4", "TURN_OFF_2_STEP_VERIFICATION", carol), row("g", "ASSIGN_ROLE", carol),
            ),
            setOf(admin),
        )
        assertThat(f.twoSvOffAdmins).isEqualTo(2)
        assertThat(f.eventKeys).describedAs("bob's and the unmatched one stay uncounted").containsExactly("g", "t1", "t4")
        assertThat(f.bits).containsExactly("1 account given admin rights", "2-step verification turned off for 2 admin accounts")
    }

    @Test
    fun `Google's warnings count by account, automated or not, and every bit reads as the spec says`() {
        val f = AdminLogAlerts.facts(
            "x.test", day,
            listOf(
                row("m", "CREATE_EMAIL_MONITOR", bob), row("d", "REQUEST_MAILBOX_DUMP", bob), row("a1", "AUTHORIZE_API_CLIENT_ACCESS", details = mapOf("client" to "123")),
                row("a2", "AUTHORIZE_API_CLIENT_ACCESS", details = mapOf("client" to "123")),
                row("h1", "account_disabled_hijacked", bob, AdminLogActorKind.SYSTEM), row("h2", "account_disabled_hijacked", bob),
                row("p", "account_disabled_password_leak", null, details = mapOf(AdminLogEvents.TARGET_EMAIL to "gone@x.test")),
                row("v", "gov_attack_warning", admin),
            ),
            emptySet(),
        )
        assertThat(f.bits).containsExactly(
            "1 email monitor set up", "1 mailbox export requested", "domain-wide access given to 1 API client",
            "1 account disabled by Google as hijacked", "1 account disabled by Google after a password leak",
            "a possible government-backed attack on 1 account",
        )
        assertThat(f.eventKeys).hasSize(8)
    }

    @Test
    fun `the alert email is template text with counts only, one a day said, and its subject names one bit or the count`() {
        val links = BriefingEmail.Links("https://app.test/home", { "https://app.test/p/$it" }, "https://app.test/agent/unsubscribe?t=x", "https://app.test/settings")
        val one = AdminLogAlerts.facts("x.test", day, listOf(row("g", "ASSIGN_ROLE", bob)), emptySet())
        val email = BriefingEmail.adminAlert(one, links, "https://app.test/security", "Radar", "admin@x.test")
        assertThat(email.subject).isEqualTo("Same-day alert for x.test: 1 account given admin rights")
        assertThat(email.text).contains(
            "High-risk changes on x.test",
            "Radar's daily check of Google's logs on 21 November 2026 found: 1 account given admin rights.",
            "If you did not expect this, check it now. Security in the app shows who and when.",
            "Open Security: https://app.test/security",
            "The Admin console's alert center and the account's page have Google's details.",
            "You're getting this because same-day security alerts are on for x.test. Radar sends at most one a day.",
            "Stop these emails: https://app.test/agent/unsubscribe?t=x",
        )
        assertThat(email.headers).containsKey("List-Unsubscribe")
        val two = AdminLogAlerts.facts("x.test", day, listOf(row("g", "ASSIGN_ROLE", bob), row("m", "CREATE_EMAIL_MONITOR", bob), row("n", "CREATE_EMAIL_MONITOR", bob)), emptySet())
        assertThat(BriefingEmail.adminAlertSubject(two)).isEqualTo("Same-day alert for x.test: 3 high-risk changes")
        assertThat(BriefingEmail.adminAlert(two, links, "https://app.test/security", "Radar", "admin@x.test").html).contains("<h2", "Open Security").doesNotContain("@x.test<")
    }

    @Test
    fun `Home's daily-check line uses the briefing's bits, says the partial read, and says nothing when there is nothing`() {
        val scanOn = LocalDate.of(2026, 11, 18)
        assertThat(BriefingTemplate.dailyCheckLead(BriefingAdminLog.NONE, BriefingFlagged.NONE, scanOn)).isNull()
        assertThat(BriefingTemplate.dailyCheckLead(BriefingAdminLog(adminGrants = 1, suspended = 2), BriefingFlagged.NONE, scanOn))
            .isEqualTo("Since the scan on 18 November 2026, Radar's daily check found in Google's admin log: 1 account given admin rights, 2 accounts suspended.")
        assertThat(BriefingTemplate.dailyCheckLead(BriefingAdminLog.NONE, BriefingFlagged(hijacked = 1), scanOn))
            .isEqualTo("Since the scan on 18 November 2026, Radar's daily check found that Google flagged in its sign-in log: 1 account disabled as hijacked.")
        assertThat(BriefingTemplate.dailyCheckLead(BriefingAdminLog(emailMonitors = 1, incomplete = true), BriefingFlagged(govAttack = 1), scanOn))
            .isEqualTo(
                "Since the scan on 18 November 2026, Radar's daily check found in Google's admin log: 1 email monitor set up. " +
                    "Google flagged in its sign-in log: a possible government-backed attack on 1 account. Part of the log could not be read on the daily check.",
            )
    }

    @Test
    fun `the briefing's own leads are unchanged by sharing their bits`() {
        val a = BriefingAdminLog(adminGrants = 1, suspended = 1, deleted = 1, since = LocalDate.of(2026, 11, 12))
        assertThat(BriefingTemplate.adminLogLead(a)).isEqualTo("In Google's admin log since 12 November 2026: 1 account given admin rights, 1 account suspended, 1 deleted.")
        assertThat(BriefingTemplate.flaggedLead(BriefingFlagged(passwordLeak = 2, firstLook = true)))
            .isEqualTo("In case you missed it, Google flagged in its sign-in log in the 7 days before this scan: 2 accounts disabled after a password leak. The Admin console's alert center and the account's page have the details.")
    }
}
