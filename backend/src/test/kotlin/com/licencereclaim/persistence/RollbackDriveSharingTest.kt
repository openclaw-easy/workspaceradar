package com.licencereclaim.persistence

import com.licencereclaim.agent.AgentScanHook
import com.licencereclaim.agent.BriefingPart
import com.licencereclaim.agent.BriefingText
import com.licencereclaim.agent.DriveOnTestBase
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.ProposalKey
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.scan.ReclamationCalculator
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.io.File
import java.util.UUID

/**
 * Final review 11 (ruling 754): the spec's rollback SQL as a file (`infra/lightsail/rollback-drive-sharing.sql`), run here exactly as
 * written against the current schema, twice (it must be safe to run again). It removes what an older build cannot read (the Drive
 * finding, its review, a briefing with a Drive lead) and nothing else.
 */
class RollbackDriveSharingTest : DriveOnTestBase() {
    @Autowired lateinit var hook: AgentScanHook

    private val sql = File("../infra/lightsail/rollback-drive-sharing.sql").readText()

    private fun run() {
        val statements = sql.lines().filterNot { it.trimStart().startsWith("--") }.joinToString("\n").split(";").map { it.trim() }.filter { it.isNotEmpty() }
        assertThat(statements).describedAs("no transaction control in the file: psql's -1 gives the one transaction").noneMatch { it.matches(Regex("(?i)(begin|commit|rollback)\\b.*")) }
        statements.forEach { jdbc.sql(it).update() }
    }

    private fun count(sql: String, t: UUID) = jdbc.sql(sql).param(t).query(Int::class.java).single()

    private fun briefing(t: UUID, job: UUID, parts: List<BriefingPart>) {
        jdbc.sql("insert into agent_briefing (tenant_id, scan_job_id, facts_hash, text, written_by, generated_at) values (?, ?, 'h', ?::jsonb, 'TEMPLATE', now())")
            .params(t, job, objectMapper.writeValueAsString(BriefingText("Headline", parts.associateWith { "A lead." }))).update()
    }

    @Test
    fun `the Drive finding, its review and a briefing with a Drive lead go, everything else stays, and a second run changes nothing`() {
        val (t, j1) = runFixtureScan("rollback-drive")
        val alice = ReclamationCalculator.seatIdFor(t, "bs-active-0")
        seedDrive(t, j1, coverage = listOf(FixtureDomain.SKU_STANDARD, FixtureDomain.SKU_PLUS, FixtureDomain.SKU_ENTERPRISE, FixtureDomain.SKU_FRONTLINE).associateWith { SkuCoverage.LOGGED },
            owners = listOf(OwnerSeed(DriveOwnerKind.SEAT, alice, public = 1)))
        hook.afterScan(t, jobs.find(t, j1)!!)
        jdbc.sql("delete from agent_briefing where tenant_id = ?").param(t).update()
        val reviewKey = ProposalKey.of(com.licencereclaim.agent.ProposalKind.REVIEW, alice, null, FindingKind.DRIVE_FILES_PUBLIC)
        assertThat(count("select count(*) from agent_finding where tenant_id = ? and kind = 'DRIVE_FILES_PUBLIC'", t)).isOne()
        assertThat(jdbc.sql("select count(*) from agent_proposal where tenant_id = ? and proposal_key = ?").params(t, reviewKey).query(Int::class.java).single()).isOne()
        val otherFindings = count("select count(*) from agent_finding where tenant_id = ? and kind <> 'DRIVE_FILES_PUBLIC'", t)
        val otherProposals = count("select count(*) from agent_proposal where tenant_id = ? and proposal_key <> '$reviewKey'", t)
        assertThat(otherFindings).describedAs("the fixture's other findings").isPositive()
        assertThat(otherProposals).describedAs("the fixture's other proposals").isPositive()
        briefing(t, j1, listOf(BriefingPart.NUMBER, BriefingPart.DRIVE_SHARING))
        val j2 = jobs.create(t, 90).id
        briefing(t, j2, listOf(BriefingPart.NUMBER, BriefingPart.CHANGES))

        run()

        assertThat(count("select count(*) from agent_finding where tenant_id = ? and kind = 'DRIVE_FILES_PUBLIC'", t)).isZero()
        assertThat(count("select count(*) from agent_proposal where tenant_id = ? and split_part(proposal_key, '|', 4) = 'DRIVE_FILES_PUBLIC'", t)).isZero()
        assertThat(count("select count(*) from agent_finding where tenant_id = ?", t)).isEqualTo(otherFindings)
        assertThat(count("select count(*) from agent_proposal where tenant_id = ?", t)).isEqualTo(otherProposals)
        assertThat(jdbc.sql("select scan_job_id from agent_briefing where tenant_id = ?").param(t).query(UUID::class.java).list()).containsExactly(j2)
        assertThat(count("select count(*) from drive_sharing_owner where tenant_id = ?", t)).describedAs("V48's tables stay (expand-only)").isOne()

        val before = listOf("agent_finding", "agent_proposal", "agent_briefing", "drive_sharing_owner").map { count("select count(*) from $it where tenant_id = ?", t) }
        run()
        assertThat(listOf("agent_finding", "agent_proposal", "agent_briefing", "drive_sharing_owner").map { count("select count(*) from $it where tenant_id = ?", t) }).isEqualTo(before)
    }
}
