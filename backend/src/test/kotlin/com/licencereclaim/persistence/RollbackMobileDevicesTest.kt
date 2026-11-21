package com.licencereclaim.persistence

import com.licencereclaim.agent.AgentScanHook
import com.licencereclaim.agent.DevicesOnTestBase
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.google.DeviceCompromised
import com.licencereclaim.scan.ReclamationCalculator
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.io.File
import java.util.UUID

/**
 * Ruling 1021: the rollback SQL as a file (`infra/lightsail/rollback-mobile-devices.sql`), run here exactly as written, twice. It
 * removes what an older build cannot read (the device findings, their reviews, a pending device grant mark) and nothing else.
 */
class RollbackMobileDevicesTest : DevicesOnTestBase() {
    @Autowired lateinit var hook: AgentScanHook

    private val sql = File("../infra/lightsail/rollback-mobile-devices.sql").readText()

    private fun run() {
        val statements = sql.lines().filterNot { it.trimStart().startsWith("--") }.joinToString("\n").split(";").map { it.trim() }.filter { it.isNotEmpty() }
        assertThat(statements).describedAs("no transaction control in the file: psql's -1 gives the one transaction").noneMatch { it.matches(Regex("(?i)(begin|commit|rollback)\\b.*")) }
        statements.forEach { jdbc.sql(it).update() }
    }

    private fun count(sql: String, t: UUID) = jdbc.sql(sql).param(t).query(Int::class.java).single()

    private fun session(id: String, bytes: ByteArray) {
        jdbc.sql(
            """insert into spring_session (primary_id, session_id, creation_time, last_access_time, max_inactive_interval, expiry_time, principal_name)
               values (?, ?, 0, 0, 1800, 9999999999999, null)""",
        ).params(id, "s-$id").update()
        jdbc.sql("insert into spring_session_attributes (session_primary_id, attribute_name, attribute_bytes) values (?, 'oauth_grants', ?)").params(id, bytes).update()
    }

    @Test
    fun `the device findings, their reviews and a device grant mark go, everything else stays, and a second run changes nothing`() {
        val (t, j) = runFixtureScan("rollback-devices")
        val leaver = ReclamationCalculator.seatIdFor(t, "bs-suspended-0")
        val ann = ReclamationCalculator.seatIdFor(t, "bs-active-0")
        seedDevices(t, j, listOf(row(leaver, DeviceAccountState.SUSPENDED), row(ann, compromised = DeviceCompromised.COMPROMISED)))
        hook.afterScan(t, jobs.find(t, j)!!)
        assertThat(count("select count(*) from agent_finding where tenant_id = ? and kind in ('DEVICE_ON_LEAVER', 'DEVICE_COMPROMISED')", t)).isEqualTo(2)
        assertThat(count("select count(*) from agent_proposal where tenant_id = ? and split_part(proposal_key, '|', 4) in ('DEVICE_ON_LEAVER', 'DEVICE_COMPROMISED')", t)).isEqualTo(2)
        val otherFindings = count("select count(*) from agent_finding where tenant_id = ? and kind not in ('DEVICE_ON_LEAVER', 'DEVICE_COMPROMISED')", t)
        val otherProposals = count("select count(*) from agent_proposal where tenant_id = ? and split_part(proposal_key, '|', 4) not in ('DEVICE_ON_LEAVER', 'DEVICE_COMPROMISED')", t)
        assertThat(otherFindings).isPositive()
        assertThat(otherProposals).isPositive()
        fun serialised(feature: com.licencereclaim.auth.GrantFeature) = java.io.ByteArrayOutputStream().also { out ->
            java.io.ObjectOutputStream(out).use { it.writeObject(com.licencereclaim.auth.OAuthController.GrantMark(t, "st", "/security", feature)) }
        }.toByteArray()
        session("rb-dev", serialised(com.licencereclaim.auth.GrantFeature.DEVICES_READ))
        session("rb-sec", serialised(com.licencereclaim.auth.GrantFeature.SECURITY_READ))

        run()

        assertThat(count("select count(*) from agent_finding where tenant_id = ? and kind in ('DEVICE_ON_LEAVER', 'DEVICE_COMPROMISED')", t)).isZero()
        assertThat(count("select count(*) from agent_proposal where tenant_id = ? and split_part(proposal_key, '|', 4) in ('DEVICE_ON_LEAVER', 'DEVICE_COMPROMISED')", t)).isZero()
        assertThat(count("select count(*) from agent_finding where tenant_id = ?", t)).isEqualTo(otherFindings)
        assertThat(count("select count(*) from agent_proposal where tenant_id = ?", t)).isEqualTo(otherProposals)
        assertThat(jdbc.sql("select session_primary_id from spring_session_attributes where session_primary_id in ('rb-dev', 'rb-sec')").query(String::class.java).list().map { it.trim() })
            .containsExactly("rb-sec")
        assertThat(count("select count(*) from mobile_device_seen where tenant_id = ?", t)).describedAs("V53's tables stay (expand-only)").isEqualTo(2)

        val before = listOf("agent_finding", "agent_proposal", "mobile_device_seen").map { count("select count(*) from $it where tenant_id = ?", t) }
        run()
        assertThat(listOf("agent_finding", "agent_proposal", "mobile_device_seen").map { count("select count(*) from $it where tenant_id = ?", t) }).isEqualTo(before)
        jdbc.sql("delete from spring_session where primary_id in ('rb-dev', 'rb-sec')").update()
    }
}
