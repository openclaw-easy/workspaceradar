package com.licencereclaim.agent

import com.licencereclaim.persistence.Tenant
import com.licencereclaim.savings.PlanType
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

/** Why a schedule window ends where it does (scheduled actions spec §8, `latestReason`). */
enum class LatestReason { RENEWAL, NINETY_DAYS, YEAR }

/** The dates an approval may be scheduled for, both ends included (spec §1.3). */
data class ScheduleWindow(val earliest: LocalDate, val latest: LocalDate, val latestReason: LatestReason) {
    fun contains(date: LocalDate): Boolean = !date.isBefore(earliest) && !date.isAfter(latest)
}

/**
 * Scheduled approved actions (docs/superpowers/specs/2026-11-21-scheduled-actions-design.md): which dates may be chosen, when a
 * date is due and until when it may still run, and whether the plan it was approved under still holds. Pure: every time comes
 * in as an argument, the tenant's own date ([today]) is computed from it, and nothing here reads a clock.
 */
object ScheduleRules {
    /** Ruling 603: due at 06:00 local, before the working day and outside the night-time clock changes. */
    val DUE_TIME: LocalTime = LocalTime.of(6, 0)
    /** Ruling 606: a schedule may still run up to 72 absolute hours after it was due, never later. */
    val RUN_WINDOW: Duration = Duration.ofHours(72)
    /** Spec §1.3: the executor's daily rate; a 51st on one date would be held past its day. */
    const val MAX_PER_DATE = ActionRules.MAX_PER_DAY
    /** Spec §1.3: the 200-row page Home and Activity read (rulings 69, 75). */
    const val MAX_WAITING = 200
    /** Spec §1.3: the latest date on any plan but an annual one with a renewal date ahead. */
    const val DEFAULT_DAYS = 90L
    /** Spec §1.3: bounds a wrong declared renewal date. */
    const val MAX_DAYS = 366L
    /** Spec §2: "the week before renewal". */
    const val BEFORE_RENEWAL_DAYS = 7L

    /** The tenant's local date at [now]: what "today" means for its window. */
    fun today(tenant: Tenant, now: Instant): LocalDate = now.atZone(tenant.timeZone).toLocalDate()

    /**
     * Spec §1.3 (ruling 605): from tomorrow; to the day before an annual renewal that is after tomorrow, else 90 days out;
     * never more than 366 days out. Null (ruling 643) on an annual plan whose declared renewal date has passed or is tomorrow:
     * no date is left before it, and the plan is not Flexible, so no 90 days either; the admin updates the date in Settings.
     */
    fun window(tenant: Tenant, today: LocalDate): ScheduleWindow? {
        val earliest = today.plusDays(1)
        val cap = today.plusDays(MAX_DAYS)
        val annual = tenant.planType == PlanType.ANNUAL_COMMITMENT
        if (annual && tenant.renewalDate?.isAfter(earliest) == false) return null
        val renewal = tenant.renewalDate?.takeIf { annual }
        return when {
            renewal == null -> ScheduleWindow(earliest, today.plusDays(DEFAULT_DAYS), LatestReason.NINETY_DAYS)
            renewal.minusDays(1).isAfter(cap) -> ScheduleWindow(earliest, cap, LatestReason.YEAR)
            else -> ScheduleWindow(earliest, renewal.minusDays(1), LatestReason.RENEWAL)
        }
    }

    /**
     * Spec §2: the renewal date − 7, offered only on an annual plan with a declared renewal date, for a figure realisable at
     * renewal, when that date is at least tomorrow and inside the window (ruling 626).
     */
    fun beforeRenewal(tenant: Tenant, today: LocalDate, realisable: Realisable): LocalDate? {
        if (tenant.planType != PlanType.ANNUAL_COMMITMENT || realisable != Realisable.AT_RENEWAL) return null
        val date = tenant.renewalDate?.minusDays(BEFORE_RENEWAL_DAYS) ?: return null
        return date.takeIf { window(tenant, today)?.contains(it) == true }
    }

    /**
     * The schedule for [date], decided at [now] (spec §1.2, §1.4): due at 06:00 in the tenant's zone (a gap moves it forward by
     * the gap's length, an overlap takes the earlier offset: `java.time`'s rule), runnable for 72 hours, and on an annual plan
     * whose renewal date is after [date], not from 00:00 local on that date. The plan and renewal date are snapshotted. The
     * caller has checked [date] against [window].
     */
    fun schedule(date: LocalDate, tenant: Tenant, now: Instant): Schedule {
        val zone = tenant.timeZone
        val due = ZonedDateTime.of(date, DUE_TIME, zone).toInstant()
        val window = due.plus(RUN_WINDOW)
        val renewal = tenant.renewalDate?.takeIf { tenant.planType == PlanType.ANNUAL_COMMITMENT && it.isAfter(date) }
        val runBy = renewal?.atStartOfDay(zone)?.toInstant()?.takeIf { it.isBefore(window) } ?: window
        return Schedule(date, zone, due, runBy, tenant.planType, tenant.renewalDate, now)
    }

    /** Spec §1.4: the proposal's usual lifetime, counted from the end of its window (ruling 7 then expires a missed row). */
    fun expiresAt(s: Schedule): Instant = s.runBy.plus(Duration.ofDays(ProposalRules.EXPIRES_AFTER_DAYS))

    /**
     * Spec §3.2 step 7 (ruling 609): the plan type is not the one scheduled under, or the plan is annual and its renewal date is
     * not the one scheduled under. A currency, price or zone change is not a plan change.
     */
    fun planChanged(s: Schedule, tenant: Tenant): Boolean =
        tenant.planType != s.plan || (tenant.planType == PlanType.ANNUAL_COMMITMENT && tenant.renewalDate != s.renewal)

    /** Spec §1.1 (ruling 601): a release or a suspension; never an undo (it should run now) or a review (no write). */
    fun schedulable(p: Proposal): Boolean =
        p.undoOfActionId == null && (p.kind == ProposalKind.RELEASE_LICENCE || p.kind == ProposalKind.SUSPEND_USER)
}
