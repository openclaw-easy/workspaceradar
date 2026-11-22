package com.licencereclaim.persistence

import com.licencereclaim.agent.BriefingPart
import com.licencereclaim.agent.BriefingText
import com.licencereclaim.api.ApiTestBase
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/**
 * Alert center spec §7.3: the rollback SQL as a file (`infra/lightsail/rollback-alert-center.sql`), run here exactly as written,
 * twice (it must be safe to run again). It removes what an older build cannot read (a briefing with an ALERT_CENTER lead) and nothing
 * else; V51's tables stay (expand-only).
 */
class RollbackAlertCenterTest : ApiTestBase() {
    private val sql = File("../infra/lightsail/rollback-alert-center.sql").readText()

    private fun run() {
        val statements = sql.lines().filterNot { it.trimStart().startsWith("--") }.joinToString("\n").split(";").map { it.trim() }.filter { it.isNotEmpty() }
        assertThat(statements).describedAs("no transaction control in the file: psql's -1 gives the one transaction").noneMatch { it.matches(Regex("(?i)(begin|commit|rollback)\\b.*")) }
        statements.forEach { jdbc.sql(it).update() }
    }

    private fun briefing(t: UUID, job: UUID, parts: List<BriefingPart>) {
        jdbc.sql("insert into agent_briefing (tenant_id, scan_job_id, facts_hash, text, written_by, generated_at) values (?, ?, 'h', ?::jsonb, 'TEMPLATE', now())")
            .params(t, job, objectMapper.writeValueAsString(BriefingText("Headline", parts.associateWith { "A lead." }))).update()
    }

    private fun count(table: String, t: UUID) = jdbc.sql("select count(*) from $table where tenant_id = ?").param(t).query(Int::class.java).single()

    @Test
    fun `a briefing with an alert lead goes, everything else stays, and a second run changes nothing`() {
        val (t, j1) = runFixtureScan("rollback-alerts")
        jdbc.sql("delete from agent_briefing where tenant_id = ?").param(t).update()
        jdbc.sql("insert into alert_center_scan (scan_job_id, tenant_id, read_state, window_start, window_end) values (?, ?, 'READ', ?, ?)")
            .params(j1, t, Timestamp.from(Instant.parse("2026-10-22T08:00:00Z")), Timestamp.from(Instant.parse("2026-11-21T08:00:00Z"))).update()
        jdbc.sql("insert into alert_center_alert (tenant_id, scan_job_id, alert_id, type, source, created_at) values (?, ?, 'a1', 'Apps outage', 'Apps outage', now())")
            .params(t, j1).update()
        briefing(t, j1, listOf(BriefingPart.NUMBER, BriefingPart.ALERT_CENTER))
        val j2 = jobs.create(t, 90).id
        briefing(t, j2, listOf(BriefingPart.NUMBER, BriefingPart.DRIVE_SHARING))
        val findings = count("agent_finding", t)
        val proposals = count("agent_proposal", t)

        run()

        assertThat(jdbc.sql("select scan_job_id from agent_briefing where tenant_id = ?").param(t).query(UUID::class.java).list()).containsExactly(j2)
        assertThat(count("agent_finding", t)).isEqualTo(findings)
        assertThat(count("agent_proposal", t)).isEqualTo(proposals)
        assertThat(count("alert_center_scan", t) to count("alert_center_alert", t)).describedAs("V51's tables stay (expand-only)").isEqualTo(1 to 1)

        val before = listOf("agent_finding", "agent_proposal", "agent_briefing", "alert_center_alert").map { count(it, t) }
        run()
        assertThat(listOf("agent_finding", "agent_proposal", "agent_briefing", "alert_center_alert").map { count(it, t) }).isEqualTo(before)
    }

    @Test
    fun `final review M-4 - a pending ALERT_CENTER grant mark goes, another feature's stays, and a second run changes nothing`() {
        val t = tenants.create("C-rb-ac", "rb-ac.test").id
        val ids = listOf("rb-ac-own", "rb-ac-other")
        RollbackGrantMarks.session(jdbc, ids[0], RollbackGrantMarks.serialised(t, com.licencereclaim.auth.GrantFeature.ALERT_CENTER, "/security?grant=ALERT_CENTER#google-alerts"))
        RollbackGrantMarks.session(jdbc, ids[1], RollbackGrantMarks.serialised(t, com.licencereclaim.auth.GrantFeature.DEVICES_READ))

        run()
        assertThat(RollbackGrantMarks.remaining(jdbc, ids)).containsExactly(ids[1])
        run()
        assertThat(RollbackGrantMarks.remaining(jdbc, ids)).containsExactly(ids[1])
        RollbackGrantMarks.drop(jdbc, ids)
    }
}
