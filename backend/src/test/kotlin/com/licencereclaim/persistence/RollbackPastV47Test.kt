package com.licencereclaim.persistence

import com.licencereclaim.agent.AgentTestBase
import com.licencereclaim.agent.DecisionChannel
import com.licencereclaim.agent.HoldReason
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.agent.ProposalState
import com.licencereclaim.agent.ScheduleRules
import com.licencereclaim.google.FixtureDomain
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Ruling 641: the SQL to run before starting a build older than V47 (`infra/lightsail/rollback-past-v47.sql`). The older build's
 * runner ignores `due_at`, so it would release every waiting schedule within a minute, and it cannot read the three new holds.
 * The file is run here exactly as written, twice (it must be safe to run again).
 */
class RollbackPastV47Test : AgentTestBase() {
    @Autowired lateinit var proposals: ProposalRepository
    @Autowired lateinit var actions: ActionRepository

    private val sql = File("../infra/lightsail/rollback-past-v47.sql").readText()

    private fun run() {
        val statements = sql.lines().filterNot { it.trimStart().startsWith("--") }.joinToString("\n").split(";").map { it.trim() }.filter { it.isNotEmpty() }
        assertThat(statements).describedAs("no transaction control in the file: psql's -1 gives the one transaction").noneMatch { it.matches(Regex("(?i)(begin|commit|rollback)\\b.*")) }
        statements.forEach { jdbc.sql(it).update() }
    }

    @Test
    fun `every waiting schedule and every new hold goes back to a proposal, nothing in flight is touched, and running it again changes nothing`() {
        seedPrices()
        val tenant = tenants.create("C-rollback-v47", "rollback-v47.test")
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        val t = tenant.id
        val now = Instant.now()
        val releases = proposals.open(t, now, FixtureDomain.TODAY).filter { it.kind == ProposalKind.RELEASE_LICENCE }.take(7)
        assertThat(releases).hasSize(7)
        val (waiting, missed, planChanged, notPaid, scope, inFlight, declined) = releases.map { it.id }
        val s = ScheduleRules.schedule(ScheduleRules.today(tenants.find(t)!!, now).plusDays(10), tenants.find(t)!!, now)
        fun scheduled(id: UUID) = assertThat(proposals.approveScheduled(t, id, "admin@x.test", DecisionChannel.APP, now, s, ScheduleRules.expiresAt(s))).isTrue()
        fun immediate(id: UUID) = assertThat(proposals.decide(t, id, ProposalState.APPROVED, "admin@x.test", DecisionChannel.APP, null, null, now)).isTrue()
        listOf(waiting, missed, planChanged, inFlight, notPaid).forEach(::scheduled)
        listOf(scope, declined).forEach(::immediate)
        // A Run now (ruling 657) then held NOT_PAID at the claim: the row keeps its Run-now moment until the file returns it.
        assertThat(proposals.reschedule(t, notPaid, null, now.plus(Duration.ofDays(14)), now)).isTrue()
        assertThat(proposals.find(t, notPaid)!!.runNowAt).isNotNull()
        proposals.setHold(t, missed, HoldReason.SCHEDULE_MISSED)
        proposals.setHold(t, planChanged, HoldReason.PLAN_CHANGED)
        proposals.setHold(t, notPaid, HoldReason.NOT_PAID)
        proposals.setHold(t, scope, HoldReason.SCOPE_REQUIRED)
        assertThat(actions.claim(t, proposals.find(t, inFlight)!!, "Google-Apps", "admin@x.test", now, now)).isNotNull()
        // A row no longer approved that still carries a new hold (by hand, say): the older build cannot read it either.
        jdbc.sql("update agent_proposal set state = 'DECLINED', hold_reason = 'NOT_PAID' where tenant_id = ? and id = ?").params(t, declined).update()

        run()

        for (id in listOf(waiting, missed, planChanged, notPaid)) {
            val p = proposals.find(t, id)!!
            assertThat(p.state).describedAs("$id").isEqualTo(ProposalState.PROPOSED)
            assertThat(p.schedule).isNull()
            assertThat(p.holdReason).isNull()
            assertThat(p.decidedAt to p.decidedBy).isEqualTo(null to null)
            assertThat(p.runNowAt).describedAs("a returned approval loses its Run now with its schedule (ruling 662)").isNull()
            assertThat(Duration.between(now, p.expiresAt)).isBetween(Duration.ofDays(13), Duration.ofDays(15))
        }
        assertThat(proposals.find(t, scope)!!.let { it.state to it.holdReason }).describedAs("a hold the older build knows").isEqualTo(ProposalState.APPROVED to HoldReason.SCOPE_REQUIRED)
        assertThat(proposals.find(t, inFlight)!!.state).describedAs("a claim in flight is the older build's reaper's").isEqualTo(ProposalState.APPROVED)
        assertThat(proposals.find(t, declined)!!.let { it.state to it.holdReason }).isEqualTo(ProposalState.DECLINED to null)
        assertThat(jdbc.sql("select count(*) from agent_proposal where hold_reason in ('NOT_PAID', 'PLAN_CHANGED', 'SCHEDULE_MISSED')").query(Int::class.java).single()).isZero()
        assertThat(jdbc.sql("select count(*) from agent_proposal p where state = 'APPROVED' and scheduled_for is not null and not exists (select 1 from action_evidence a where a.proposal_id = p.id)").query(Int::class.java).single())
            .describedAs("no schedule left for the older runner to run early").isZero()
        assertThat(jdbc.sql("select count(*) from agent_proposal where tenant_id = ? and state = 'PROPOSED' and run_now_at is not null").param(t).query(Int::class.java).single())
            .describedAs("no proposal keeps a Run-now moment").isZero()

        val before = jdbc.sql("select id, state, expires_at, hold_reason, run_now_at from agent_proposal where tenant_id = ? order by id").param(t).query().listOfRows()
        run()
        assertThat(jdbc.sql("select id, state, expires_at, hold_reason, run_now_at from agent_proposal where tenant_id = ? order by id").param(t).query().listOfRows()).isEqualTo(before)
    }

    private operator fun <T> List<T>.component6() = this[5]
    private operator fun <T> List<T>.component7() = this[6]
}
