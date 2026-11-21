package com.licencereclaim.persistence

import com.licencereclaim.agent.AgentTestBase
import com.licencereclaim.agent.RoutineKind
import com.licencereclaim.insight.WrittenBy
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * Ruling 877: the rollback SQL as a file (`infra/lightsail/rollback-admin-log-poll.sql`), run here exactly as written against the
 * current schema, twice. It removes what an older build cannot read (the `ADMIN_ALERT` routine and its messages) and nothing else.
 */
class RollbackAdminLogPollTest : AgentTestBase() {
    @Autowired lateinit var routines: AgentRoutineRepository
    @Autowired lateinit var messages: AgentMessageRepository
    @Autowired lateinit var polls: AdminLogPollRepository

    private val sql = File("../infra/lightsail/rollback-admin-log-poll.sql").readText()

    private fun run() {
        val statements = sql.lines().filterNot { it.trimStart().startsWith("--") }.joinToString("\n").split(";").map { it.trim() }.filter { it.isNotEmpty() }
        assertThat(statements).describedAs("no transaction control in the file: psql's -1 gives the one transaction").noneMatch { it.matches(Regex("(?i)(begin|commit|rollback)\\b.*")) }
        statements.forEach { jdbc.sql(it).update() }
    }

    private fun count(sql: String, t: UUID) = jdbc.sql(sql).param(t).query(Int::class.java).single()

    @Test
    fun `the alert routine and its messages go, everything else stays, and a second run changes nothing`() {
        val (t, j) = runFixtureScan("rollback-poll")
        routines.set(t, RoutineKind.ADMIN_ALERT, true, "admin@x.test", null, Instant.now())
        routines.set(t, RoutineKind.WEEKLY_BRIEFING, true, "admin@x.test", null, Instant.now())
        fun queue(kind: RoutineKind, period: String) = messages.enqueue(
            tenantId = t, routineKind = kind, periodKey = period, scanJobId = j, recipient = "admin@x.test", messageId = "<${UUID.randomUUID()}@x.test>",
            subject = "s", facts = mapOf("k" to 1), text = "t", html = "h", writtenBy = WrittenBy.TEMPLATE, proposalIds = emptyList(), sample = false,
        )
        queue(RoutineKind.ADMIN_ALERT, "2026-11-22")
        queue(RoutineKind.WEEKLY_BRIEFING, "2026-W48")
        assertThat(polls.claim(t, LocalDate.of(2026, 11, 22), j, Instant.now())).isTrue()

        run()

        assertThat(routines.list(t).map { it.kind }).containsExactly(RoutineKind.WEEKLY_BRIEFING)
        assertThat(count("select count(*) from agent_message where tenant_id = ?", t)).isOne()
        assertThat(count("select count(*) from agent_message where tenant_id = ? and routine_kind = 'ADMIN_ALERT'", t)).isZero()
        assertThat(count("select count(*) from admin_log_poll where tenant_id = ?", t)).describedAs("V50's table stays (expand-only)").isOne()
        // What an older build reads now parses: every kind is one it knows.
        val older = setOf("WEEKLY_BRIEFING", "RENEWAL_COUNTDOWN", "CHANGES", "MONTHLY_SAVINGS_STATEMENT")
        assertThat(jdbc.sql("select kind from agent_routine union select routine_kind from agent_message").query(String::class.java).list()).allMatch { it in older }

        val before = listOf("agent_routine", "agent_message", "admin_log_poll").map { count("select count(*) from $it where tenant_id = ?", t) }
        run()
        assertThat(listOf("agent_routine", "agent_message", "admin_log_poll").map { count("select count(*) from $it where tenant_id = ?", t) }).isEqualTo(before)
    }
}
