package com.licencereclaim.agent

import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.ActionRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.ProposalRepository
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.task.TaskExecutor
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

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

    /**
     * A claim reads the row, then inserts, under the tenant lock. A reap landing between the two frees the unique slot the
     * insert relies on after the read saw no unknown outcome, and a write that may have landed is sent again. Seen once for
     * real: two DELETEs of one licence with a sweep beside `ActionExecutorTest`. So the reap takes the same lock.
     */
    @Test
    fun `a reap waits for the tenant lock, so it can never land inside a claim`() {
        val (t, p) = approvedRelease("locked")
        val id = actions.claim(t, p, "Google-Apps", "admin@x.test", p.decidedAt, Instant.now().minus(ActionRules.CLAIM_TIMEOUT).minusSeconds(60))!!
        val lockHeld = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder = CompletableFuture.runAsync { jobs.inTenantLock(t) { lockHeld.countDown(); release.await(30, TimeUnit.SECONDS) } }
        lockHeld.await(10, TimeUnit.SECONDS)
        val reap = CompletableFuture.supplyAsync { runner.reap(Instant.now()) }
        assertThatThrownBy { reap.get(1, TimeUnit.SECONDS) }.isInstanceOf(TimeoutException::class.java)
        assertThat(actions.find(t, id)!!.outcome).describedAs("nothing changes under a claim").isEqualTo(ActionOutcome.RUNNING)
        release.countDown()
        holder.get(10, TimeUnit.SECONDS)
        assertThat(reap.get(10, TimeUnit.SECONDS)).isEqualTo(1)
        assertThat(actions.find(t, id)!!.outcome).isEqualTo(ActionOutcome.UNKNOWN_OUTCOME)
    }

    @Test
    fun `the sweep queues each tenant on the action thread and executes nothing itself`() {
        val (t, p) = approvedRelease("queued")
        val queued = mutableListOf<Runnable>()
        val recording = TaskExecutor { queued += it }
        val sweeping = ActionRunner(props, executor, proposals, actions, jobs, recording)
        val tenantsQueued = sweeping.runDue()
        assertThat(tenantsQueued).isGreaterThanOrEqualTo(1)
        assertThat(queued).hasSize(tenantsQueued)
        assertThat(writer.calls).describedAs("the scheduler thread made no Google call").isEmpty()
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.APPROVED)
        queued.forEach { it.run() }
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.EXECUTED)
    }
}
