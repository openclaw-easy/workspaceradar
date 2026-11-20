package com.licencereclaim.security

import com.licencereclaim.google.OrgUnit
import com.licencereclaim.google.PolicySettings
import com.licencereclaim.google.SettingCheckId
import com.licencereclaim.google.SettingPolicy
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant

/** Settings audit spec §1.3, §1.4, rulings 374-386 and 514: the effective value per org unit, the worst verdict winning. */
class SettingsReducerTest {
    private val scanStart = Instant.parse("2026-11-20T08:00:00Z")
    private val tree = OrgUnitTree(
        listOf(
            OrgUnit("root", "/", null),
            OrgUnit("sales", "/Sales", "root"),
            OrgUnit("eu", "/Sales/EU", "sales"),
            OrgUnit("leavers", "/Leavers", "root"),
        ),
    )

    private fun policy(type: String, ou: String?, value: Map<String, Any?>, sort: String? = "101", group: String? = null, query: String? = ou?.let { "entity.org_units.exists(org_unit, org_unit.org_unit_id == orgUnitId('$it'))" }) =
        SettingPolicy("policies/${type.hashCode()}-$ou-$sort", type, "ADMIN", ou, group, query, sort?.let(::BigDecimal), value)

    private fun verdicts(check: SettingCheckId, policies: List<SettingPolicy>, evidence: SettingsEvidence = SettingsEvidence(), education: Boolean = false) =
        SettingsReducer.verdicts(PolicySettings.check(check), policies, tree, evidence, scanStart, education).associateBy { it.orgUnitId }

    @Test
    fun `with no policy, a documented default decides and an undocumented one is unknown`() {
        val twoSv = verdicts(SettingCheckId.TWO_SV, emptyList())
        assertThat(twoSv.keys).containsExactlyInAnyOrder("root", "sales", "eu", "leavers")
        assertThat(twoSv.values).allSatisfy { assertThat(it.verdict to it.source).isEqualTo(Verdict.RISKY to VerdictSource.DEFAULT) }
        assertThat(twoSv["root"]!!.facts).containsEntry("enforced", false).containsEntry("allow_enrollment", true).containsEntry("allowed_sign_in_factor_set", "ALL")

        val drive = verdicts(SettingCheckId.DRIVE_SHARING, emptyList())
        assertThat(drive["eu"]!!.verdict to drive["eu"]!!.source).isEqualTo(Verdict.RISKY to VerdictSource.DEFAULT)

        val forwarding = verdicts(SettingCheckId.AUTO_FORWARDING, emptyList())
        assertThat(forwarding["root"]!!.verdict).describedAs("the destination has no documented default").isEqualTo(Verdict.UNKNOWN)
        assertThat(forwarding["root"]!!.source).isEqualTo(VerdictSource.NONE)
        assertThat(forwarding["root"]!!.unknownReason).isEqualTo("NO_DEFAULT")

        val mail = verdicts(SettingCheckId.MAIL_APPS, emptyList())
        assertThat(mail.values).allSatisfy { assertThat(it.verdict).isEqualTo(Verdict.UNKNOWN) }

        val market = verdicts(SettingCheckId.MARKETPLACE, emptyList())
        assertThat(market["root"]!!.verdict to market["root"]!!.source).isEqualTo(Verdict.RISKY to VerdictSource.DEFAULT)
        assertThat(market["root"]!!.facts).containsEntry("access_level", "ALLOW_ALL").containsEntry("allowlisted_apps", 0)
    }

    @Test
    fun `a root policy applies below it, and a child's own policy with a greater sort order overrides it`() {
        val policies = listOf(
            policy(PolicySettings.AUTO_FORWARDING, "root", mapOf("enable_auto_forwarding" to true, "allowed_forwarding_destination" to "ANY_ADDRESS"), "101"),
            policy(PolicySettings.AUTO_FORWARDING, "sales", mapOf("allowed_forwarding_destination" to "INTERNAL_ADDRESSES"), "201.00045"),
        )
        val v = verdicts(SettingCheckId.AUTO_FORWARDING, policies)
        assertThat(v["root"]!!.verdict to v["root"]!!.source).isEqualTo(Verdict.RISKY to VerdictSource.POLICY)
        assertThat(v["leavers"]!!.verdict).describedAs("inherits the root").isEqualTo(Verdict.RISKY)
        assertThat(v["sales"]!!.verdict to v["sales"]!!.source).isEqualTo(Verdict.OK to VerdictSource.POLICY)
        assertThat(v["eu"]!!.verdict).describedAs("inherits /Sales, field by field: enable from the root, the destination from /Sales").isEqualTo(Verdict.OK)
        assertThat(v["sales"]!!.facts).containsEntry("enable_auto_forwarding", true).containsEntry("allowed_forwarding_destination", "INTERNAL_ADDRESSES")
    }

    @Test
    fun `the greatest sort order wins, wherever the policy sits, and an order Radar cannot read leaves the field unknown`() {
        val lowerChild = listOf(
            policy(PolicySettings.AUTO_FORWARDING, "root", mapOf("enable_auto_forwarding" to true, "allowed_forwarding_destination" to "ANY_ADDRESS"), "300"),
            policy(PolicySettings.AUTO_FORWARDING, "sales", mapOf("allowed_forwarding_destination" to "INTERNAL_ADDRESSES"), "200"),
        )
        assertThat(verdicts(SettingCheckId.AUTO_FORWARDING, lowerChild)["sales"]!!.verdict).isEqualTo(Verdict.RISKY)

        val unordered = listOf(
            policy(PolicySettings.AUTO_FORWARDING, "root", mapOf("enable_auto_forwarding" to true, "allowed_forwarding_destination" to "INTERNAL_ADDRESSES"), null),
            policy(PolicySettings.AUTO_FORWARDING, "sales", mapOf("allowed_forwarding_destination" to "INTERNAL_ADDRESSES"), "200"),
        )
        val v = verdicts(SettingCheckId.AUTO_FORWARDING, unordered)
        assertThat(v["root"]!!.verdict).describedAs("one policy: its order does not matter").isEqualTo(Verdict.OK)
        assertThat(v["sales"]!!.verdict).isEqualTo(Verdict.UNKNOWN)
        assertThat(v["sales"]!!.unknownReason).isEqualTo("ORDER_UNKNOWN")
    }

    @Test
    fun `a group rule can make a unit risky for some people, and never makes a risky unit fine`() {
        val offWithGroup = listOf(
            policy(PolicySettings.AUTO_FORWARDING, "root", mapOf("enable_auto_forwarding" to false), "101"),
            policy(PolicySettings.AUTO_FORWARDING, "root", mapOf("enable_auto_forwarding" to true, "allowed_forwarding_destination" to "ANY_ADDRESS"), "500", group = "groups/abc"),
        )
        val v = verdicts(SettingCheckId.AUTO_FORWARDING, offWithGroup)
        assertThat(v["root"]!!.verdict).isEqualTo(Verdict.RISKY)
        assertThat(v["root"]!!.exceptions to v["root"]!!.riskyExceptions).isEqualTo(1 to 1)
        assertThat(v["root"]!!.facts).containsEntry("base_verdict", "OK").containsEntry("enable_auto_forwarding", false)
        assertThat(v["eu"]!!.verdict).describedAs("the group rule sits on the root: it reaches every unit").isEqualTo(Verdict.RISKY)

        val riskyWithSafeGroup = listOf(
            policy(PolicySettings.AUTO_FORWARDING, "root", mapOf("enable_auto_forwarding" to true, "allowed_forwarding_destination" to "ANY_ADDRESS"), "101"),
            policy(PolicySettings.AUTO_FORWARDING, "root", mapOf("enable_auto_forwarding" to false), "500", group = "groups/abc"),
        )
        val w = verdicts(SettingCheckId.AUTO_FORWARDING, riskyWithSafeGroup)
        assertThat(w["root"]!!.verdict).isEqualTo(Verdict.RISKY)
        assertThat(w["root"]!!.exceptions to w["root"]!!.riskyExceptions).isEqualTo(1 to 0)
        assertThat(w["root"]!!.facts).containsEntry("base_verdict", "RISKY")
    }

    @Test
    fun `a licence clause in the query is an exception, as a group is (ruling 514)`() {
        val licensed = "entity.org_units.exists(org_unit, org_unit.org_unit_id == orgUnitId('sales')) && entity.licenses.exists(license, license in ['/product/Google-Apps/sku/1010020027'])"
        val policies = listOf(
            policy(PolicySettings.DRIVE_SHARING, "root", mapOf("external_sharing_mode" to "DISALLOWED"), "101"),
            policy(PolicySettings.DRIVE_SHARING, "sales", mapOf("external_sharing_mode" to "ALLOWED", "allow_publishing_files" to true), "201", query = licensed),
        )
        val v = verdicts(SettingCheckId.DRIVE_SHARING, policies)
        assertThat(v["root"]!!.verdict).isEqualTo(Verdict.OK)
        assertThat(v["leavers"]!!.verdict).isEqualTo(Verdict.OK)
        assertThat(v["sales"]!!.verdict).isEqualTo(Verdict.RISKY)
        assertThat(v["sales"]!!.facts).containsEntry("base_verdict", "OK").containsEntry("external_sharing_mode", "DISALLOWED")
        assertThat(v["eu"]!!.riskyExceptions).isEqualTo(1)

        val safeLicence = listOf(
            policy(PolicySettings.DRIVE_SHARING, "root", mapOf("external_sharing_mode" to "ALLOWED", "allow_publishing_files" to true), "101"),
            policy(PolicySettings.DRIVE_SHARING, "sales", mapOf("external_sharing_mode" to "DISALLOWED"), "201", query = licensed),
        )
        assertThat(verdicts(SettingCheckId.DRIVE_SHARING, safeLicence)["sales"]!!.verdict).describedAs("never fine through a partial rule").isEqualTo(Verdict.RISKY)
    }

    @Test
    fun `a policy naming no unit is laid over every unit as an exception, and one naming a unit Radar does not know is ignored`() {
        val policies = listOf(
            policy(PolicySettings.MARKETPLACE_ACCESS, "root", mapOf("access_level" to "ALLOW_LISTED_APPS"), "101"),
            policy(PolicySettings.MARKETPLACE_ACCESS, null, mapOf("access_level" to "ALLOW_ALL"), "300", query = null),
            policy(PolicySettings.MARKETPLACE_ACCESS, "elsewhere", mapOf("access_level" to "ALLOW_ALL"), "400"),
        )
        val v = verdicts(SettingCheckId.MARKETPLACE, policies)
        assertThat(v.values).allSatisfy {
            assertThat(it.verdict).isEqualTo(Verdict.RISKY)
            assertThat(it.exceptions).isEqualTo(1)
        }
        val onlyUnknownUnit = verdicts(SettingCheckId.MARKETPLACE, listOf(policies[0], policies[2]))
        assertThat(onlyUnknownUnit.values).allSatisfy { assertThat(it.verdict).isEqualTo(Verdict.OK) }
    }

    @Test
    fun `one policy on two units by unit clauses is each unit's own value, not an exception (Batch 1 review 2)`() {
        fun clause(id: String) = "entity.org_units.exists(org_unit, org_unit.org_unit_id == orgUnitId('$id'))"
        val closed = policy(PolicySettings.DRIVE_SHARING, null, mapOf("external_sharing_mode" to "DISALLOWED"), "201", query = "${clause("sales")} || ${clause("leavers")}")
        val v = verdicts(SettingCheckId.DRIVE_SHARING, listOf(closed))
        assertThat(v["sales"]!!.verdict to v["sales"]!!.exceptions).isEqualTo(Verdict.OK to 0)
        assertThat(v["eu"]!!.verdict).describedAs("below a named unit").isEqualTo(Verdict.OK)
        assertThat(v["leavers"]!!.verdict).isEqualTo(Verdict.OK)
        assertThat(v["root"]!!.verdict to v["root"]!!.source).describedAs("not named: Google's default").isEqualTo(Verdict.RISKY to VerdictSource.DEFAULT)
    }

    @Test
    fun `2-step verification is enforced only from a date already past, and never with enrollment disallowed`() {
        fun twoSv(enforcedFrom: Any?, allowEnrollment: Boolean = true) = verdicts(
            SettingCheckId.TWO_SV,
            listOf(
                policy(PolicySettings.TWO_SV_ENFORCEMENT, "root", mapOf("enforced_from" to enforcedFrom)),
                policy(PolicySettings.TWO_SV_ENROLLMENT, "root", mapOf("allow_enrollment" to allowEnrollment)),
                policy(PolicySettings.TWO_SV_FACTOR, "root", mapOf("allowed_sign_in_factor_set" to "PASSKEY_ONLY")),
            ),
        )["root"]!!
        val past = twoSv("2026-01-01T00:00:00Z")
        assertThat(past.verdict to past.source).isEqualTo(Verdict.OK to VerdictSource.POLICY)
        assertThat(past.facts).containsEntry("enforced", true).containsEntry("enforced_from", "2026-01-01").containsEntry("allowed_sign_in_factor_set", "PASSKEY_ONLY")
        assertThat(twoSv("2026-12-01T00:00:00Z").verdict).describedAs("enforcement starts after the scan").isEqualTo(Verdict.RISKY)
        assertThat(twoSv("2026-11-01").verdict).describedAs("a bare date").isEqualTo(Verdict.OK)
        assertThat(twoSv("2026-01-01T00:00:00Z", allowEnrollment = false).verdict).isEqualTo(Verdict.RISKY)
        val unreadable = twoSv("next tuesday")
        assertThat(unreadable.verdict to unreadable.unknownReason).isEqualTo(Verdict.UNKNOWN to "UNREADABLE_VALUE")
    }

    @Test
    fun `a 2-step verification verdict's source is only the fields that decided it, never the methods (final review 7)`() {
        fun root(vararg p: SettingPolicy) = verdicts(SettingCheckId.TWO_SV, p.toList())["root"]!!
        val methods = policy(PolicySettings.TWO_SV_FACTOR, "root", mapOf("allowed_sign_in_factor_set" to "PASSKEY_ONLY"))
        val byDefault = root(methods)
        assertThat(byDefault.verdict to byDefault.source).describedAs("risky by Google's default; the methods policy decides nothing")
            .isEqualTo(Verdict.RISKY to VerdictSource.DEFAULT)
        assertThat(byDefault.facts).containsEntry("allowed_sign_in_factor_set", "PASSKEY_ONLY")

        val enrolAllowed = root(methods, policy(PolicySettings.TWO_SV_ENROLLMENT, "root", mapOf("allow_enrollment" to true)))
        assertThat(enrolAllowed.verdict to enrolAllowed.source).describedAs("enrollment allowed is not why it is risky").isEqualTo(Verdict.RISKY to VerdictSource.DEFAULT)

        val enrolOff = root(policy(PolicySettings.TWO_SV_ENROLLMENT, "root", mapOf("allow_enrollment" to false)))
        assertThat(enrolOff.verdict to enrolOff.source).isEqualTo(Verdict.RISKY to VerdictSource.POLICY)

        val notYet = root(policy(PolicySettings.TWO_SV_ENFORCEMENT, "root", mapOf("enforced_from" to "2026-12-01T00:00:00Z")))
        assertThat(notYet.verdict to notYet.source).isEqualTo(Verdict.RISKY to VerdictSource.POLICY)

        val enforced = root(policy(PolicySettings.TWO_SV_ENFORCEMENT, "root", mapOf("enforced_from" to "2026-01-01T00:00:00Z")))
        assertThat(enforced.verdict to enforced.source).describedAs("fine needs the enforcement policy").isEqualTo(Verdict.OK to VerdictSource.POLICY)
    }

    @Test
    fun `an Education domain's Marketplace default is unknown, while a policy it set is still judged`() {
        val byDefault = verdicts(SettingCheckId.MARKETPLACE, emptyList(), education = true)["root"]!!
        assertThat(byDefault.verdict to byDefault.unknownReason).isEqualTo(Verdict.UNKNOWN to "EDUCATION_DEFAULT")
        val set = verdicts(SettingCheckId.MARKETPLACE, listOf(policy(PolicySettings.MARKETPLACE_ACCESS, "root", mapOf("access_level" to "ALLOW_ALL"))), education = true)["root"]!!
        assertThat(set.verdict to set.source).isEqualTo(Verdict.RISKY to VerdictSource.POLICY)
    }

    @Test
    fun `the Marketplace allowlist is merged across policies and kept as a count, never the app ids`() {
        val policies = listOf(
            policy(PolicySettings.MARKETPLACE_ACCESS, "root", mapOf("access_level" to "ALLOW_LISTED_APPS")),
            policy(PolicySettings.MARKETPLACE_ALLOWLIST, "root", mapOf("apps" to listOf(mapOf("application_id" to "111", "access" to "ALLOWED"))), "101"),
            policy(PolicySettings.MARKETPLACE_ALLOWLIST, "sales", mapOf("apps" to listOf(mapOf("application_id" to "222", "access" to "ALLOWED"), mapOf("application_id" to "333", "access" to "BLOCKED"))), "201"),
        )
        val v = verdicts(SettingCheckId.MARKETPLACE, policies)
        assertThat(v["root"]!!.facts).containsEntry("allowlisted_apps", 1)
        assertThat(v["sales"]!!.verdict).isEqualTo(Verdict.OK)
        assertThat(v["sales"]!!.facts).containsEntry("allowlisted_apps", 2).containsEntry("blocked_apps", 1)
        assertThat(v["sales"]!!.facts.values.map { it.toString() }).noneMatch { it.contains("111") || it.contains("222") }
    }

    @Test
    fun `Drive is risky only when sharing outside is allowed and files can be published to anyone with the link`() {
        fun drive(value: Map<String, Any?>) = verdicts(SettingCheckId.DRIVE_SHARING, listOf(policy(PolicySettings.DRIVE_SHARING, "root", value)))["root"]!!.verdict
        assertThat(drive(mapOf("external_sharing_mode" to "ALLOWED"))).describedAs("publishing defaults to true").isEqualTo(Verdict.RISKY)
        assertThat(drive(mapOf("external_sharing_mode" to "ALLOWED", "allow_publishing_files" to false))).isEqualTo(Verdict.OK)
        assertThat(drive(mapOf("external_sharing_mode" to "ALLOWLISTED_DOMAINS"))).isEqualTo(Verdict.OK)
        assertThat(drive(mapOf("external_sharing_mode" to "SOMETHING_NEW"))).describedAs("a value Radar does not know is no answer").isEqualTo(Verdict.UNKNOWN)
    }

    @Test
    fun `third-party app access is shown, never judged (ruling 382)`() {
        val set = verdicts(SettingCheckId.THIRD_PARTY_APPS, listOf(policy(PolicySettings.THIRD_PARTY_APPS, "root", mapOf("access_level" to "ALLOW_SIGN_IN_ONLY"))))["root"]!!
        assertThat(set.verdict to set.unknownReason).isEqualTo(Verdict.UNKNOWN to "NOT_JUDGED")
        assertThat(set.facts).containsEntry("access_level", "ALLOW_SIGN_IN_ONLY")
        val unset = verdicts(SettingCheckId.THIRD_PARTY_APPS, emptyList())["root"]!!
        assertThat(unset.unknownReason).isEqualTo("NO_DEFAULT")
    }

    @Test
    fun `mail apps are never risky on their own, known only from a policy or from someone using them`() {
        val policies = listOf(
            policy(PolicySettings.IMAP, "root", mapOf("enable_imap_access" to true, "imap_access_restriction" to mapOf("allow_all_mail_clients" to false, "allowed_oauth_mail_client_list" to listOf("a", "b")))),
            policy(PolicySettings.POP, "root", mapOf("enable_pop_access" to false)),
        )
        val v = verdicts(SettingCheckId.MAIL_APPS, policies)
        assertThat(v["root"]!!.verdict to v["root"]!!.source).isEqualTo(Verdict.OK to VerdictSource.POLICY)
        assertThat(v["root"]!!.facts).containsEntry("imap", "ON").containsEntry("imap_source", "POLICY").containsEntry("pop", "OFF")
            .containsEntry("allow_all_mail_clients", false).containsEntry("allowed_mail_clients", 2)

        val onlyPop = verdicts(SettingCheckId.MAIL_APPS, listOf(policies[1]), SettingsEvidence(imapUsedIn = setOf("/Sales")))
        assertThat(onlyPop["root"]!!.verdict).describedAs("nobody's use proves IMAP off").isEqualTo(Verdict.UNKNOWN)
        assertThat(onlyPop["sales"]!!.verdict to onlyPop["sales"]!!.source).isEqualTo(Verdict.OK to VerdictSource.EVIDENCE)
        assertThat(onlyPop["sales"]!!.facts).containsEntry("imap", "ON").containsEntry("imap_source", "EVIDENCE")
        assertThat(onlyPop["eu"]!!.verdict).describedAs("use in a parent proves nothing about a child").isEqualTo(Verdict.UNKNOWN)
    }

    @Test
    fun `evidence upgrades an unknown or a fine unit to risky and never downgrades one`() {
        val evidence = SettingsEvidence(forwardingOutsideSeats = mapOf("/Sales" to 1, "/Leavers" to 2))
        val unknown = verdicts(SettingCheckId.AUTO_FORWARDING, emptyList(), evidence)
        assertThat(unknown["sales"]!!.verdict to unknown["sales"]!!.source).isEqualTo(Verdict.RISKY to VerdictSource.EVIDENCE)
        assertThat(unknown["sales"]!!.facts).containsEntry("forwarding_seen", 1)
        assertThat(unknown["root"]!!.verdict).isEqualTo(Verdict.UNKNOWN)

        val limited = listOf(policy(PolicySettings.AUTO_FORWARDING, "root", mapOf("enable_auto_forwarding" to true, "allowed_forwarding_destination" to "INTERNAL_ADDRESSES")))
        val contradicted = verdicts(SettingCheckId.AUTO_FORWARDING, limited, evidence)
        assertThat(contradicted["sales"]!!.verdict to contradicted["sales"]!!.source).describedAs("the evidence wins").isEqualTo(Verdict.RISKY to VerdictSource.EVIDENCE)
        assertThat(contradicted["root"]!!.verdict to contradicted["root"]!!.source).isEqualTo(Verdict.OK to VerdictSource.POLICY)

        val open = listOf(policy(PolicySettings.AUTO_FORWARDING, "root", mapOf("enable_auto_forwarding" to true, "allowed_forwarding_destination" to "ANY_ADDRESS")))
        val already = verdicts(SettingCheckId.AUTO_FORWARDING, open, evidence)
        assertThat(already["leavers"]!!.verdict to already["leavers"]!!.source).isEqualTo(Verdict.RISKY to VerdictSource.POLICY)
        assertThat(verdicts(SettingCheckId.AUTO_FORWARDING, open)["sales"]!!.verdict).describedAs("no evidence changes nothing").isEqualTo(Verdict.RISKY)
    }

    @Test
    fun `an unknown verdict's facts never claim a value Radar did not read`() {
        val v = verdicts(SettingCheckId.AUTO_FORWARDING, emptyList())["root"]!!
        assertThat(v.facts).containsEntry("enable_auto_forwarding", true).doesNotContainKey("allowed_forwarding_destination")
    }
}
