package com.licencereclaim.agent

import com.licencereclaim.persistence.ActionRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.ScanJobRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.core.task.TaskExecutor
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant
import java.util.UUID
import java.util.concurrent.RejectedExecutionException

/**
 * Runs approvals: right after a click ([runSoon]) and on a sweep that also catches what a restart
 * interrupted. A claim older than [ActionRules.CLAIM_TIMEOUT] is reaped as UNKNOWN_OUTCOME: the
 * process that held it died mid-call, and nobody knows whether the write left (spec §4.3).
 */
@Component
class ActionRunner(
    private val props: AgentProperties,
    private val executor: ActionExecutor,
    private val proposals: ProposalRepository,
    private val actions: ActionRepository,
    private val jobs: ScanJobRepository,
    @Qualifier(ActionConfig.BEAN_NAME) private val pool: TaskExecutor,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val log = LoggerFactory.getLogger(ActionRunner::class.java)

    fun runSoon(tenantId: UUID) {
        if (!props.actionsEnabled) return
        try {
            pool.execute { runCatching { executor.runPending(tenantId) }.onFailure { log.warn("actions for tenant {} failed: {}", tenantId, it.javaClass.simpleName) } }
        } catch (e: RejectedExecutionException) {
            log.warn("action queue full; tenant {} waits for the sweep", tenantId)
        }
    }

    @Scheduled(fixedDelayString = "\${agent.action-sweep-interval-ms:60000}", initialDelayString = "\${agent.action-sweep-interval-ms:60000}")
    fun sweep() {
        if (!props.actionsEnabled) return
        runCatching { runDue() }.onFailure { log.error("action sweep failed: {} at {}", it.javaClass.simpleName, it.stackTrace.firstOrNull()) }
    }

    /** Reaps dead claims, then queues every tenant with something approved and unheld. Returns how many tenants were queued. */
    fun runDue(): Int {
        val now = clock.instant()
        reap(now)
        // Ruling 1101 (R-2): a lapsed transfer approval is expired within the minute, never left to the weekly scan: the runner's own
        // query leaves out a lapsed row, so nothing else would reach it.
        proposals.tenantsWithLapsedTransfers(now).forEach { t ->
            runCatching { jobs.inTenantLock(t) { proposals.expireLapsedTransfers(t, now) } }
                .onFailure { log.warn("tenant {}: expiring lapsed transfers failed: {}", t, it.javaClass.simpleName) }
        }
        // Every execution goes through the one action thread, so a tenant's approvals stay sequential and the scheduler thread stays free.
        val tenants = proposals.tenantsWithPendingApprovals(now)
        tenants.forEach(::runSoon)
        return tenants.size
    }

    /**
     * Marks every claim older than its kind's timeout ([ActionRules.claimTimeout]) at [now] UNKNOWN_OUTCOME and holds its proposal, both in the
     * one statement of [ActionRepository.reapStaleClaims], so a reaper that dies midway leaves nothing to run again. Returns how many.
     *
     * Under the tenant lock, as the claim is: a claim reads that nothing is unknown, then inserts, and a reap landing between the
     * two frees the unique slot the insert relies on, so a write that may have landed would go out again (ruling 78).
     */
    fun reap(now: Instant): Int {
        val olderThan = now.minus(ActionRules.CLAIM_TIMEOUT)
        val transferOlderThan = now.minus(ActionRules.TRANSFER_CLAIM_TIMEOUT)
        return actions.tenantsWithStaleClaims(olderThan).sumOf { tenant ->
            val reaped = jobs.inTenantLock(tenant) { actions.reapStaleClaims(tenant, olderThan, now, transferOlderThan) }
            reaped.forEach { (tenantId, proposalId, held) ->
                if (held) log.warn("tenant {}: action on proposal {} timed out mid-call; marked unknown and held", tenantId, proposalId)
                else log.warn("tenant {}: action on proposal {} timed out mid-call; marked unknown (the proposal had left APPROVED, nothing to hold)", tenantId, proposalId)
            }
            reaped.size
        }
    }
}
