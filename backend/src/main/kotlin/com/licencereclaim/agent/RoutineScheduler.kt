package com.licencereclaim.agent

import com.licencereclaim.billing.Entitlement
import com.licencereclaim.persistence.AgentRoutineRepository
import com.licencereclaim.persistence.Routine
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.savings.PlanType
import com.licencereclaim.scan.MonitoringScheduler
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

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
        val stale = isStale(job, now)
        // None of these speaks money from an old scan: left due until a fresh one, unless it has a fixed notice to send instead.
        if (stale && !speaksFromStaleScan(routine.kind)) return false
        val countdown = routine.kind == RoutineKind.RENEWAL_COUNTDOWN
        // A fresh scan is on its way (a plan just renewed): the briefing waits for it, rather than saying rescans have paused.
        // A renewal notice says no such thing and has a date to keep, so it does not wait.
        if (stale && !countdown && monitoring?.rescanIsComing(tenant.id, now) == true) return false
        // The sweep runs the weekly briefing first, so what it did today is already recorded. A stale notice has its own body, and is not held.
        if (countdown && !stale && heldForWeekly(routines.find(tenant.id, RoutineKind.WEEKLY_BRIEFING), local, tenant.renewalDate, tenant.timeZone)) return false
        val result = when {
            // The date and the step need no scan: a reminder is never lost to an old one, and it quotes nothing from it.
            stale && countdown -> composer.composeRenewalNotice(tenant, job, period, routine.recipient, local.toLocalDate(), stale = true)
            // A stale scan's figures are not this week's news: one notice per stale scan, then silence until a fresh one.
            stale -> composer.composePaused(tenant, job, routine.recipient)
            else -> composer.compose(tenant, job, routine.kind, period, routine.recipient, sample = false).let {
                // A fresh scan with no figure to quote: the notice says that, not that the scan is old.
                if (it == ComposeResult.NothingToSay && countdown) composer.composeRenewalNotice(tenant, job, period, routine.recipient, local.toLocalDate(), stale = false) else it
            }
        }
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

        /** Whether [job] is too old for a routine to quote; a scan with no start time is. */
        fun isStale(job: ScanJob, now: Instant) = job.startedAt?.isBefore(now.minus(STALE_AFTER)) != false

        /** The routines with a fixed notice for a stale scan. The others speak money, so they wait for a fresh one. */
        fun speaksFromStaleScan(kind: RoutineKind) = kind == RoutineKind.WEEKLY_BRIEFING || kind == RoutineKind.RENEWAL_COUNTDOWN

        /**
         * Whether a countdown due at [local] waits for the next day, because the weekly briefing, with nearly the same body,
         * opens or went today. It stays due and unmarked, so it goes the next day, under whichever threshold that day has.
         * Bounded so it is never lost: only the day the briefing opens (Monday) or a day it really went, so a briefing that
         * cannot go holds nothing for long, and never when the next day has no period, which is the renewal day itself.
         */
        fun heldForWeekly(weekly: Routine?, local: LocalDateTime, renewalDate: LocalDate?, zone: ZoneId): Boolean {
            if (weekly?.enabled != true) return false
            if (RoutineClock.periodKey(RoutineKind.RENEWAL_COUNTDOWN, local.plusDays(1), renewalDate) == null) return false
            val wentToday = weekly.lastRunAt?.atZone(zone)?.toLocalDate() == local.toLocalDate()
            val opensToday = local.dayOfWeek == DayOfWeek.MONDAY && RoutineClock.isDue(RoutineKind.WEEKLY_BRIEFING, local, weekly.lastPeriod, null)
            return wentToday || opensToday
        }

        /** A Flexible plan has nothing to renew, and an undeclared plan may not either: the countdown is for a declared commitment only. */
        fun hasRenewal(planType: PlanType) = planType == PlanType.ANNUAL_COMMITMENT
    }
}
