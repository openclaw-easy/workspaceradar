package com.licencereclaim.agent

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.dormancy.DormancyVerdict
import com.licencereclaim.google.PolicySettings
import com.licencereclaim.google.SettingCheckId
import com.licencereclaim.hygiene.SeatHygiene
import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.SecurityReadStatus
import com.licencereclaim.savings.PlanType
import com.licencereclaim.security.AssigneeKind
import com.licencereclaim.security.RoleAssignmentRow
import com.licencereclaim.security.SecurityFacts
import com.licencereclaim.security.SettingsAuditTest.Companion.facts
import com.licencereclaim.security.SettingsAuditTest.Companion.scan
import com.licencereclaim.security.SettingsAuditTest.Companion.seatLeaver
import com.licencereclaim.security.SettingsAuditTest.Companion.seatRoot
import com.licencereclaim.security.SettingsAuditTest.Companion.seatSales
import com.licencereclaim.security.SettingsAuditTest.Companion.seatSales2
import com.licencereclaim.security.SettingsAuditTest.Companion.v
import com.licencereclaim.security.Verdict
import com.licencereclaim.security.VerdictSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** Settings audit spec §1.5, §2 (rulings 380, 381, 383, 391, 393): the settings findings, their REVIEWs and their words. */
class SettingsFindingsTest {
    private val t0 = Instant.parse("2026-11-20T08:00:00Z")
    private val thisScan = UUID.randomUUID()

    private fun verdict(seat: UUID) = DormancyVerdict(seat, DormancyState.ACTIVE, t0, 1, 90, "accounts:last_login_time", Confidence.HIGH, false)
    private fun hygiene(seat: UUID, twoSv: Boolean?, admin: Boolean = false) =
        SeatHygiene(seat, true, twoSv, false, null, null, null, null, null, null, null, admin = admin, superAdmin = false)

    private fun inputs(security: SecurityFacts?, hygiene: List<SeatHygiene> = emptyList(), hygieneFetched: Boolean = hygiene.isNotEmpty()) = FindingInputs(
        currency = Currency.EUR, verdicts = listOf(seatRoot, seatSales, seatSales2, seatLeaver).map(::verdict), savingsLines = emptyList(), activePricedLines = emptyList(),
        neverUsedSeatSkus = emptyMap(), atRiskBeforeRenewalSeatIds = emptySet(), unusedAiAddons = emptyList(), hygiene = hygiene, hygieneFetched = hygieneFetched,
        forwardingBySeat = emptyMap(), sharedMailboxSeats = emptyList(), editionOversized = null, unassigned = null, currentSeatIds = emptySet(),
        previousSeatIds = null, releasedLicenceValueBySeat = emptyMap(), previousAdminSeatIds = null, previousForwardingSeatIds = null,
        unavailableKinds = emptySet(), security = security,
    )

    private fun settingsOnly(i: FindingInputs) = FindingProducers.produce(i).filter { it.kind in FindingKind.SETTINGS_KINDS }

    private fun finding(c: FindingCandidate, firstScan: UUID = thisScan) = Finding(
        UUID.randomUUID(), UUID.randomUUID(), c.kind, c.subjectType, c.subjectId, c.skuId, c.key, null, null, null, c.confidence,
        // As stored: JSON numbers read back as numbers, lists as lists.
        c.details, t0, t0, firstScan, thisScan, null, null, AdminState.OPEN, null, null,
    )

    private fun ctx(findings: List<Finding>, securityReads: Boolean = true, raised: Map<String, Set<UUID>> = emptyMap(), openKeys: Set<String> = emptySet()) = ProposalContext(
        findings, PlanType.FLEXIBLE, null, emptySet(), null, emptySet(), emptySet(), openKeys, emptySet(), emptySet(), emptySet(), emptySet(), emptyMap(),
        thisScan, LocalDate.of(2026, 11, 20), false, raisedReviews = raised, securityReads = securityReads,
    )

    private val riskyEverywhere = listOf(
        v(SettingCheckId.TWO_SV, "root", Verdict.RISKY, VerdictSource.DEFAULT),
        v(SettingCheckId.TWO_SV, "sales", Verdict.RISKY, base = Verdict.OK),
        v(SettingCheckId.TWO_SV, "leavers", Verdict.OK),
        v(SettingCheckId.AUTO_FORWARDING, "root", Verdict.RISKY),
        v(SettingCheckId.AUTO_FORWARDING, "sales", Verdict.OK),
        v(SettingCheckId.DRIVE_SHARING, "sales", Verdict.RISKY, VerdictSource.DEFAULT),
        v(SettingCheckId.MARKETPLACE, "leavers", Verdict.RISKY, VerdictSource.DEFAULT),
        v(SettingCheckId.MARKETPLACE, "empty", Verdict.RISKY, VerdictSource.DEFAULT),
        v(SettingCheckId.THIRD_PARTY_APPS, "root", Verdict.UNKNOWN, VerdictSource.NONE),
        v(SettingCheckId.MAIL_APPS, "leavers", Verdict.OK, facts = mapOf("imap" to "ON", "imap_source" to "POLICY", "pop" to "OFF", "pop_source" to "POLICY")),
    )
    private val groupRole = RoleAssignmentRow("a2", "User Management Admin", false, true, AssigneeKind.GROUP, null, "sales", false, null)
    private val superRole = RoleAssignmentRow("a1", "Super Admin", true, true, AssigneeKind.SEAT, seatRoot, null, false, null)

    @Test
    fun `each settings kind is one domain finding with no figure, naming the risky units that hold someone`() {
        val found = settingsOnly(inputs(facts(riskyEverywhere, roles = listOf(groupRole, superRole)), listOf(hygiene(seatRoot, false), hygiene(seatSales, false))))
        assertThat(found.map { it.kind }).containsExactlyInAnyOrder(
            FindingKind.SETTING_2SV_NOT_ENFORCED, FindingKind.SETTING_FORWARDING_OUTSIDE, FindingKind.SETTING_DRIVE_PUBLIC_LINKS,
            FindingKind.SETTING_MARKETPLACE_ANY_APP, FindingKind.SETTING_MAIL_APPS_UNUSED, FindingKind.ADMIN_ROLE_VIA_GROUP,
        )
        assertThat(found).allSatisfy {
            assertThat(it.subjectType).isEqualTo(SubjectType.DOMAIN)
            assertThat(it.monthlyMinor).isNull()
            assertThat(it.key).isEqualTo(FindingKey.of(it.kind, null, null))
        }
        val twoSv = found.single { it.kind == FindingKind.SETTING_2SV_NOT_ENFORCED }.details
        assertThat(twoSv["orgUnits"]).isEqualTo(listOf(mapOf("path" to "/", "activeUsers" to 1, "viaException" to false), mapOf("path" to "/Sales", "activeUsers" to 2, "viaException" to true)))
        assertThat(twoSv).containsEntry("people", 1).containsEntry("notEnrolled", 1).containsEntry("moreUnits", 0)
        val market = found.single { it.kind == FindingKind.SETTING_MARKETPLACE_ANY_APP }.details
        assertThat(market["orgUnits"]).describedAs("an empty unit harms nobody").isEqualTo(listOf(mapOf("path" to "/Leavers", "activeUsers" to 1, "viaException" to false)))
        assertThat(found.single { it.kind == FindingKind.SETTING_MAIL_APPS_UNUSED }.details)
            .containsEntry("days", 90).containsEntry("orgUnits", listOf(mapOf("path" to "/Leavers", "activeUsers" to 1, "viaException" to false, "protocols" to listOf("IMAP"))))
        assertThat(found.single { it.kind == FindingKind.ADMIN_ROLE_VIA_GROUP }.details).containsEntry("assignments", 1).containsEntry("groups", 1).containsEntry("roleNames", listOf("User Management Admin"))
    }

    @Test
    fun `nothing is found with the reads off, unread, unknown or only empty units, and a role held by a seat is no group finding`() {
        assertThat(settingsOnly(inputs(null))).isEmpty()
        val unread = scan(emptySet(), roles = SecurityReadStatus.FAILED)
        assertThat(settingsOnly(inputs(facts(riskyEverywhere, unread, listOf(groupRole))))).isEmpty()
        val unknown = listOf(v(SettingCheckId.AUTO_FORWARDING, "root", Verdict.UNKNOWN, VerdictSource.NONE), v(SettingCheckId.DRIVE_SHARING, "empty", Verdict.RISKY))
        assertThat(settingsOnly(inputs(facts(unknown, roles = listOf(superRole))))).isEmpty()
        val mailNoKeys = facts(riskyEverywhere, mailKeysRead = false)
        assertThat(settingsOnly(inputs(mailNoKeys)).map { it.kind }).doesNotContain(FindingKind.SETTING_MAIL_APPS_UNUSED)
    }

    @Test
    fun `units past twenty are counted, and the 2-step sentence names the report only when it was read`() {
        val many = (1..25).map { com.licencereclaim.google.OrgUnit("u$it", "/U%02d".format(it), "root") }
        val seats = many.associate { UUID.randomUUID() to it.path }
        val s = SecurityFacts(
            com.licencereclaim.persistence.SecurityReadView(scan(), many, many.map { v(SettingCheckId.TWO_SV, it.id, Verdict.RISKY) }, emptyList()),
            seats, seats.keys, true, emptyMap(), 90,
        )
        val f = settingsOnly(inputs(s)).single()
        assertThat(f.details["orgUnits"] as List<*>).hasSize(20)
        assertThat(f.details).containsEntry("moreUnits", 5).containsEntry("people", 25).doesNotContainKey("notEnrolled")
        val text = ProposalText.settings(finding(f))!!
        assertThat(text).isEqualTo(
            "2-step verification is not enforced for 25 people in /U01, /U02, /U03 and 22 more. Enforcing it makes every account there use a second step to sign in.",
        )
    }

    @Test
    fun `settings reads that could not see a kind keep its finding open`() {
        assertThat(FindingInputsLoader.settingsUnavailable(null)).isEqualTo(FindingKind.SETTINGS_KINDS)
        assertThat(FindingInputsLoader.settingsUnavailable(facts(emptyList()))).isEmpty()
        val partial = facts(emptyList(), scan(PolicySettings.TYPES.toSet() - PolicySettings.MARKETPLACE_ALLOWLIST, roles = SecurityReadStatus.PERMISSION_DENIED), mailKeysRead = false)
        assertThat(FindingInputsLoader.settingsUnavailable(partial))
            .containsExactlyInAnyOrder(FindingKind.SETTING_MARKETPLACE_ANY_APP, FindingKind.SETTING_MAIL_APPS_UNUSED, FindingKind.ADMIN_ROLE_VIA_GROUP)
        assertThat(FindingInputsLoader.settingsUnavailable(facts(emptyList(), scan(orgUnits = SecurityReadStatus.NOT_GRANTED))))
            .containsExactlyInAnyOrder(*FindingKind.SETTING_CHECKS.keys.toTypedArray())
    }

    @Test
    fun `each finding is one review with no figure, the spec's words and a console link`() {
        val found = settingsOnly(inputs(facts(riskyEverywhere, roles = listOf(groupRole)), listOf(hygiene(seatRoot, false)))).map { finding(it) }
        val reviews = ProposalRules.propose(ctx(found)).associateBy { it.about }
        assertThat(reviews.keys).containsExactlyInAnyOrderElementsOf(found.map { it.kind })
        assertThat(reviews.values).allSatisfy {
            assertThat(it.kind).isEqualTo(ProposalKind.REVIEW)
            assertThat(it.subjectType).isEqualTo(SubjectType.DOMAIN)
            assertThat(it.monthlyMinor).isNull()
            assertThat(it.provenance).isNull()
            assertThat(it.realisable).isEqualTo(Realisable.NONE)
        }
        val console = "https://admin.google.com/"
        assertThat(reviews.getValue(FindingKind.SETTING_2SV_NOT_ENFORCED).let { it.explanation to it.reviewUrl }).isEqualTo(
            "2-step verification is not enforced for 1 person in the top-level organisational unit and /Sales (for some people there, through a group or licence rule). " +
                "1 of them have not turned it on (Google's account report). Enforcing it makes every account there use a second step to sign in." to console,
        )
        assertThat(reviews.getValue(FindingKind.SETTING_FORWARDING_OUTSIDE).explanation).isEqualTo(
            "People in the top-level organisational unit can forward their mail automatically to any address outside your domain. " +
                "Limiting forwarding to your own domain keeps a leaver's or a hijacked account's mail from flowing out unseen.",
        )
        assertThat(reviews.getValue(FindingKind.SETTING_MAIL_APPS_UNUSED).explanation).isEqualTo(
            "IMAP is on in /Leavers, but nobody there used a mail app with it in the last 90 days. Turning it off removes a way to reach those mailboxes that nobody uses.",
        )
        assertThat(reviews.getValue(FindingKind.SETTING_DRIVE_PUBLIC_LINKS).explanation).isEqualTo(
            "Files in /Sales can be shared with anyone who has the link, including people outside your domain. If that is not intended, limit sharing in the Admin console.",
        )
        assertThat(reviews.getValue(FindingKind.SETTING_MARKETPLACE_ANY_APP).explanation).isEqualTo(
            "People in /Leavers can install any Google Workspace Marketplace app. Allowing only the apps you list keeps unknown apps from reaching your domain's data.",
        )
        assertThat(reviews.getValue(FindingKind.ADMIN_ROLE_VIA_GROUP).let { it.explanation to it.reviewUrl }).isEqualTo(
            "1 group holds admin roles (User Management Admin). Anyone added to that group becomes an admin without an admin role appearing on their account. " +
                "Open the role in the Admin console to see which group." to ProposalRules.CONSOLE_ROLES,
        )
        assertThat(PolicySettings.CHECKS.map { it.consoleUrl }).describedAs("ruling 387: no deep link was confirmed live").containsOnly(console)
    }

    @Test
    fun `a review is raised once per finding, never with the reads off, and an ignored or snoozed kind gets none`() {
        val f = settingsOnly(inputs(facts(riskyEverywhere))).map { finding(it) }.first { it.kind == FindingKind.SETTING_DRIVE_PUBLIC_LINKS }
        val key = ProposalKey.of(ProposalKind.REVIEW, null, null, FindingKind.SETTING_DRIVE_PUBLIC_LINKS)
        assertThat(ProposalRules.propose(ctx(listOf(f))).map { it.key }).containsExactly(key)
        assertThat(ProposalRules.propose(ctx(listOf(f), raised = mapOf(key to setOf(f.id))))).describedAs("done or expired on this finding").isEmpty()
        assertThat(ProposalRules.propose(ctx(listOf(f), raised = mapOf(key to setOf(UUID.randomUUID()))))).describedAs("a new finding").hasSize(1)
        assertThat(ProposalRules.propose(ctx(listOf(f), openKeys = setOf(key)))).isEmpty()
        assertThat(ProposalRules.propose(ctx(listOf(f), securityReads = false))).isEmpty()
        assertThat(ProposalRules.propose(ctx(listOf(f.copy(adminState = AdminState.SNOOZED))))).isEmpty()
        assertThat(ProposalRules.propose(ctx(listOf(f)).copy(ignoredKinds = setOf(FindingKind.SETTING_DRIVE_PUBLIC_LINKS)))).isEmpty()
    }

    @Test
    fun `groups are counted exactly within the scan, two roles of one group as one (ruling 540)`() {
        fun g(id: String, role: String, ordinal: Int?) = RoleAssignmentRow(id, role, false, true, AssigneeKind.GROUP, null, null, false, null, ordinal)
        val roles = listOf(g("a1", "Groups Admin", 1), g("a2", "User Management Admin", 1), g("a3", "Help Desk Admin", 2), g("a4", "Help Desk Admin", null))
        val f = settingsOnly(inputs(facts(emptyList(), roles = roles))).single { it.kind == FindingKind.ADMIN_ROLE_VIA_GROUP }
        assertThat(f.details).containsEntry("groups", 3).containsEntry("assignments", 4)
        assertThat(ProposalText.settings(finding(f))).startsWith("3 groups hold admin roles (Groups Admin, Help Desk Admin, User Management Admin).")
    }

    @Test
    fun `the unit list reads naturally and counts what it does not name`() {
        fun u(p: String, ex: Boolean = false) = ProposalText.Unit(p, 1, ex)
        assertThat(ProposalText.ous(listOf(u("/A")))).isEqualTo("/A")
        assertThat(ProposalText.ous(listOf(u("/A"), u("/B", true)))).isEqualTo("/A and /B (for some people there, through a group or licence rule)")
        assertThat(ProposalText.ous(listOf(u("/A"), u("/B"), u("/C")))).isEqualTo("/A, /B and /C")
        assertThat(ProposalText.ous(listOf(u("/A"), u("/B"), u("/C"), u("/D")))).isEqualTo("/A, /B, /C and 1 more")
        assertThat(ProposalText.ous(listOf(u("/A")), more = 2)).isEqualTo("/A and 2 more")
        assertThat(ProposalText.settings2Sv(0, null, "/A (for some people there, through a group or licence rule)"))
            .isEqualTo("2-step verification is not enforced for some people in /A (for some people there, through a group or licence rule). Enforcing it makes every account there use a second step to sign in.")
        assertThat(ProposalText.settings2Sv(3, 0, "/A")).doesNotContain("of them")
        assertThat(ProposalText.settingsMailApps(mapOf("IMAP" to "/A", "POP" to "/B"), 30, more = 1)).isEqualTo(
            "IMAP is on in /A, but nobody there used a mail app with it in the last 30 days. POP is on in /B, but nobody there used a mail app with it in the last 30 days. " +
                "The same holds in 1 more unit. Turning each off removes a way to reach those mailboxes that nobody uses.",
        )
        assertThat(ProposalText.adminRoleViaGroup(2, listOf("Groups Admin", "User Management Admin"))).isEqualTo(
            "2 groups hold admin roles (Groups Admin, User Management Admin). Anyone added to those groups becomes an admin without an admin role " +
                "appearing on their account. Open the role in the Admin console to see which group.",
        )
    }

    @Test
    fun `an admin role finding names its roles when read, and only an admin the Directory flags gets one (ruling 391)`() {
        val helpDesk = RoleAssignmentRow("a5", "Help Desk Admin", false, true, AssigneeKind.SEAT, seatSales, "sales", false, null)
        val i = inputs(facts(emptyList(), roles = listOf(superRole, helpDesk)), listOf(hygiene(seatRoot, true, admin = true), hygiene(seatSales, true, admin = false)))
        val admins = FindingProducers.produce(i).filter { it.kind == FindingKind.ADMIN_ROLE }
        assertThat(admins.map { it.subjectId }).containsExactly(seatRoot)
        assertThat(admins.single().details).containsEntry("roleNames", listOf("Super Admin"))
        val unread = inputs(facts(emptyList(), scan(roles = SecurityReadStatus.FAILED), listOf(superRole)), listOf(hygiene(seatRoot, true, admin = true)))
        assertThat(FindingProducers.produce(unread).single { it.kind == FindingKind.ADMIN_ROLE }.details).doesNotContainKey("roleNames")
        assertThat(ProposalText.newAdmin(null, listOf("Super Admin"))).isEqualTo("This account was given an admin role since the last scan. Its admin role: Super Admin. Check that it is intended.")
        assertThat(ProposalText.newAdmin(null)).isEqualTo("This account was given an admin role since the last scan. Check that it is intended.")
        assertThat(ProposalText.newAdmin(LocalDate.of(2026, 11, 2), listOf("A", "B"))).isEqualTo(
            "This account was given an admin role on 2 November 2026 (Google's admin log). Its admin roles: A; B. Check that it is intended.",
        )
    }
}
