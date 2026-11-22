package com.licencereclaim.agent

import com.licencereclaim.config.FeatureGates
import com.licencereclaim.persistence.ActionRepository
import com.licencereclaim.persistence.DataTransferRepository
import com.licencereclaim.persistence.TenantRepository
import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Data transfer spec (2026-11-21) §4.4, ruling 1063: a light poll, not the weekly scan, says where each requested transfer
 * stands, so the leaver checklist and Activity move from requested to completed within minutes of Google saying so. Every two
 * minutes it asks the [ActionExecutor], the only caller of Google's transfer endpoints, to read the transfers that are due
 * ([DataTransferRules.nextCheck]), to rebuild a row whose update was lost, and to settle any unknown request from the transfer
 * list ([ActionExecutor.settleUnknownTransfers]). Reads only. With approvals off, or the feature on for no tenant, it does nothing
 * (N-9); each tenant's own gate is the executor's to answer.
 *
 * Ruling 1094 (I-1), as ruling 883 for the admin-log poll: the reads run on the poll's own thread, never on the scheduler thread
 * every `@Scheduled` sweep shares (the action sweep and reaper, the email sender, the routines), and a round stops starting reads
 * once [ROUND_BUDGET] is spent; the rest wait for the next round. A round still running when the next tick comes is not doubled.
 */
@Component
class DataTransferPoller(
    private val props: AgentProperties,
    private val gates: FeatureGates,
    private val transfers: DataTransferRepository,
    private val actions: ActionRepository,
    private val tenants: TenantRepository,
    private val executor: ActionExecutor,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val log = LoggerFactory.getLogger(DataTransferPoller::class.java)
    private val thread: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, THREAD_NAME).apply { isDaemon = true } }
    private val running = AtomicBoolean(false)
    @Volatile private var stopped = false

    @Scheduled(fixedDelayString = "\${agent.transfer-poll-interval-ms:120000}", initialDelayString = "\${agent.transfer-poll-interval-ms:120000}")
    fun poll() {
        submitRound()
    }

    /** Hands one round to the poll's own thread and returns at once; false when it is off or a round is still running. */
    fun submitRound(): Boolean {
        if (!gates.dataTransferAnywhere() || !running.compareAndSet(false, true)) return false
        try {
            thread.execute {
                try {
                    runDue()
                } catch (e: Exception) {
                    log.error("transfer poll failed: {}", e.javaClass.simpleName)
                } finally {
                    running.set(false)
                }
            }
        } catch (e: RejectedExecutionException) {
            running.set(false)
            return false
        }
        return true
    }

    /** A round handed to the poll's thread has not finished yet. */
    val polling: Boolean get() = running.get()

    @PreDestroy
    fun stop() {
        stopped = true
        thread.shutdownNow()
    }

    /**
     * One round, on the caller's thread: each tenant with a status due, a row to rebuild, or an unknown request old enough to settle,
     * until [budget] is spent. Returns how many tenants were read.
     */
    fun runDue(budget: Duration = ROUND_BUDGET): Int {
        if (!props.actionsEnabled || !gates.dataTransferAnywhere()) return 0
        val start = clock.instant()
        val withinBudget = { !stopped && !Thread.currentThread().isInterrupted && Duration.between(start, clock.instant()) < budget }
        val due = (transfers.tenantsDue(start) + transfers.tenantsWithLostUpdates() +
            actions.tenantsWithUnknownTransfers(start.minus(DataTransferRules.SETTLE_AFTER)) +
            transfers.tenantsWithStale(start.minus(DataTransferRules.UNRESOLVED_AFTER))).distinct()
        var read = 0
        for (id in due) {
            if (!withinBudget()) {
                log.info("transfer poll: round budget spent, {} tenant(s) left for the next round", due.size - read)
                break
            }
            val tenant = tenants.find(id) ?: continue
            try {
                executor.settleUnknownTransfers(tenant, withinBudget)
                executor.refreshTransfers(tenant, withinBudget = withinBudget)
                // Ruling 1100: last, so a final answer read this round wins over closing it unresolved.
                executor.closeStaleTransfers(tenant)
                read++
            } catch (e: Exception) {
                log.warn("tenant {}: transfer poll failed: {}", id, e.javaClass.simpleName)
            }
        }
        return read
    }

    companion object {
        const val THREAD_NAME = "transfer-poll"
        /** A round starts no new read after this long; one read's own worst case (270 s) may run past it. */
        val ROUND_BUDGET: Duration = Duration.ofMinutes(5)
    }
}
