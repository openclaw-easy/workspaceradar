package com.licencereclaim.config

import com.licencereclaim.agent.AGENT_TEST_KEY
import com.licencereclaim.agent.AgentProperties
import com.licencereclaim.auth.GrantFeature
import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.UUID

/** Settings audit spec §5, rulings 389 and 505: one answer per tenant for every gated feature. */
class FeatureGatesTest {
    private fun tenant(customerId: String) = Tenant(UUID.randomUUID(), customerId, "x.test", Currency.EUR, PlanType.UNKNOWN, null)
    private fun agent(actions: Boolean, suspensions: Boolean) =
        if (actions) AgentProperties(true, true, "radar@x.test", "https://x.test", AGENT_TEST_KEY, "Radar", suspensionsEnabled = suspensions)
        else AgentProperties(false, false, "", "", "", "", suspensionsEnabled = suspensions)

    @Test
    fun `the security reads follow the flag, or the preview list for a listed customer only`() {
        val owner = tenant("C-owner")
        val other = tenant("C-other")
        data class Row(val flag: Boolean, val preview: String, val owner: Boolean, val other: Boolean)
        val table = listOf(
            Row(false, "", owner = false, other = false),
            Row(false, "C-owner", owner = true, other = false),
            Row(false, " C-x , C-owner ,", owner = true, other = false),
            Row(true, "", owner = true, other = true),
            Row(true, "C-owner", owner = true, other = true),
        )
        for (actions in listOf(false, true)) for (r in table) {
            val gates = FeatureGates(agent(actions, suspensions = false), r.flag, r.preview)
            assertThat(gates.securityReads(owner)).describedAs("$r actions=$actions owner").isEqualTo(r.owner)
            assertThat(gates.securityReads(other)).describedAs("$r actions=$actions other").isEqualTo(r.other)
            assertThat(gates.grantEnabled(owner, GrantFeature.SECURITY_READ)).describedAs("$r grant owner").isEqualTo(r.owner)
            assertThat(gates.grantEnabled(other, GrantFeature.SECURITY_READ)).describedAs("$r grant other").isEqualTo(r.other)
        }
        assertThat(FeatureGates(agent(false, false), false, " C-a ,, C-b ").securityReadsPreview).containsExactlyInAnyOrder("C-a", "C-b")
    }

    @Test
    fun `the device read follows its own flag, or its own preview list for a listed customer only (ruling 1001)`() {
        val owner = tenant("C-owner")
        val other = tenant("C-other")
        data class Row(val flag: Boolean, val preview: String, val owner: Boolean, val other: Boolean)
        val table = listOf(
            Row(false, "", owner = false, other = false),
            Row(false, "C-owner", owner = true, other = false),
            Row(false, " C-x , C-owner ,", owner = true, other = false),
            Row(true, "", owner = true, other = true),
        )
        for (reads in listOf(false, true)) for (r in table) {
            // The security reads' list never turns the device read on, nor the other way round.
            val gates = FeatureGates(agent(true, false), reads, "C-other", mobileDevicesEnabled = r.flag, mobileDevicesPreviewCustomerIds = r.preview)
            assertThat(gates.mobileDevices(owner)).describedAs("$r reads=$reads owner").isEqualTo(r.owner)
            assertThat(gates.mobileDevices(other)).describedAs("$r reads=$reads other").isEqualTo(r.other)
            assertThat(gates.grantEnabled(owner, GrantFeature.DEVICES_READ)).describedAs("$r grant owner").isEqualTo(r.owner)
            assertThat(gates.hiddenKinds(owner).containsAll(com.licencereclaim.agent.FindingKind.DEVICE_KINDS)).isEqualTo(!r.owner)
        }
    }

    @Test
    fun `suspensions follow their flag, and the write grant needs actions as well`() {
        val t = tenant("C-any")
        for (actions in listOf(false, true)) for (suspensions in listOf(false, true)) for (reads in listOf(false, true)) {
            val gates = FeatureGates(agent(actions, suspensions), reads, if (reads) "C-any" else "")
            assertThat(gates.suspensions(t)).describedAs("actions=$actions suspensions=$suspensions").isEqualTo(suspensions)
            assertThat(gates.grantEnabled(t, GrantFeature.DIRECTORY_WRITE)).describedAs("actions=$actions suspensions=$suspensions reads=$reads")
                .isEqualTo(actions && suspensions)
        }
    }

    @Test
    fun `data transfers follow their flag or the preview list, only while approvals can run, and so does their grant`() {
        val owner = tenant("C-owner")
        val other = tenant("C-other")
        for (actions in listOf(false, true)) for (flag in listOf(false, true)) for (preview in listOf("", " C-owner ,C-x")) {
            val gates = FeatureGates(agent(actions, suspensions = false), dataTransferEnabled = flag, dataTransferPreviewCustomerIds = preview)
            val ownerOn = actions && (flag || preview.isNotEmpty())
            val otherOn = actions && flag
            assertThat(gates.dataTransfer(owner)).describedAs("actions=$actions flag=$flag preview=$preview owner").isEqualTo(ownerOn)
            assertThat(gates.dataTransfer(other)).describedAs("actions=$actions flag=$flag preview=$preview other").isEqualTo(otherOn)
            assertThat(gates.grantEnabled(owner, GrantFeature.DATA_TRANSFER)).isEqualTo(ownerOn)
            assertThat(gates.grantEnabled(other, GrantFeature.DATA_TRANSFER)).isEqualTo(otherOn)
            assertThat(gates.dataTransferAnywhere()).describedAs("N-9").isEqualTo(actions && (flag || preview.isNotEmpty()))
        }
        assertThat(FeatureGates(agent(true, false), dataTransferPreviewCustomerIds = " C-a ,, C-b ").dataTransferPreview).containsExactlyInAnyOrder("C-a", "C-b")
        val off = FeatureGates(agent(true, false))
        assertThat(off.dataTransfer(owner)).describedAs("DATA_TRANSFER_ENABLED unset").isFalse()
        assertThat(off.grantEnabled(owner, GrantFeature.DATA_TRANSFER)).isFalse()
    }

    @Test
    fun `everything new is off by default`() {
        val gates = FeatureGates(agent(true, false))
        assertThat(gates.securityReads(tenant("C-1"))).isFalse()
        assertThat(gates.securityReadsPreview).isEmpty()
        assertThat(gates.grantEnabled(tenant("C-1"), GrantFeature.SECURITY_READ)).isFalse()
        assertThat(gates.driveSharing(tenant("C-1"))).isFalse()
        assertThat(gates.tokenLog(tenant("C-1"))).describedAs("TOKEN_LOG_ENABLED unset").isFalse()
        assertThat(gates.mobileDevices(tenant("C-1"))).describedAs("MOBILE_DEVICES_ENABLED unset").isFalse()
        assertThat(gates.mobileDevicesPreview).isEmpty()
        assertThat(gates.grantEnabled(tenant("C-1"), GrantFeature.DEVICES_READ)).isFalse()
        assertThat(gates.hiddenKinds(tenant("C-1"))).containsAll(com.licencereclaim.agent.FindingKind.DEVICE_KINDS)
        assertThat(gates.groupsAudit(tenant("C-1"))).describedAs("GROUPS_AUDIT_ENABLED unset").isFalse()
        assertThat(gates.grantEnabled(tenant("C-1"), GrantFeature.GROUPS_READ)).isFalse()
        assertThat(gates.hiddenKinds(tenant("C-1"))).containsAll(com.licencereclaim.agent.FindingKind.GROUPS_KINDS)
    }

    @Test
    fun `the groups audit follows its own flag, or its own preview list, and nothing else (groups audit ruling 950)`() {
        val owner = tenant("C-owner")
        val other = tenant("C-other")
        for (reads in listOf(false, true)) for ((flag, preview) in listOf(false to "", false to " C-owner ,", true to "")) {
            val gates = FeatureGates(agent(true, true), reads, if (reads) "C-other" else "", groupsAuditEnabled = flag, groupsAuditPreviewCustomerIds = preview)
            assertThat(gates.groupsAudit(owner)).describedAs("reads=$reads flag=$flag preview=$preview").isEqualTo(flag || preview.isNotEmpty())
            assertThat(gates.groupsAudit(other)).describedAs("the security-reads preview is not the groups preview").isEqualTo(flag)
            assertThat(gates.grantEnabled(owner, GrantFeature.GROUPS_READ)).isEqualTo(gates.groupsAudit(owner))
            assertThat(gates.hiddenKinds(owner).intersect(com.licencereclaim.agent.FindingKind.GROUPS_KINDS).isEmpty()).isEqualTo(gates.groupsAudit(owner))
        }
    }

    @Test
    fun `the token log follows its own flag, whatever the others say (token log ruling 817)`() {
        for (drive in listOf(false, true)) for (on in listOf(false, true)) {
            val gates = FeatureGates(agent(true, true), false, "", driveSharingEnabled = drive, tokenLogEnabled = on)
            assertThat(gates.tokenLog(tenant("C-any"))).describedAs("drive=$drive on=$on").isEqualTo(on)
            assertThat(gates.driveSharing(tenant("C-any"))).isEqualTo(drive)
        }
    }

    @Test
    fun `the alert center follows its own flag, or its own preview list, and so does its grant (alert center ruling 900)`() {
        val owner = tenant("C-owner")
        val other = tenant("C-other")
        assertThat(FeatureGates(agent(true, false)).alertCenter(owner)).describedAs("ALERT_CENTER_ENABLED unset").isFalse()
        for (reads in listOf(false, true)) for (flag in listOf(false, true)) for (preview in listOf("", " C-x , C-owner ,")) {
            val gates = FeatureGates(agent(true, false), reads, if (reads) "C-other" else "", alertCenterEnabled = flag, alertCenterPreviewCustomerIds = preview)
            val ownerOn = flag || preview.isNotEmpty()
            assertThat(gates.alertCenter(owner)).describedAs("reads=$reads flag=$flag preview='$preview' owner").isEqualTo(ownerOn)
            assertThat(gates.alertCenter(other)).describedAs("reads=$reads flag=$flag preview='$preview' other").isEqualTo(flag)
            assertThat(gates.grantEnabled(owner, GrantFeature.ALERT_CENTER)).isEqualTo(ownerOn)
            assertThat(gates.grantEnabled(other, GrantFeature.ALERT_CENTER)).isEqualTo(flag)
            assertThat(gates.securityReads(other)).describedAs("the security reads keep their own list").isEqualTo(reads)
        }
        assertThat(FeatureGates(agent(false, false), alertCenterPreviewCustomerIds = " C-a ,, C-b ").alertCenterPreview).containsExactlyInAnyOrder("C-a", "C-b")
    }

    @Test
    fun `drive sharing follows its own flag, whatever the others say, and needs no grant`() {
        for (reads in listOf(false, true)) for (on in listOf(false, true)) {
            val gates = FeatureGates(agent(true, true), reads, "", driveSharingEnabled = on)
            assertThat(gates.driveSharing(tenant("C-any"))).describedAs("reads=$reads on=$on").isEqualTo(on)
            assertThat(gates.securityReads(tenant("C-any"))).isEqualTo(reads)
        }
    }

    @Test
    fun `the drive sharing flag is off unless the environment turns it on`() {
        val yml = java.io.File("src/main/resources/application.yml").readText()
        assertThat(yml).contains("drive-sharing:\n    enabled: \${DRIVE_SHARING_ENABLED:false}")
    }

    @Test
    fun `final review N-6 - four preview lists naming four different customers each open only their own feature, flags off`() {
        val alerts = tenant("C-alerts")
        val devices = tenant("C-devices")
        val groups = tenant("C-groups")
        val transfers = tenant("C-transfers")
        val none = tenant("C-none")
        val gates = FeatureGates(
            agent(true, false), securityReadsEnabled = false, securityReadsPreviewCustomerIds = "",
            alertCenterEnabled = false, alertCenterPreviewCustomerIds = "C-alerts",
            mobileDevicesEnabled = false, mobileDevicesPreviewCustomerIds = "C-devices",
            groupsAuditEnabled = false, groupsAuditPreviewCustomerIds = "C-groups",
            dataTransferEnabled = false, dataTransferPreviewCustomerIds = "C-transfers",
        )
        fun on(t: Tenant) = listOf(gates.alertCenter(t), gates.mobileDevices(t), gates.groupsAudit(t), gates.dataTransfer(t))
        fun grants(t: Tenant) = listOf(GrantFeature.ALERT_CENTER, GrantFeature.DEVICES_READ, GrantFeature.GROUPS_READ, GrantFeature.DATA_TRANSFER).map { gates.grantEnabled(t, it) }
        assertThat(on(alerts)).isEqualTo(listOf(true, false, false, false))
        assertThat(on(devices)).isEqualTo(listOf(false, true, false, false))
        assertThat(on(groups)).isEqualTo(listOf(false, false, true, false))
        assertThat(on(transfers)).isEqualTo(listOf(false, false, false, true))
        assertThat(on(none)).isEqualTo(listOf(false, false, false, false))
        for (t in listOf(alerts, devices, groups, transfers, none)) assertThat(grants(t)).describedAs(t.googleCustomerId).isEqualTo(on(t))
        assertThat(gates.hiddenKinds(devices)).doesNotContainAnyElementsOf(com.licencereclaim.agent.FindingKind.DEVICE_KINDS).containsAll(com.licencereclaim.agent.FindingKind.GROUPS_KINDS)
        assertThat(gates.hiddenKinds(groups)).doesNotContainAnyElementsOf(com.licencereclaim.agent.FindingKind.GROUPS_KINDS).containsAll(com.licencereclaim.agent.FindingKind.DEVICE_KINDS)
        assertThat(gates.hiddenKinds(none)).containsAll(com.licencereclaim.agent.FindingKind.DEVICE_KINDS + com.licencereclaim.agent.FindingKind.GROUPS_KINDS)
        assertThat(gates.dataTransferAnywhere()).isTrue()
        assertThat(gates.securityReads(alerts) || gates.securityReads(none)).isFalse()
    }
}
