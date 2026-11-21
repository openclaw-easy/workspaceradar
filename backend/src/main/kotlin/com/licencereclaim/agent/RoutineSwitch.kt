package com.licencereclaim.agent

import com.licencereclaim.billing.Entitlement
import com.licencereclaim.persistence.AgentRoutineRepository
import com.licencereclaim.persistence.Routine
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.Tenant
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime

/** A routine as Settings and Home show it: absent rows filled with the default (off). */
data class RoutineStatus(
    val kind: RoutineKind,
    val enabled: Boolean,
    val recipient: String?,
    val lastRunAt: Instant?,
    val available: Boolean,
    val unavailableReason: String?,
    /** When the next email is expected; null when it follows a scan (CHANGES) or none is scheduled. */
    val nextRunAt: Instant?,
    /** On, with a period due now: the next sweep sends it, within [AgentProperties.sweepIntervalMs]. */
    val firstSendSoon: Boolean,
    val enabledVia: RoutineVia = RoutineVia.APP,
    /** When the stored row was last switched on; null with no row. */
    val enabledAt: Instant? = null,
)

sealed interface SwitchResult {
    data class Done(val status: RoutineStatus) : SwitchResult
    data class Refused(val reason: String) : SwitchResult
}

/**
 * Switches routines on and off for the app (spec §2.4) and says when each will next send. Switching
 * on just before the next period skips the current one's catch-up ([RoutineClock.periodToSkipOnEnable]);
 * otherwise the next sweep sends it at once, which the status reports as [RoutineStatus.firstSendSoon].
 */
@Component
class RoutineSwitch(
    private val props: AgentProperties,
    private val routines: AgentRoutineRepository,
    private val jobs: ScanJobRepository,
    private val entitlement: Entitlement = Entitlement.EVERYONE,
    private val clock: Clock = Clock.systemUTC(),
    /** Ruling 884: whether the audit scope the daily read needs is granted. Absent: not asked. */
    private val credentials: com.licencereclaim.persistence.CredentialRepository? = null,
) {
    fun statuses(tenant: Tenant): List<RoutineStatus> {
        val stored = routines.list(tenant.id).associateBy { it.kind }
        val latest = jobs.latestFinished(tenant.id)
        val now = clock.instant()
        return RoutineKind.entries.map { status(tenant, it, stored[it], stored[RoutineKind.WEEKLY_BRIEFING], latest, now) }
    }

    /** [sessionEmail] is who is signed in: an enabled routine is addressed to them, lower-cased. */
    fun set(tenant: Tenant, kind: RoutineKind, enabled: Boolean, sessionEmail: String?): SwitchResult {
        val now = clock.instant()
        if (enabled) {
            unavailableReason(tenant, kind, now)?.let { return SwitchResult.Refused(it) }
            val recipient = sessionEmail?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return SwitchResult.Refused(SIGN_IN_AGAIN)
            routines.set(tenant.id, kind, true, recipient, recipient, now)
            val stored = routines.find(tenant.id, kind)
            RoutineClock.periodToSkipOnEnable(kind, LocalDateTime.ofInstant(now, tenant.timeZone), stored?.lastPeriod, tenant.renewalDate)
                ?.let { routines.skipPeriod(tenant.id, kind, it) }
        } else {
            // Off keeps the stored recipient, so switching back on later reads the same address.
            routines.find(tenant.id, kind)?.let { routines.set(tenant.id, kind, false, it.recipient, sessionEmail?.trim()?.lowercase(), now) }
        }
        return SwitchResult.Done(status(tenant, kind, routines.find(tenant.id, kind), routines.find(tenant.id, RoutineKind.WEEKLY_BRIEFING), jobs.latestFinished(tenant.id), now))
    }

    /** Any stored weekly row, on or off: an admin's choice or an earlier upgrade. */
    fun hasWeeklyRow(tenant: Tenant): Boolean = routines.find(tenant.id, RoutineKind.WEEKLY_BRIEFING) != null

    /** Spec 2026-11-07 §1.1: on once, at the first paid subscription; never over an existing row (an explicit off wins). */
    fun enableOnUpgrade(tenant: Tenant, sessionEmail: String?): Boolean {
        val recipient = sessionEmail?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return false
        val now = clock.instant()
        if (unavailableReason(tenant, RoutineKind.WEEKLY_BRIEFING, now) != null) return false
        if (!routines.enableIfAbsent(tenant.id, RoutineKind.WEEKLY_BRIEFING, recipient, recipient, now, RoutineVia.UPGRADE)) return false
        val stored = routines.find(tenant.id, RoutineKind.WEEKLY_BRIEFING)
        RoutineClock.periodToSkipOnEnable(RoutineKind.WEEKLY_BRIEFING, LocalDateTime.ofInstant(now, tenant.timeZone), stored?.lastPeriod, tenant.renewalDate)
            ?.let { routines.skipPeriod(tenant.id, RoutineKind.WEEKLY_BRIEFING, it) }
        return true
    }

    private fun status(tenant: Tenant, kind: RoutineKind, routine: Routine?, weekly: Routine?, latest: ScanJob?, now: Instant): RoutineStatus {
        val reason = unavailableReason(tenant, kind, now)
        val on = routine?.enabled == true
        val local = LocalDateTime.ofInstant(now, tenant.timeZone)
        val lastPeriod = routine?.lastPeriod
        // Not available means the scheduler sends nothing, however due: no time may be promised.
        val due = on && reason == null && RoutineClock.isDue(kind, local, lastPeriod, tenant.renewalDate)
        // Sent at the next sweep only from a scan it may speak from, or with the fixed notice a stale one gets instead.
        val fresh = latest != null && !RoutineScheduler.isStale(latest, now)
        val held = due && fresh && kind == RoutineKind.RENEWAL_COUNTDOWN && RoutineScheduler.heldForWeekly(weekly, local, tenant.renewalDate, tenant.timeZone)
        val soon = due && !held && latest != null && (fresh || RoutineScheduler.speaksFromStaleScan(kind))
        val next = when {
            !on || reason != null -> null
            soon -> now.plus(Duration.ofMillis(props.sweepIntervalMs))
            held -> local.toLocalDate().plusDays(1).atTime(RoutineClock.SEND_FROM).atZone(tenant.timeZone).toInstant()
            due -> null // waiting for a scan it may speak from
            else -> RoutineClock.nextPeriodAfter(kind, local, lastPeriod, tenant.renewalDate)?.atZone(tenant.timeZone)?.toInstant()
        }
        return RoutineStatus(kind, on, routine?.recipient, routine?.lastRunAt, reason == null, reason, next, soon, routine?.via ?: RoutineVia.APP, routine?.enabledAt)
    }

    private fun unavailableReason(tenant: Tenant, kind: RoutineKind, now: Instant): String? = when {
        !entitlement.isPaid(tenant) -> PAID_FEATURE
        // Ruling 884: the alert follows the daily read, which runs only with weekly rescans on and the audit scope granted.
        kind == RoutineKind.ADMIN_ALERT && !tenant.monitoringEnabled -> WEEKLY_RESCANS_OFF
        kind == RoutineKind.ADMIN_ALERT && credentials != null &&
            com.licencereclaim.auth.OAuthScopes.AUDIT_READ !in credentials.grantedScopes(tenant.id) -> AUDIT_SCOPE_MISSING
        kind != RoutineKind.RENEWAL_COUNTDOWN -> null
        // Asked first: a date declared on another plan does not make a commitment to renew.
        !RoutineScheduler.hasRenewal(tenant.planType) -> NOT_ANNUAL
        tenant.renewalDate == null -> NO_RENEWAL_DATE
        tenant.renewalDate.isBefore(now.atZone(tenant.timeZone).toLocalDate()) -> RENEWAL_DATE_PASSED
        else -> null
    }

    companion object {
        const val SIGN_IN_AGAIN = "SIGN_IN_AGAIN"
        const val NOT_ANNUAL = "NOT_ANNUAL"
        const val NO_RENEWAL_DATE = "NO_RENEWAL_DATE"
        const val RENEWAL_DATE_PASSED = "RENEWAL_DATE_PASSED"
        const val PAID_FEATURE = "PAID_FEATURE"
        const val WEEKLY_RESCANS_OFF = "WEEKLY_RESCANS_OFF"
        const val AUDIT_SCOPE_MISSING = "AUDIT_SCOPE_MISSING"
    }
}
