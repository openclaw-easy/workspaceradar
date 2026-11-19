package com.licencereclaim.agent

import com.licencereclaim.adminlog.AdminLogNews
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.google.AdminLogGroup
import com.licencereclaim.persistence.AdminLogActorKind
import com.licencereclaim.persistence.AdminLogEventRow
import com.licencereclaim.persistence.AdminLogScanRecord
import com.licencereclaim.persistence.AdminLogTargetKind
import com.licencereclaim.persistence.EarlierAdminLogRead
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** Spec §2.2: the template-only ADMIN_LOG part, in counts and kinds only, never the model's. */
class BriefingAdminLogTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val s = Instant.parse("2026-11-19T08:00:00Z")
    private val p = Instant.parse("2026-11-12T08:00:00Z")
    private val all = AdminLogEvents.NAMES.toSet()
    private val scan = AdminLogScanRecord(true, null, s, all, emptySet(), emptySet(), 0)
    private val earlier = listOf(EarlierAdminLogRead(UUID.randomUUID(), p, all))
    private val a = UUID.randomUUID()
    private val b = UUID.randomUUID()

    private fun e(name: String, target: UUID? = null, details: Map<String, Any?> = emptyMap(), actor: AdminLogActorKind = AdminLogActorKind.SEAT, at: Instant = s.minusSeconds(3600), key: String = "$name|$target|$at") =
        AdminLogEventRow(key, name, AdminLogEvents.group(name)!!, at, actor, null, null,
            if (AdminLogEvents.spec(name)!!.targeted) (if (target == null) AdminLogTargetKind.UNMATCHED else AdminLogTargetKind.SEAT) else AdminLogTargetKind.NONE,
            target, details, UUID.randomUUID(), s)

    private fun briefing(news: List<AdminLogEventRow>, sc: AdminLogScanRecord = scan, before: List<EarlierAdminLogRead> = earlier, previousRead: Boolean = true) =
        AdminLogNews.briefing(sc, news, before, zone, previousRead)

    @Test
    fun `the lead names each kind with a count, in the spec's order, since the previous read`() {
        val log = briefing(listOf(
            e("CREATE_EMAIL_MONITOR", a), e("REQUEST_MAILBOX_DUMP", a), e("REQUEST_MAILBOX_DUMP", b, key = "dump2"),
            e("GRANT_ADMIN_PRIVILEGE", a), e("ASSIGN_ROLE", a, mapOf("superAdminRole" to true)), e("ASSIGN_ROLE", null),
            e("TURN_OFF_2_STEP_VERIFICATION", b), e("ENFORCE_STRONG_AUTHENTICATION"), e("SUSPEND_USER", a), e("SUSPEND_USER", b),
            e("DELETE_USER", b), e("CREATE_DATA_TRANSFER_REQUEST", a),
            e("CHANGE_APPLICATION_SETTING", details = mapOf("application" to "Gmail", "setting" to "Spam")),
            e("CHANGE_APPLICATION_SETTING", details = mapOf("application" to "Calendar", "setting" to "Sharing")),
        ))
        val f = BriefingFixtures.empty().copy(adminLog = log)
        assertThat(f.parts()).containsExactly(BriefingPart.ADMIN_LOG)
        assertThat(BriefingTemplate.lead(BriefingPart.ADMIN_LOG, f)).isEqualTo(
            "In Google's admin log since 12 November 2026: 1 email monitor set up, 2 mailbox exports requested, " +
                "2 accounts given admin rights, 2-step verification turned off for 1 account, 1 sign-in or app access setting changed, " +
                "2 accounts suspended, 1 deleted, 1 data transfer requested, 2 app settings changed in 2 apps.",
        )
        assertThat(BriefingTemplate.write(f).headline).isEqualTo("Admin changes on example.test")
    }

    @Test
    fun `automatic licensing comes first with its warning, and apps and delegation have their own words`() {
        val log = briefing(listOf(
            e("CHANGE_LICENSE_AUTO_ASSIGN", details = mapOf("product" to "Google Workspace", "newValue" to "true")),
            e("UPDATE_DYNAMIC_LICENSE", details = mapOf("product" to "Google Workspace")),
            e("AUTHORIZE_API_CLIENT_ACCESS", details = mapOf("client" to "123", "scopeCount" to 2)),
            e("ADD_APPLICATION", details = mapOf("application" to "Zoom")),
            e("DELETE_USER", a),
        ))
        assertThat(BriefingTemplate.lead(BriefingPart.ADMIN_LOG, BriefingFixtures.empty().copy(adminLog = log))).isEqualTo(
            "In Google's admin log since 12 November 2026: automatic licensing changed for 1 product, domain-wide access given to 1 API client, " +
                "1 Marketplace app installed, 1 account deleted. While automatic licensing is on, Google can give a released licence to someone else.",
        )
    }

    @Test
    fun `a first look says the seven days, and a partly read log says so after the bits`() {
        val first = briefing(listOf(e("SUSPEND_USER", a)), before = emptyList())
        assertThat(BriefingTemplate.lead(BriefingPart.ADMIN_LOG, BriefingFixtures.empty().copy(adminLog = first)))
            .isEqualTo("In Google's admin log in the 7 days before this scan: 1 account suspended.")
        val partial = briefing(listOf(e("SUSPEND_USER", a)), sc = scan.copy(readEvents = all - "DELETE_USER", notReadableEvents = setOf("DELETE_USER")))
        assertThat(BriefingTemplate.lead(BriefingPart.ADMIN_LOG, BriefingFixtures.empty().copy(adminLog = partial)))
            .endsWith("1 account suspended. Part of the log could not be read on this scan.")
    }

    @Test
    fun `since is never earlier than the window the read covered, when the previous read is older than it`() {
        // Ruling 246: the previous read 200 days back, the 180-day groups were read only from S minus 180 days.
        val old = briefing(listOf(e("SUSPEND_USER", a)), before = listOf(EarlierAdminLogRead(UUID.randomUUID(), s.minus(Duration.ofDays(200)), all)))
        assertThat(old.since).isEqualTo(LocalDate.of(2026, 5, 23))
        assertThat(old.firstLook).isFalse()
        assertThat(BriefingTemplate.lead(BriefingPart.ADMIN_LOG, BriefingFixtures.empty().copy(adminLog = old)))
            .isEqualTo("In Google's admin log since 23 May 2026: 1 account suspended.")
        // Only the settings read on S, the previous read 60 days back: settings are read 35 days back.
        val settings = AdminLogEvents.namesIn(AdminLogGroup.SETTINGS).toSet()
        val onlySettings = briefing(
            listOf(e("CHANGE_APPLICATION_SETTING", details = mapOf("application" to "Gmail", "setting" to "Spam"))),
            sc = scan.copy(readEvents = settings, unreadEvents = all - settings),
            before = listOf(EarlierAdminLogRead(UUID.randomUUID(), s.minus(Duration.ofDays(60)), all)),
        )
        assertThat(onlySettings.since).isEqualTo(LocalDate.of(2026, 10, 15))
        // Inside every window the previous read stands: 30 days back.
        val recent = briefing(listOf(e("SUSPEND_USER", a)), before = listOf(EarlierAdminLogRead(UUID.randomUUID(), s.minus(Duration.ofDays(30)), all)))
        assertThat(recent.since).isEqualTo(LocalDate.of(2026, 10, 20))
    }

    @Test
    fun `an automated change made by Google or a key is not counted, the same change by an admin is`() {
        val log = briefing(listOf(e("DELETE_USER", a, actor = AdminLogActorKind.SYSTEM), e("CREATE_EMAIL_MONITOR", b, actor = AdminLogActorKind.SYSTEM), e("DELETE_USER", b)))
        assertThat(log.deleted).isEqualTo(1)
        assertThat(log.emailMonitors).isZero()
    }

    @Test
    fun `admin changes head the briefing when every idle seat is ignored, and a change email names the domain once`() {
        val links = BriefingEmail.Links("https://app.test/home", { "https://app.test/p/$it" }, "https://app.test/u", "https://app.test/settings")
        val f = BriefingFixtures.priced().copy(idleIgnored = 60, adminLog = briefing(listOf(e("SUSPEND_USER", a))))
        val text = BriefingTemplate.write(f)
        assertThat(text.headline).isEqualTo("Admin changes on example.test")
        assertThat(BriefingEmail.render(f, text, emptyMap(), links, "Radar", "a@b.test", RoutineKind.CHANGES).subject)
            .isEqualTo("What changed on example.test: admin changes")
        assertThat(BriefingEmail.render(f, text, emptyMap(), links, "Radar", "a@b.test").subject)
            .isEqualTo("Your weekly briefing for example.test: Admin changes on example.test")
        // Without the log nothing moves: the ignored seats still read as nothing to attend to, and CHANGES keeps its subject.
        val none = BriefingFixtures.priced().copy(idleIgnored = 60)
        assertThat(BriefingTemplate.write(none).headline).isEqualTo(BriefingTemplate.CLEAN_HEADLINE)
        val changes = BriefingFixtures.changesOnly()
        assertThat(BriefingEmail.render(changes, BriefingTemplate.write(changes), emptyMap(), links, "Radar", "a@b.test", RoutineKind.CHANGES).subject)
            .isEqualTo("What changed on example.test")
    }

    @Test
    fun `an app installed, removed and installed again is one install, and a sign-in setting changed twice on one scope is one`() {
        val log = briefing(listOf(
            e("ADD_APPLICATION", details = mapOf("application" to "Zoom"), key = "i1"),
            e("REMOVE_APPLICATION", details = mapOf("application" to "Zoom"), key = "r1"),
            e("ADD_APPLICATION", details = mapOf("application" to "zoom"), key = "i2"),
            e("ADD_APPLICATION", details = mapOf("application" to "Slack"), key = "i3"),
            e("ENFORCE_STRONG_AUTHENTICATION", details = mapOf("scope" to "DOMAIN"), key = "s1"),
            e("ENFORCE_STRONG_AUTHENTICATION", details = mapOf("scope" to "DOMAIN"), key = "s2"),
            e("ENFORCE_STRONG_AUTHENTICATION", details = mapOf("scope" to "Sales"), key = "s3"),
        ))
        assertThat(log.appsInstalled).isEqualTo(2)
        assertThat(log.signInSettings).isEqualTo(2)
    }

    @Test
    fun `automated events, restores, renames and routing are not in the email`() {
        val log = briefing(listOf(
            e("SUSPEND_USER", a, actor = AdminLogActorKind.SYSTEM), e("UNSUSPEND_USER", a), e("UNDELETE_USER", a), e("RENAME_USER", a),
            e("UNASSIGN_ROLE", a), e("MAIL_ROUTING_DESTINATION_ADDED", a), e("REVOKE_3LO_TOKEN", a), e("DELETE_EMAIL_MONITOR", a),
        ))
        assertThat(log.empty).isTrue()
        assertThat(BriefingFixtures.empty().copy(adminLog = log).parts()).doesNotContain(BriefingPart.ADMIN_LOG)
    }

    @Test
    fun `a setting logged twice or as a pair counts once`() {
        val at = Instant.parse("2026-11-18T10:07:47.011Z")
        val log = briefing(listOf(
            e("CREATE_APPLICATION_SETTING", details = mapOf("application" to "Gmail", "setting" to "Footer rule"), at = at, key = "x1"),
            e("CREATE_APPLICATION_SETTING", details = mapOf("application" to "GMAIL", "setting" to "Footer rule"), at = at, key = "x2"),
            e("CHANGE_EMAIL_SETTING", details = mapOf("setting" to "Footer"), at = at, key = "x3"),
        ))
        assertThat(log.appSettings).isEqualTo(1)
        assertThat(log.apps).isEqualTo(1)
    }

    @Test
    fun `a whole log unread is a line under the coverage note only when the scan before read it`() {
        val unread = briefing(emptyList(), sc = scan.copy(fetched = false, readEvents = emptySet()))
        assertThat(unread.unreadWhole).isTrue()
        assertThat(unread.empty).isTrue()
        val f = BriefingFixtures.priced().copy(adminLog = unread)
        val links = BriefingEmail.Links("https://app.test/home", { "https://app.test/p/$it" }, "https://app.test/u", "https://app.test/settings")
        val text = BriefingEmail.render(f, BriefingTemplate.write(f), emptyMap(), links, "Radar", "a@b.test").text
        assertThat(text).contains("Google's admin log could not be read on this scan.")
        val never = briefing(emptyList(), sc = scan.copy(fetched = false, readEvents = emptySet()), previousRead = false)
        assertThat(never.unreadWhole).isFalse()
    }

    @Test
    fun `the model never sees the part, so a model text without it still passes the validator`() {
        val f = BriefingFixtures.priced().copy(adminLog = briefing(listOf(e("SUSPEND_USER", a))))
        assertThat(f.parts()).contains(BriefingPart.ADMIN_LOG)
        assertThat(f.stable().adminLog).isEqualTo(BriefingAdminLog.NONE)
        assertThat(BriefingPart.ADMIN_LOG).isNotIn(BriefingTemplate.MODEL_PARTS)
        val model = BriefingTemplate.write(f.stable())
        assertThat(BriefingValidator.validate(f, model)).isNull()
        assertThat(BriefingTemplate.complete(f, model).leads.getValue(BriefingPart.ADMIN_LOG)).startsWith("In Google's admin log since")
    }

    @Test
    fun `CHANGES drops its new admin roles only when the log read every admin access name and covers them`() {
        val covered = BriefingAdminLog(adminGrants = 1, adminAccessRead = true, since = LocalDate.of(2026, 11, 12))
        assertThat(BriefingFactsBuilder.newAdminRoles(1, covered)).isZero()
        assertThat(BriefingFactsBuilder.newAdminRoles(2, covered)).isEqualTo(2)
        assertThat(BriefingFactsBuilder.newAdminRoles(1, covered.copy(adminAccessRead = false))).isEqualTo(1)
    }

    @Test
    fun `a change email goes for admin changes alone, and for finding changes only when findings moved`() {
        val withLog = BriefingFixtures.empty().copy(adminLog = BriefingAdminLog(suspended = 1))
        assertThat(ChangesRoutine.worthSending(withLog, findingsMoved = false)).isTrue()
        assertThat(ChangesRoutine.worthSending(BriefingFixtures.changesOnly(), findingsMoved = false)).isFalse()
        assertThat(ChangesRoutine.worthSending(BriefingFixtures.changesOnly(), findingsMoved = true)).isTrue()
        assertThat(ChangesRoutine.worthSending(null, findingsMoved = true)).isFalse()
    }
}
