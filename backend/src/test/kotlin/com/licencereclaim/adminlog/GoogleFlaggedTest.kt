package com.licencereclaim.adminlog

import com.licencereclaim.agent.BriefingEmail
import com.licencereclaim.agent.BriefingFixtures
import com.licencereclaim.agent.BriefingFlagged
import com.licencereclaim.agent.BriefingPart
import com.licencereclaim.agent.BriefingTemplate
import com.licencereclaim.agent.ChangesRoutine
import com.licencereclaim.agent.RoutineKind
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.persistence.AdminLogActorKind
import com.licencereclaim.persistence.AdminLogEventRow
import com.licencereclaim.persistence.AdminLogScanRecord
import com.licencereclaim.persistence.AdminLogTargetKind
import com.licencereclaim.persistence.EarlierAdminLogRead
import com.licencereclaim.scan.AdminLogStage
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** Spec 2026-11-20 §4.2, §4.3: Google's account warnings, counted by account, new once, and the template's words. */
class GoogleFlaggedTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val s = Instant.parse("2026-11-19T08:00:00Z")
    private val p = Instant.parse("2026-11-12T08:00:00Z")
    private val all = AdminLogEvents.NAMES.toSet()
    private val scan = AdminLogScanRecord(true, null, s, all, emptySet(), emptySet(), 0)
    private val earlier = listOf(EarlierAdminLogRead(UUID.randomUUID(), p, all))
    private val a = UUID.randomUUID()
    private val b = UUID.randomUUID()

    private fun e(
        name: String, target: UUID? = null, email: String? = null, actor: AdminLogActorKind = AdminLogActorKind.UNKNOWN,
        at: Instant = s.minusSeconds(3600), key: String = "$name|$target|$email|$at", seenAt: Instant = s,
    ) = AdminLogEventRow(key, name, AdminLogEvents.group(name)!!, at, actor, null, null,
        if (target == null) AdminLogTargetKind.UNMATCHED else AdminLogTargetKind.SEAT, target,
        email?.let { mapOf(AdminLogStage.TARGET_EMAIL to it) }.orEmpty(), UUID.randomUUID(), seenAt)

    private fun briefing(news: List<AdminLogEventRow>, sc: AdminLogScanRecord = scan, before: List<EarlierAdminLogRead> = earlier) =
        GoogleFlagged.briefing(sc.login, news, before, zone)

    @Test
    fun `each bit counts distinct accounts, an unmatched one once per address, and automated callers count`() {
        val f = briefing(listOf(
            e("account_disabled_password_leak", a), e("account_disabled_password_leak", a, key = "again"),
            e("account_disabled_password_leak", null, "former@x.test"), e("account_disabled_password_leak", null, "former@x.test", key = "twice"),
            e("account_disabled_hijacked", null), e("account_disabled_hijacked", null, key = "no-address-2"),
            e("account_disabled_spamming", a), e("account_disabled_spamming_through_relay", a),
            e("account_disabled_generic", b, actor = AdminLogActorKind.SYSTEM),
            e("gov_attack_warning", b),
            e("suspicious_login", a), e("suspicious_programmatic_login", b), e("suspicious_login_less_secure_app", b),
            e("user_signed_out_due_to_suspicious_session_cookie", a),
        ))
        assertThat(f).isEqualTo(BriefingFlagged(
            passwordLeak = 2, hijacked = 2, spam = 1, otherDisabled = 1, govAttack = 1, suspicious = 2, suspiciousSession = 1,
            since = LocalDate.of(2026, 11, 12),
        ))
    }

    @Test
    fun `a seat-matched warning and an unmatched one about the same address are one account`() {
        // Ruling 492: the account was matched to its seat on one warning and unmatched (renamed away, or deleted) on the next.
        val f = briefing(listOf(
            e("account_disabled_password_leak", a, "carol@x.test"),
            e("account_disabled_password_leak", null, "Carol@X.test", key = "later"),
            e("account_disabled_hijacked", a, "carol@x.test"), e("account_disabled_hijacked", b, "dave@x.test"),
        ))
        assertThat(f.passwordLeak).isEqualTo(1)
        assertThat(f.hijacked).isEqualTo(2)
        assertThat(GoogleFlagged.account(e("suspicious_login", a))).describedAs("a seat row with no address kept").isEqualTo("seat:$a")
    }

    @Test
    fun `an admin change is never counted, and a whole sign-in log unread says nothing`() {
        assertThat(briefing(listOf(e("SUSPEND_USER", a))).empty).isTrue()
        val unread = scan.copy(readEvents = AdminLogEvents.ADMIN_NAMES, unreadEvents = AdminLogEvents.LOGIN_NAMES)
        assertThat(briefing(listOf(e("suspicious_login", a)), unread)).isEqualTo(BriefingFlagged.NONE)
    }

    @Test
    fun `a warning is new once, on the scan that first saw it, across two scans`() {
        val warning = e("suspicious_login", a, at = p.minus(Duration.ofHours(5)), seenAt = p)
        val firstScan = scan.copy(windowEnd = p)
        val before = listOf(EarlierAdminLogRead(UUID.randomUUID(), p.minus(Duration.ofDays(7)), all))
        val onFirst = AdminLogNews.newOn(listOf(warning), firstScan.login, before)
        assertThat(onFirst).containsExactly(warning)
        assertThat(AdminLogNews.newOn(listOf(warning), scan.login, earlier)).describedAs("the next scan already reported it").isEmpty()
    }

    @Test
    fun `a first look says the seven days, and a partly read sign-in log says so after the bits`() {
        val first = briefing(listOf(e("suspicious_login", a)), before = emptyList())
        assertThat(first.firstLook).isTrue()
        assertThat(first.since).isNull()
        assertThat(BriefingTemplate.flaggedLead(first)).isEqualTo(
            "In case you missed it, Google flagged in its sign-in log in the 7 days before this scan: suspicious sign-ins on 1 account. " +
                "The Admin console's alert center and the account's page have the details.",
        )
        val partly = briefing(listOf(e("suspicious_login", a)), scan.copy(readEvents = all - "gov_attack_warning", unreadEvents = setOf("gov_attack_warning")))
        assertThat(partly.incomplete).isTrue()
        assertThat(BriefingTemplate.flaggedLead(partly)).endsWith("have the details. Part of the sign-in log could not be read on this scan.")
        assertThat(briefing(listOf(e("suspicious_login", a)), scan.copy(unreadEvents = setOf("SUSPEND_USER"))).incomplete)
            .describedAs("an unread admin name is the admin log's, not this part's").isFalse()
    }

    @Test
    fun `the lead says every bit in the spec's order, with plurals`() {
        val f = BriefingFlagged(passwordLeak = 1, hijacked = 2, spam = 1, otherDisabled = 3, govAttack = 1, suspicious = 2, suspiciousSession = 1, since = LocalDate.of(2026, 11, 12))
        assertThat(BriefingTemplate.flaggedLead(f)).isEqualTo(
            "In case you missed it, Google flagged in its sign-in log since 12 November 2026: 1 account disabled after a password leak, " +
                "2 accounts disabled as hijacked, 1 account disabled for spam, 3 accounts disabled for another reason, " +
                "a possible government-backed attack on 1 account, suspicious sign-ins on 2 accounts, 1 account signed out over a suspicious session. " +
                "The Admin console's alert center and the account's page have the details.",
        )
        assertThat(BriefingTemplate.flaggedLead(BriefingFlagged(govAttack = 2, since = LocalDate.of(2026, 11, 12))))
            .contains(": a possible government-backed attack on 2 accounts.")
    }

    @Test
    fun `the part comes after the admin log and before proposals, is the template's alone, and heads a briefing only alone`() {
        val flagged = BriefingFlagged(suspicious = 1, since = LocalDate.of(2026, 11, 12))
        val alone = BriefingFixtures.empty().copy(flagged = flagged)
        assertThat(alone.parts()).containsExactly(BriefingPart.FLAGGED)
        assertThat(BriefingTemplate.write(alone).headline).isEqualTo("Google's account warnings on example.test")
        assertThat(BriefingTemplate.write(alone).leads[BriefingPart.FLAGGED]).isEqualTo(BriefingTemplate.flaggedLead(flagged))
        val withLog = alone.copy(adminLog = com.licencereclaim.agent.BriefingAdminLog(suspended = 1))
        assertThat(withLog.parts()).containsExactly(BriefingPart.ADMIN_LOG, BriefingPart.FLAGGED)
        assertThat(BriefingTemplate.write(withLog).headline).isEqualTo("Admin changes on example.test")
        assertThat(BriefingPart.entries.indexOf(BriefingPart.FLAGGED)).isEqualTo(BriefingPart.entries.indexOf(BriefingPart.ADMIN_LOG) + 1)
        // Drive sharing spec §6.3 and alert center spec §5.2: DRIVE_SHARING and ALERT_CENTER sit between FLAGGED and PROPOSE.
        assertThat(BriefingPart.entries.indexOf(BriefingPart.PROPOSE)).isEqualTo(BriefingPart.entries.indexOf(BriefingPart.FLAGGED) + 3)
        assertThat(BriefingTemplate.MODEL_PARTS).doesNotContain(BriefingPart.FLAGGED)
        assertThat(alone.stable().flagged).isEqualTo(BriefingFlagged.NONE)
        // The model's words for the other parts never carry this part: complete() adds the template's lead.
        val model = com.licencereclaim.agent.BriefingText("Model headline", mapOf(BriefingPart.FLAGGED to "model words"))
        assertThat(BriefingTemplate.complete(alone, model).leads[BriefingPart.FLAGGED]).isEqualTo(BriefingTemplate.flaggedLead(flagged))
    }

    @Test
    fun `a change email goes for Google's warnings alone and says so in its subject`() {
        val links = BriefingEmail.Links("https://app.test/home", { "https://app.test/p/$it" }, "https://app.test/u", "https://app.test/settings")
        val f = BriefingFixtures.empty().copy(flagged = BriefingFlagged(hijacked = 1, since = LocalDate.of(2026, 11, 12)))
        assertThat(ChangesRoutine.worthSending(f, findingsMoved = false)).isTrue()
        assertThat(BriefingEmail.render(f, BriefingTemplate.write(f), emptyMap(), links, "Radar", "a@b.test", RoutineKind.CHANGES).subject)
            .isEqualTo("What changed on example.test: Google's account warnings")
        val body = BriefingEmail.render(f, BriefingTemplate.write(f), emptyMap(), links, "Radar", "a@b.test").text
        assertThat(body).contains("1 account disabled as hijacked")
    }

    @Test
    fun `each row says what Google did, to whom, and a disabled account's reason`() {
        assertThat(GoogleFlagged.sentence("account_disabled_password_leak", "bob@x.test")).isEqualTo("Google disabled bob@x.test after a password leak")
        assertThat(GoogleFlagged.sentence("account_disabled_hijacked", "bob@x.test")).isEqualTo("Google disabled bob@x.test as hijacked")
        assertThat(GoogleFlagged.sentence("account_disabled_spamming_through_relay", "bob@x.test")).isEqualTo("Google disabled bob@x.test for spam")
        assertThat(GoogleFlagged.sentence("account_disabled_generic", "bob@x.test")).isEqualTo("Google disabled bob@x.test")
        assertThat(GoogleFlagged.sentence("gov_attack_warning", "bob@x.test")).isEqualTo("Google warned that bob@x.test might have been targeted by a government-backed attack")
        assertThat(GoogleFlagged.sentence("suspicious_programmatic_login", "bob@x.test")).isEqualTo("Google flagged a suspicious sign-in to bob@x.test")
        assertThat(GoogleFlagged.sentence("user_signed_out_due_to_suspicious_session_cookie", "bob@x.test")).isEqualTo("Google signed bob@x.test out over a suspicious session")
        assertThat(AdminLogEvents.LOGIN_NAMES.map { GoogleFlagged.sentence(it, "t") }).doesNotContainNull()
        assertThat(GoogleFlagged.disabledReason("account_disabled_generic")).isEqualTo("for another reason")
        assertThat(GoogleFlagged.disabledReason("suspicious_login")).isNull()
    }

    @Test
    fun `a suspended leaver Google disabled says when and why instead of a guess`() {
        val labels = AdminLogLabels(mapOf(a to "leaver@x.test"))
        val disabled = e("account_disabled_password_leak", a, at = Instant.parse("2026-09-03T10:00:00Z"))
        val input = LeaverInput(a, LeaverKind.SUSPENDED, emptyList(), null, null, null, null, googleDisabled = listOf(disabled))
        val step = LeaverChecklist.build(input, scan, labels, zone, LocalDate.of(2026, 11, 19)).steps.single { it.step == LeaverStep.SUSPENDED }
        assertThat(step.lines).containsExactly(
            "Suspended. The admin log since 23 May 2026 does not say when: it may be older. Google disabled this account on 3 September 2026 (after a password leak).",
        )
        assertThat(step.status).isEqualTo(com.licencereclaim.adminlog.StepStatus.NOT_SEEN)
        val other = LeaverInput(a, LeaverKind.SUSPENDED, emptyList(), null, null, null, null, googleDisabled = listOf(e("account_disabled_hijacked", b)))
        assertThat(LeaverChecklist.build(other, scan, labels, zone, LocalDate.of(2026, 11, 19)).steps.single { it.step == LeaverStep.SUSPENDED }.lines.single())
            .describedAs("another seat's event is not this account's").endsWith("or Google may have suspended it.")
    }
}
