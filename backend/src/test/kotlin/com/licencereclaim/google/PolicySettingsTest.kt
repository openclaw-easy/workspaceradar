package com.licencereclaim.google

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** Settings audit spec §1.1, §1.2, rulings 372, 377, 514: the ten types, their filters and the normalisations. */
class PolicySettingsTest {
    @Test
    fun `six checks read exactly the ten setting types of the spec`() {
        assertThat(PolicySettings.CHECKS.map { it.id }).containsExactly(*SettingCheckId.entries.toTypedArray())
        assertThat(PolicySettings.TYPES).containsExactly(
            "security.two_step_verification_enrollment", "security.two_step_verification_enforcement",
            "security.two_step_verification_enforcement_factor", "gmail.auto_forwarding", "gmail.imap_access", "gmail.pop_access",
            "api_controls.unconfigured_third_party_apps", "drive_and_docs.external_sharing",
            "workspace_marketplace.apps_access_options", "workspace_marketplace.apps_allowlist",
        )
        assertThat(PolicySettings.CHECKS).allSatisfy { assertThat(it.consoleUrl).isEqualTo("https://admin.google.com/") }
        assertThat(PolicySettings.type("gmail.imap_access")!!.defaults).describedAs("Google documents no IMAP default").isEmpty()
    }

    @Test
    fun `each filter is anchored to one type, with the settings prefix optional and the dots escaped`() {
        assertThat(PolicySettings.filterFor("gmail.auto_forwarding")).isEqualTo("""setting.type.matches('^(settings/)?gmail\\.auto_forwarding$')""")
        assertThat(PolicySettings.filterFor("security.two_step_verification_enforcement"))
            .isEqualTo("""setting.type.matches('^(settings/)?security\\.two_step_verification_enforcement$')""")
        assertThatThrownBy { PolicySettings.filterFor("gmail.user_email_uploads") }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `camelCase and snake_case name one field, and both org unit id spellings name one unit`() {
        assertThat(PolicySettings.snakeCase("enforcedFrom")).isEqualTo("enforced_from")
        assertThat(PolicySettings.snakeCase("allowedSignInFactorSet")).isEqualTo("allowed_sign_in_factor_set")
        assertThat(PolicySettings.snakeCase("enable_auto_forwarding")).isEqualTo("enable_auto_forwarding")
        assertThat(PolicySettings.normaliseOrgUnitId("orgUnits/03ph8a2z1")).isEqualTo("03ph8a2z1")
        assertThat(PolicySettings.normaliseOrgUnitId("id:03ph8a2z1")).isEqualTo("03ph8a2z1")
        assertThat(PolicySettings.normaliseOrgUnitId(" ")).isNull()
        assertThat(PolicySettings.stripPrefix("settings/gmail.imap_access")).isEqualTo("gmail.imap_access")
        assertThat(PolicySettings.orgUnitIdsIn("entity.org_units.exists(org_unit, org_unit.org_unit_id == orgUnitId('03ph8a2z1')) || orgUnitId(\"id:x\")"))
            .containsExactlyInAnyOrder("03ph8a2z1", "x")
    }

    @Test
    fun `a policy applies to a whole unit only with one unit, no group and no other condition`() {
        fun p(ou: String?, group: String? = null, query: String?) = SettingPolicy(null, "gmail.auto_forwarding", "ADMIN", ou, group, query, null, emptyMap())
        val ouOnly = "entity.org_units.exists(org_unit, org_unit.org_unit_id == orgUnitId('a'))"
        assertThat(PolicySettings.appliesToWholeUnit(p("a", query = ouOnly))).isTrue()
        assertThat(PolicySettings.appliesToWholeUnit(p("a", query = null))).isTrue()
        assertThat(PolicySettings.appliesToWholeUnit(p("a", group = "groups/g", query = ouOnly))).isFalse()
        assertThat(PolicySettings.appliesToWholeUnit(p("a", query = "$ouOnly && entity.licenses.exists(license, license in ['/product/Google-Apps/sku/1010020027'])"))).isFalse()
        assertThat(PolicySettings.appliesToWholeUnit(p("a", query = "$ouOnly && entity.groups.exists(group, group.group_id == groupId('g'))"))).isFalse()
        // Ruling 537: no `orgUnit` but a query of unit clauses alone names its units wholly, one clause as two.
        assertThat(PolicySettings.wholeUnits(p(null, query = ouOnly))).containsExactly("a")
        assertThat(PolicySettings.appliesToWholeUnit(p(null, query = null))).isFalse()
    }

    @Test
    fun `a policy naming several units by unit clauses alone is a whole-unit policy for each (Batch 1 review 2)`() {
        fun p(ou: String?, query: String?) = SettingPolicy(null, "drive_and_docs.external_sharing", "ADMIN", ou, null, query, null, emptyMap())
        fun clause(id: String) = "entity.org_units.exists(org_unit, org_unit.org_unit_id == orgUnitId('$id'))"
        val two = p(null, "${clause("a")} || ${clause("b")}")
        assertThat(PolicySettings.wholeUnits(two)).containsExactlyInAnyOrder("a", "b")
        assertThat(PolicySettings.appliesToWholeUnit(two)).isTrue()
        assertThat(PolicySettings.wholeUnits(p(null, "(${clause("a")}) || (${clause("b")})"))).containsExactlyInAnyOrder("a", "b")
        assertThat(PolicySettings.wholeUnits(p("a", clause("a")))).containsExactly("a")
        assertThat(PolicySettings.wholeUnits(p(null, "(${clause("a")} || ${clause("b")}) && entity.licenses.exists(l, l in ['x'])"))).isEmpty()
        assertThat(PolicySettings.wholeUnits(p(null, "${clause("a")} && ${clause("b")}"))).describedAs("both at once is no one unit's rule").isEmpty()
        assertThat(PolicySettings.wholeUnits(p(null, "!${clause("a")}"))).isEmpty()
        assertThat(PolicySettings.wholeUnits(p(null, null))).describedAs("a policy naming no unit stays an exception").isEmpty()
    }
}
