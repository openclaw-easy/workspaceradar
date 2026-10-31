package com.licencereclaim.agent

import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.ActionRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.ProposalRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.task.TaskExecutor
import java.time.Instant
import java.util.UUID

class ActionRunnerTest : ActionsTestBase() {
    @Autowired lateinit var proposals: ProposalRepository
    @Autowired lateinit var actions: ActionRepository
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var runner: ActionRunner
    @Autowired lateinit var props: AgentProperties

    private fun approvedRelease(tag: String): Pair<UUID, Proposal> {
        seedPrices()
        val tenant = tenants.create("C-run-$tag", "run-$tag.test")
        credentials.save(tenant.id, "admin@run-$tag.test", "refresh-$tag", OAuthScopes.SENSITIVE)
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        val seat = seatIdByEmailPrefix(tenant.id, "bs-dormant-0@")
        val p = proposals.open(tenant.id, Instant.now(), FixtureDomain.TODAY).first { it.subjectId == seat && it.kind == ProposalKind.RELEASE_LICENCE }
        assertThat(proposals.decide(tenant.id, p.id, ProposalState.APPROVED, "admin@x.test", DecisionChannel.APP, null, null, Instant.now())).isTrue()
        return tenant.id to proposals.find(tenant.id, p.id)!!
    }

    @Test
    fun `runSoon executes the tenant's approvals`() {
        val (t, p) = approvedRelease("soon")
        runner.runSoon(t)
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.EXECUTED)
        assertThat(writer.writes).hasSize(1)
    }

    @Test
    fun `the sweep runs what is approved`() {
        val (t, p) = approvedRelease("sweep")
        assertThat(runner.runDue()).isGreaterThanOrEqualTo(1)
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.EXECUTED)
    }

    @Test
    fun `a claim left RUNNING by a dead process is reaped as unknown and the proposal is held, never retried`() {
        val (t, p) = approvedRelease("reap")
        val claimedAt = Instant.now().minus(ActionRules.CLAIM_TIMEOUT).minusSeconds(60)
        val id = actions.claim(t, p, "Google-Apps", "admin@x.test", p.decidedAt, claimedAt)!!
        runner.runDue()
        val record = actions.find(t, id)!!
        assertThat(record.outcome).isEqualTo(ActionOutcome.UNKNOWN_OUTCOME)
        assertThat(record.reason).isEqualTo("CLAIM_TIMED_OUT")
        val after = proposals.find(t, p.id)!!
        assertThat(after.state).isEqualTo(ProposalState.APPROVED)
        assertThat(after.holdReason).isEqualTo(HoldReason.UNKNOWN_OUTCOME)
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `the sweep queues each tenant on the action thread and executes nothing itself`() {
        val (t, p) = approvedRelease("queued")
        val queued = mutableListOf<Runnable>()
        val recording = TaskExecutor { queued += it }
        val sweeping = ActionRunner(props, executor, proposals, actions, recording)
        val tenantsQueued = sweeping.runDue()
        assertThat(tenantsQueued).isGreaterThanOrEqualTo(1)
        assertThat(queued).hasSize(tenantsQueued)
        assertThat(writer.calls).describedAs("the scheduler thread made no Google call").isEmpty()
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.APPROVED)
        queued.forEach { it.run() }
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.EXECUTED)
    }
}
