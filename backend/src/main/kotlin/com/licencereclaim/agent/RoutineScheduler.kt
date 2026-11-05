package com.licencereclaim.agent

import com.licencereclaim.billing.Entitlement
import com.licencereclaim.persistence.AgentRoutineRepository
import com.licencereclaim.persistence.Routine
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.savings.PlanType
import com.licencereclaim.scan.MonitoringScheduler
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.LocalDateTime

/**
 * The calendar routines (spec §2.4): every [sweep] queues what is due for each enabled routine of
 * a paid tenant, at the tenant's own local time. A period is queued at most once however often
 * this sweeps: [RoutineClock]'s key is unique per (tenant, routine) in `agent_message`, so two
 * instances sweeping at once still queue one message (Review Focus 3). One tenant failing never
 * stops the sweep for the rest.
 */
@Component
class RoutineScheduler(
    private val props: AgentProperties,
    private val routines: AgentRoutineRepository,
    private val tenants: TenantRepository,
    private val jobs: ScanJobRepository,
    private val composer: BriefingComposer,
    /** Routines are paid (spec §2.4); only the sample briefing is free. */
    private val entitlement: Entitlement = Entitlement.EVERYONE,
    private val monitoring: MonitoringScheduler? = null,
) {
    private val log = LoggerFactory.getLogger(RoutineScheduler::class.java)

    @Scheduled(fixedDelayString = "\${agent.sweep-interval-ms:900000}", initialDelayString = "\${agent.sweep-interval-ms:900000}")
    fun sweep() {
        runCatching { runDue(Instant.now()) }
            .onFailure { log.error("agent routine sweep failed: {} at {}", it.javaClass.simpleName, it.stackTrace.firstOrNull()) }
    }

    /** Queues every routine message due at [now]; returns how many were queued. */
    fun runDue(now: Instant): Int {
        if (!props.enabled) return 0
        return SCHEDULED.sumOf { kind -> routines.enabledOfKind(kind).count { runOne(it, now) } }
    }

    private fun runOne(routine: Routine, now: Instant): Boolean = try {
        queue(routine, now)
    } catch (e: Exception) {
        // Type and place only: a Postgres error repeats the values it was writing, the recipient among them.
        log.warn("routine {} for tenant {} failed: {} at {}", routine.kind, routine.tenantId, e.javaClass.simpleName, e.stackTrace.firstOrNull())
        false
    }

    private fun queue(routine: Routine, now: Instant): Boolean {
        val tenant = tenants.find(routine.tenantId) ?: return false
        val local = LocalDateTime.ofInstant(now, tenant.timeZone)
        if (!RoutineClock.isDue(routine.kind, local, routine.lastPeriod, tenant.renewalDate)) return false
        if (!entitlement.isPaid(tenant)) return false
        // The plan can change while the routine stays on; RoutineSwitch then says nothing is being sent, and nothing is.
        if (routine.kind == RoutineKind.RENEWAL_COUNTDOWN && !hasRenewal(tenant.planType)) return false
        val job = jobs.latestFinished(tenant.id) ?: return false
        val period = RoutineClock.periodKey(routine.kind, local, tenant.renewalDate) ?: return false
        val stale = job.startedAt?.isBefore(now.minus(STALE_AFTER)) != false
        // No routine but the weekly briefing has a notice to send instead, and none speaks money from an old scan: left due until a fresh one.
        if (stale && routine.kind != RoutineKind.WEEKLY_BRIEFING) return false
        // A fresh scan is on its way (a plan just renewed): the briefing waits for it, rather than saying rescans have paused.
        if (stale && monitoring?.rescanIsComing(tenant.id, now) == true) return false
        // A stale scan's figures are not this week's news: one notice per stale scan, then silence until a fresh one.
        val result = if (stale) composer.composePaused(tenant, job, routine.recipient)
        else composer.compose(tenant, job, routine.kind, period, routine.recipient, sample = false)
        return when (result) {
            is ComposeResult.Queued -> { routines.markRun(tenant.id, routine.kind, period, now); true }
            // The period (or the stale scan) already has its message: done either way.
            ComposeResult.AlreadyQueued -> { routines.markRun(tenant.id, routine.kind, period, now); false }
            // Nothing to speak from: left due, so the next sweep tries again.
            ComposeResult.NothingToSay -> false
        }
    }

    companion object {
        /** A routine speaks only from a scan this recent; weekly rescans run every 7 days. */
        val STALE_AFTER: java.time.Duration = java.time.Duration.ofDays(14)
        val SCHEDULED = listOf(RoutineKind.WEEKLY_BRIEFING, RoutineKind.MONTHLY_SAVINGS_STATEMENT, RoutineKind.RENEWAL_COUNTDOWN)

        /** A Flexible plan has nothing to renew, and an undeclared plan may not either: the countdown is for a declared commitment only. */
        fun hasRenewal(planType: PlanType) = planType == PlanType.ANNUAL_COMMITMENT
    }
}
