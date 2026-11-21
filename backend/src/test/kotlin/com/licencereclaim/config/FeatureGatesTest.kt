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
}
