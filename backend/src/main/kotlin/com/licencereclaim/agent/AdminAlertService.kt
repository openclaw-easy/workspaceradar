package com.licencereclaim.agent

import com.licencereclaim.adminlog.AdminLogAlerts
import com.licencereclaim.adminlog.AdminLogPollProperties
import com.licencereclaim.billing.Entitlement
import com.licencereclaim.insight.WrittenBy
import com.licencereclaim.persistence.AdminLogRepository
import com.licencereclaim.persistence.AgentMessageRepository
import com.licencereclaim.persistence.AgentRoutineRepository
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.Tenant
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.util.UUID

/**
 * Admin-log poll spec (2026-11-21) §4.3: queues the same-day security alert after a tenant's daily read. Template only, counts
 * only. The routine's rules are the weekly's (ruling 869): on only by the admin, paid, to the routine's recipient; the sender
 * checks it again at send time. At most one a day (the message's period is the tenant-zone date) and each event in at most one
 * alert (`alerted_on`, set in the same transaction as the enqueue, ruling 874).
 */
@Component
class AdminAlertService(
    private val agent: AgentProperties,
    private val poll: AdminLogPollProperties,
    private val routines: AgentRoutineRepository,
    private val messages: AgentMessageRepository,
    private val adminLogs: AdminLogRepository,
    private val seats: SeatRepository,
    private val composer: BriefingComposer,
    private val entitlement: Entitlement,
    txManager: ObjectProvider<PlatformTransactionManager>,
) {
    private val tx: TransactionTemplate? = txManager.ifAvailable?.let(::TransactionTemplate)

    /** Queues the alert for [tenant] at [now] when one is due; the new message's id, or null when none was queued. */
    fun maybeAlert(tenant: Tenant, now: Instant, scanJobId: UUID?): UUID? {
        if (!agent.enabled || !poll.enabled) return null
        val routine = routines.find(tenant.id, RoutineKind.ADMIN_ALERT)?.takeIf { it.enabled } ?: return null
        if (!entitlement.isPaid(tenant)) return null
        val day = now.atZone(tenant.timeZone).toLocalDate()
        val candidates = adminLogs.alertCandidates(tenant.id, AdminLogAlerts.NAMES, now.minus(AdminLogAlerts.WINDOW), now)
        if (candidates.isEmpty()) return null
        val facts = AdminLogAlerts.facts(tenant.primaryDomain, day, candidates, seats.adminSeatIds(tenant.id))
        if (facts.empty) return null
        val to = routine.recipient.trim().lowercase()
        val security = agent.appBaseUrl.trimEnd('/') + "/security"
        val email = BriefingEmail.adminAlert(facts, composer.emailLinks(tenant.id, to), security, agent.agentName, to)
        val write = {
            messages.enqueue(
                tenantId = tenant.id, routineKind = RoutineKind.ADMIN_ALERT, periodKey = day.toString(), scanJobId = scanJobId, recipient = to,
                messageId = "<${UUID.randomUUID()}@${agent.from.substringAfter('@').ifBlank { "agent.invalid" }}>",
                subject = email.subject, facts = facts, text = email.text, html = email.html,
                writtenBy = WrittenBy.TEMPLATE, proposalIds = emptyList(), sample = false,
                // The read's own time, so the sender's 24 hours (ruling 876) count from the check on the app's clock.
                createdAt = now,
            )?.also {
                adminLogs.markAlerted(tenant.id, facts.eventKeys, day)
                routines.markRun(tenant.id, RoutineKind.ADMIN_ALERT, day.toString(), now)
            }
        }
        // One transaction when there is one: a conflicting enqueue (null) must not run the write a second time outside it.
        return if (tx != null) tx.execute { write() } else write()
    }
}
