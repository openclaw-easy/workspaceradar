package com.licencereclaim.agent

import com.licencereclaim.persistence.ActionRepository
import com.licencereclaim.persistence.DataTransferRepository
import com.licencereclaim.persistence.TenantRepository
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock

/**
 * Data transfer spec (2026-11-21) §4.4, ruling 1063: a light poll, not the weekly scan, says where each requested transfer
 * stands, so the leaver checklist and Activity move from requested to completed within minutes of Google saying so. Every two
 * minutes it asks the [ActionExecutor], the only caller of Google's transfer endpoints, to read the transfers that are due
 * ([DataTransferRules.nextCheck]) and to settle any unknown request from the transfer list ([ActionExecutor.settleUnknownTransfers]).
 * Reads only. With approvals off it does nothing; each tenant's own gate is the executor's to answer.
 */
@Component
class DataTransferPoller(
    private val props: AgentProperties,
    private val transfers: DataTransferRepository,
    private val actions: ActionRepository,
    private val tenants: TenantRepository,
    private val executor: ActionExecutor,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val log = LoggerFactory.getLogger(DataTransferPoller::class.java)

    @Scheduled(fixedDelayString = "\${agent.transfer-poll-interval-ms:120000}", initialDelayString = "\${agent.transfer-poll-interval-ms:120000}")
    fun poll() {
        if (!props.actionsEnabled) return
        runCatching { runDue() }.onFailure { log.error("transfer poll failed: {}", it.javaClass.simpleName) }
    }

    /** One round: each tenant with a status due, or an unknown request old enough to settle. Returns how many tenants were read. */
    fun runDue(): Int {
        if (!props.actionsEnabled) return 0
        val now = clock.instant()
        val due = (transfers.tenantsDue(now) + actions.tenantsWithUnknownTransfers(now.minus(DataTransferRules.SETTLE_AFTER))).distinct()
        var read = 0
        for (id in due) {
            val tenant = tenants.find(id) ?: continue
            try {
                executor.settleUnknownTransfers(tenant)
                executor.refreshTransfers(tenant)
                read++
            } catch (e: Exception) {
                log.warn("tenant {}: transfer poll failed: {}", id, e.javaClass.simpleName)
            }
        }
        return read
    }
}
