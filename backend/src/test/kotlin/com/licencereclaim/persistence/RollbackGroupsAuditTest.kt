package com.licencereclaim.persistence

import com.licencereclaim.agent.AgentScanHook
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.GroupsOnTestBase
import com.licencereclaim.scan.ReclamationCalculator
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.io.File
import java.util.UUID

/**
 * Groups audit spec §3.3: the rollback SQL as a file (`infra/lightsail/rollback-groups-audit.sql`), run exactly as written against
 * the current schema, twice. It removes what an older build cannot read (the three groups findings and their reviews) and nothing else.
 */
class RollbackGroupsAuditTest : GroupsOnTestBase() {
    @Autowired lateinit var hook: AgentScanHook

    private val sql = File("../infra/lightsail/rollback-groups-audit.sql").readText()

    private fun run() {
        val statements = sql.lines().filterNot { it.trimStart().startsWith("--") }.joinToString("\n").split(";").map { it.trim() }.filter { it.isNotEmpty() }
        assertThat(statements).noneMatch { it.matches(Regex("(?i)(begin|commit|rollback)\\b.*")) }
        statements.forEach { jdbc.sql(it).update() }
    }

    private fun count(sql: String, t: UUID) = jdbc.sql(sql).param(t).query(Int::class.java).single()

    @Test
    fun `the groups findings and their reviews go, everything else stays, and a second run changes nothing`() {
        val (t, j) = runFixtureScan("rollback-groups")
        seedGroups(t, j, listOf(openGroup(), outsideGroup(), leaverGroup("old@fixture.example", ReclamationCalculator.seatIdFor(t, "bs-suspended-0"))))
        hook.afterScan(t, jobs.find(t, j)!!)
        val kinds = FindingKind.GROUPS_KINDS.joinToString(",") { "'${it.name}'" }
        assertThat(count("select count(*) from agent_finding where tenant_id = ? and kind in ($kinds)", t)).isEqualTo(3)
        assertThat(count("select count(*) from agent_proposal where tenant_id = ? and split_part(proposal_key, '|', 4) in ($kinds)", t)).isEqualTo(3)
        val otherFindings = count("select count(*) from agent_finding where tenant_id = ? and kind not in ($kinds)", t)
        val otherProposals = count("select count(*) from agent_proposal where tenant_id = ? and split_part(proposal_key, '|', 4) not in ($kinds)", t)
        assertThat(otherFindings).isPositive()

        run()

        assertThat(count("select count(*) from agent_finding where tenant_id = ? and kind in ($kinds)", t)).isZero()
        assertThat(count("select count(*) from agent_proposal where tenant_id = ? and split_part(proposal_key, '|', 4) in ($kinds)", t)).isZero()
        assertThat(count("select count(*) from agent_finding where tenant_id = ?", t)).isEqualTo(otherFindings)
        assertThat(count("select count(*) from agent_proposal where tenant_id = ?", t)).isEqualTo(otherProposals)
        assertThat(count("select count(*) from groups_audit_group where tenant_id = ?", t)).describedAs("V52's tables stay").isEqualTo(3)

        val before = listOf("agent_finding", "agent_proposal", "groups_audit_group").map { count("select count(*) from $it where tenant_id = ?", t) }
        run()
        assertThat(listOf("agent_finding", "agent_proposal", "groups_audit_group").map { count("select count(*) from $it where tenant_id = ?", t) }).isEqualTo(before)
    }

    @Test
    fun `final review M-4 - a pending GROUPS_READ grant mark goes, another feature's stays, and a second run changes nothing`() {
        val t = tenants.create("C-rb-ga", "rb-ga.test").id
        val ids = listOf("rb-ga-own", "rb-ga-other")
        RollbackGrantMarks.session(jdbc, ids[0], RollbackGrantMarks.serialised(t, com.licencereclaim.auth.GrantFeature.GROUPS_READ, "/security?grant=GROUPS_READ#groups"))
        RollbackGrantMarks.session(jdbc, ids[1], RollbackGrantMarks.serialised(t, com.licencereclaim.auth.GrantFeature.SECURITY_READ))

        run()
        assertThat(RollbackGrantMarks.remaining(jdbc, ids)).containsExactly(ids[1])
        run()
        assertThat(RollbackGrantMarks.remaining(jdbc, ids)).containsExactly(ids[1])
        RollbackGrantMarks.drop(jdbc, ids)
    }
}
