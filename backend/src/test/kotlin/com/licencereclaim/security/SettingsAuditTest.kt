package com.licencereclaim.security

import com.licencereclaim.google.OrgUnit
import com.licencereclaim.google.PolicySettings
import com.licencereclaim.google.SettingCheckId
import com.licencereclaim.persistence.SecurityReadScanRecord
import com.licencereclaim.persistence.SecurityReadStatus
import com.licencereclaim.persistence.SecurityReadView
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** Settings audit spec §1.5, §2, rulings 380, 381, 383: what a finding and Security count, from one scan's stored reads. */
class SettingsAuditTest {
    companion object {
        val units = listOf(OrgUnit("root", "/", null), OrgUnit("sales", "/Sales", "root"), OrgUnit("leavers", "/Leavers", "root"), OrgUnit("empty", "/Empty", "root"))
        val seatRoot = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val seatSales = UUID.fromString("00000000-0000-0000-0000-000000000002")
        val seatSales2 = UUID.fromString("00000000-0000-0000-0000-000000000003")
        val seatLeaver = UUID.fromString("00000000-0000-0000-0000-000000000004")
        val suspendedInEmpty = UUID.fromString("00000000-0000-0000-0000-000000000005")
        val paths = mapOf(seatRoot to "/", seatSales to "/Sales", seatSales2 to "/Sales", seatLeaver to "/Leavers", suspendedInEmpty to "/Empty")

        fun scan(read: Set<String> = PolicySettings.TYPES.toSet(), orgUnits: SecurityReadStatus = SecurityReadStatus.READ, roles: SecurityReadStatus = SecurityReadStatus.READ) =
            SecurityReadScanRecord(orgUnits, if (read.size == 10) SecurityReadStatus.READ else SecurityReadStatus.PARTIAL, roles, read, PolicySettings.TYPES.toSet() - read, emptySet(), Instant.parse("2026-11-20T08:05:00Z"))

        fun v(check: SettingCheckId, unit: String, verdict: Verdict, source: VerdictSource = VerdictSource.POLICY, base: Verdict = verdict, facts: Map<String, Any> = emptyMap()) =
            OuVerdict(check, unit, verdict, source, facts + ("base_verdict" to base.name), 0, 0, if (verdict == Verdict.UNKNOWN) "NO_DEFAULT" else null)

        fun facts(
            verdicts: List<OuVerdict>, scan: SecurityReadScanRecord = scan(), roles: List<RoleAssignmentRow> = emptyList(),
            mailKeysRead: Boolean = true, use: Map<String, Set<UUID>> = emptyMap(),
        ) = SecurityFacts(SecurityReadView(scan, units, verdicts, roles), paths, setOf(seatRoot, seatSales, seatSales2, seatLeaver), mailKeysRead, use, 90)
    }

    @Test
    fun `a risky unit counts only with an active seat, unknown and fine never, units risky by their own value first`() {
        val f = facts(
            listOf(
                v(SettingCheckId.AUTO_FORWARDING, "root", Verdict.RISKY, base = Verdict.OK),
                v(SettingCheckId.AUTO_FORWARDING, "sales", Verdict.RISKY),
                v(SettingCheckId.AUTO_FORWARDING, "leavers", Verdict.UNKNOWN),
                v(SettingCheckId.AUTO_FORWARDING, "empty", Verdict.RISKY),
            ),
        )
        val risky = SettingsAudit.riskyUnits(f, SettingCheckId.AUTO_FORWARDING)
        assertThat(risky.map { Triple(it.path, it.activeUsers, it.viaException) }).containsExactly(Triple("/Sales", 2, false), Triple("/", 1, true))
        assertThat(risky.first().seats).containsExactlyInAnyOrder(seatSales, seatSales2)
    }

    @Test
    fun `evidence never reads as an exception`() {
        assertThat(SettingsAudit.viaException(v(SettingCheckId.AUTO_FORWARDING, "root", Verdict.RISKY, VerdictSource.EVIDENCE, base = Verdict.OK))).isFalse()
        assertThat(SettingsAudit.viaException(v(SettingCheckId.AUTO_FORWARDING, "root", Verdict.RISKY, VerdictSource.POLICY, base = Verdict.UNKNOWN))).isTrue()
        assertThat(SettingsAudit.viaException(v(SettingCheckId.AUTO_FORWARDING, "root", Verdict.OK))).isFalse()
    }

    @Test
    fun `a check not fully read, or read without the org units, counts nothing`() {
        val risky = listOf(v(SettingCheckId.TWO_SV, "root", Verdict.RISKY))
        val noFactor = PolicySettings.TYPES.toSet() - PolicySettings.TWO_SV_FACTOR
        assertThat(SettingsAudit.fullyRead(scan(noFactor), SettingCheckId.TWO_SV)).isFalse()
        assertThat(SettingsAudit.fullyRead(scan(noFactor), SettingCheckId.DRIVE_SHARING)).isTrue()
        assertThat(SettingsAudit.riskyUnits(facts(risky, scan(noFactor)), SettingCheckId.TWO_SV)).isEmpty()
        assertThat(SettingsAudit.fullyRead(scan(orgUnits = SecurityReadStatus.FAILED), SettingCheckId.TWO_SV)).isFalse()
        assertThat(SettingsAudit.riskyUnits(facts(risky, scan(orgUnits = SecurityReadStatus.FAILED)), SettingCheckId.TWO_SV)).isEmpty()
    }

    @Test
    fun `mail apps unused needs an explicit policy, the keys read and nobody in the unit using it`() {
        val on = mapOf("imap" to "ON", "imap_source" to "POLICY", "pop" to "ON", "pop_source" to "POLICY")
        val verdicts = listOf(
            v(SettingCheckId.MAIL_APPS, "leavers", Verdict.OK, facts = on),
            v(SettingCheckId.MAIL_APPS, "root", Verdict.OK, facts = on),
            v(SettingCheckId.MAIL_APPS, "sales", Verdict.OK, VerdictSource.EVIDENCE, facts = mapOf("imap" to "ON", "imap_source" to "EVIDENCE", "pop" to "OFF", "pop_source" to "POLICY")),
            v(SettingCheckId.MAIL_APPS, "empty", Verdict.OK, facts = on),
        )
        val use = mapOf("imap" to setOf(seatRoot))
        val found = SettingsAudit.unusedMailApps(facts(verdicts, use = use)).map { it.first.path to it.second }
        assertThat(found).describedAs("IMAP used at the root; EVIDENCE is no policy; an empty unit harms nobody")
            .containsExactly("/" to listOf("POP"), "/Leavers" to listOf("IMAP", "POP"))
        assertThat(SettingsAudit.unusedMailApps(facts(verdicts, mailKeysRead = false, use = use))).describedAs("keys unread: nobody's use is known").isEmpty()
        assertThat(SettingsAudit.unusedMailApps(facts(verdicts, scan(PolicySettings.TYPES.toSet() - PolicySettings.POP), use = use))).isEmpty()
        val unknownPop = listOf(v(SettingCheckId.MAIL_APPS, "leavers", Verdict.UNKNOWN, VerdictSource.NONE, facts = mapOf("imap" to "ON", "imap_source" to "POLICY")))
        assertThat(SettingsAudit.unusedMailApps(facts(unknownPop)).map { it.first.path to it.second })
            .describedAs("an explicit IMAP policy is known even when POP is not").containsExactly("/Leavers" to listOf("IMAP"))
    }

    @Test
    fun `role descriptions name the unit, the condition and the end, never a group or an unknown account`() {
        val zone = ZoneId.of("Europe/Berlin")
        val help = RoleAssignmentRow("a1", "Help Desk Admin", false, true, AssigneeKind.SEAT, seatSales, "sales", true, Instant.parse("2026-12-04T10:00:00Z"))
        val superRow = RoleAssignmentRow("a2", "Super Admin", true, true, AssigneeKind.SEAT, seatSales, null, false, null)
        val lost = help.copy(assignmentId = "a3", scopeOrgUnitId = RoleMatcher.UNKNOWN_UNIT, conditional = false, expiresAt = null)
        val group = RoleAssignmentRow("a4", "User Management Admin", false, true, AssigneeKind.GROUP, null, null, false, null)
        val pathByUnit = mapOf("sales" to "/Sales")
        assertThat(RoleText.describe(help, pathByUnit, zone)).isEqualTo("Help Desk Admin for /Sales, with a condition, until 4 December 2026")
        assertThat(RoleText.describe(lost, pathByUnit, zone)).isEqualTo("Help Desk Admin for an organisational unit")
        assertThat(RoleText.describe(superRow, pathByUnit, zone)).isEqualTo("Super Admin")
        assertThat(RoleText.bySeat(listOf(help, group, superRow, lost), pathByUnit, zone)[seatSales])
            .containsExactly("Super Admin", "Help Desk Admin for /Sales, with a condition, until 4 December 2026", "Help Desk Admin for an organisational unit")
        assertThat(RoleText.bySeat(listOf(group), pathByUnit, zone)).isEmpty()
        assertThat(RoleText.groupAssignments(listOf(help, group))).containsExactly(group)
    }
}
