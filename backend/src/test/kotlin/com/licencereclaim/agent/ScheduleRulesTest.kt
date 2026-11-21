package com.licencereclaim.agent

import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID

/** Scheduled actions spec §1.2–§1.4, §2, §3.2 step 7; rulings 603, 605, 606, 608, 609. */
class ScheduleRulesTest {
    private val today = LocalDate.of(2026, 11, 21)
    private val now = Instant.parse("2026-11-21T10:00:00Z")
    private val berlin = ZoneId.of("Europe/Berlin")

    private fun tenant(plan: PlanType = PlanType.ANNUAL_COMMITMENT, renewal: LocalDate? = null, zone: ZoneId = berlin) =
        Tenant(UUID.randomUUID(), "C-1", "x.test", Currency.EUR, plan, renewal, timeZone = zone)

    @Test
    fun `the window starts tomorrow and ends the day before an annual renewal, or 90 days out, never past 366`() {
        fun w(plan: PlanType, renewal: LocalDate?) = ScheduleRules.window(tenant(plan, renewal), today)
        val renewal = LocalDate.of(2027, 6, 1)
        assertThat(w(PlanType.ANNUAL_COMMITMENT, renewal)).isEqualTo(ScheduleWindow(today.plusDays(1), renewal.minusDays(1), LatestReason.RENEWAL))
        assertThat(w(PlanType.ANNUAL_COMMITMENT, null)).describedAs("annual, no renewal date").isEqualTo(ScheduleWindow(today.plusDays(1), today.plusDays(90), LatestReason.NINETY_DAYS))
        assertThat(w(PlanType.FLEXIBLE, renewal)).describedAs("Flexible ignores a renewal date").isEqualTo(ScheduleWindow(today.plusDays(1), today.plusDays(90), LatestReason.NINETY_DAYS))
        assertThat(w(PlanType.UNKNOWN, renewal)).isEqualTo(ScheduleWindow(today.plusDays(1), today.plusDays(90), LatestReason.NINETY_DAYS))
        assertThat(w(PlanType.ANNUAL_COMMITMENT, today.minusDays(3))).describedAs("a renewal date already past").isEqualTo(ScheduleWindow(today.plusDays(1), today.plusDays(90), LatestReason.NINETY_DAYS))
        assertThat(w(PlanType.ANNUAL_COMMITMENT, today)).describedAs("renewal today").isEqualTo(ScheduleWindow(today.plusDays(1), today.plusDays(90), LatestReason.NINETY_DAYS))
        assertThat(w(PlanType.ANNUAL_COMMITMENT, today.plusDays(1))).describedAs("renewal tomorrow: no date before it is left").isEqualTo(ScheduleWindow(today.plusDays(1), today.plusDays(90), LatestReason.NINETY_DAYS))
        assertThat(w(PlanType.ANNUAL_COMMITMENT, today.plusDays(2))).describedAs("renewal in two days: tomorrow only").isEqualTo(ScheduleWindow(today.plusDays(1), today.plusDays(1), LatestReason.RENEWAL))
        assertThat(w(PlanType.ANNUAL_COMMITMENT, today.plusDays(500))).describedAs("a renewal date too far out").isEqualTo(ScheduleWindow(today.plusDays(1), today.plusDays(366), LatestReason.YEAR))
        assertThat(w(PlanType.ANNUAL_COMMITMENT, today.plusDays(367))).isEqualTo(ScheduleWindow(today.plusDays(1), today.plusDays(366), LatestReason.RENEWAL))

        val window = w(PlanType.FLEXIBLE, null)
        assertThat(window.contains(today)).describedAs("today is what Now means").isFalse()
        assertThat(window.contains(today.plusDays(1))).isTrue()
        assertThat(window.contains(today.plusDays(90))).isTrue()
        assertThat(window.contains(today.plusDays(91))).isFalse()
    }

    @Test
    fun `today is the tenant's own date`() {
        val lateEvening = Instant.parse("2026-11-21T23:30:00Z")
        assertThat(ScheduleRules.today(tenant(zone = berlin), lateEvening)).describedAs("00:30 in Berlin").isEqualTo(LocalDate.of(2026, 11, 22))
        assertThat(ScheduleRules.today(tenant(zone = ZoneId.of("America/New_York")), lateEvening)).isEqualTo(LocalDate.of(2026, 11, 21))
    }

    @Test
    fun `due at six in the morning in the tenant's zone, Europe-Berlin's clock-change Sundays included`() {
        val t = tenant(PlanType.FLEXIBLE)
        assertThat(ScheduleRules.schedule(LocalDate.of(2026, 12, 15), t, now).dueAt).isEqualTo(Instant.parse("2026-12-15T05:00:00Z"))
        assertThat(ScheduleRules.schedule(LocalDate.of(2027, 3, 28), t, now).dueAt).describedAs("spring forward at 02:00, CEST by 06:00").isEqualTo(Instant.parse("2027-03-28T04:00:00Z"))
        assertThat(ScheduleRules.schedule(LocalDate.of(2027, 10, 31), t, now).dueAt).describedAs("fall back at 03:00, CET by 06:00").isEqualTo(Instant.parse("2027-10-31T05:00:00Z"))
        val ny = tenant(PlanType.FLEXIBLE, zone = ZoneId.of("America/New_York"))
        assertThat(ScheduleRules.schedule(LocalDate.of(2027, 3, 14), ny, now).dueAt).isEqualTo(Instant.parse("2027-03-14T10:00:00Z"))
        val s = ScheduleRules.schedule(LocalDate.of(2026, 12, 15), t, now)
        assertThat(s.zone).isEqualTo(berlin)
        assertThat(s.scheduledFor).isEqualTo(LocalDate.of(2026, 12, 15))
        assertThat(s.scheduledAt).isEqualTo(now)
        assertThat(s.plan).isEqualTo(PlanType.FLEXIBLE)
        assertThat(ScheduleRules.DUE_TIME).isEqualTo(LocalTime.of(6, 0))
    }

    /**
     * Spec §1.2: for every zone the JDK knows, every date of the next two years. A date whose 06:00 falls in a gap or an overlap
     * is printed, and its fallback pinned: a gap moves 06:00 forward by the gap's length, an overlap takes the earlier offset.
     * Either way each date is one instant, later than the date before it, so the action runs once.
     */
    @Test
    fun `every zone's six o'clock on every date of the next two years is one instant, with the java-time fallback where it is not a plain one`() {
        val zones = ZoneId.getAvailableZoneIds().sorted().map(ZoneId::of)
        assertThat(zones).describedAs("guard the guard: the zone list was read").hasSizeGreaterThan(400)
        val unusual = mutableListOf<String>()
        var checked = 0
        zones.forEach { zone ->
            val t = tenant(PlanType.FLEXIBLE, zone = zone)
            var previous: Instant? = null
            var date = today
            while (date.isBefore(today.plusYears(2))) {
                val local = date.atTime(ScheduleRules.DUE_TIME)
                val due = ScheduleRules.schedule(date, t, now).dueAt
                val offsets = zone.rules.getValidOffsets(local)
                when (offsets.size) {
                    1 -> assertThat(due).describedAs("$zone $date").isEqualTo(local.atOffset(offsets.single()).toInstant())
                    0 -> {
                        val gap = zone.rules.getTransition(local)!!
                        assertThat(due).describedAs("$zone $date: a gap moves 06:00 forward by its length").isEqualTo(local.plus(gap.duration).atOffset(gap.offsetAfter).toInstant())
                        unusual += "$zone $date gap ${gap.duration}"
                    }
                    else -> {
                        val overlap = zone.rules.getTransition(local)!!
                        assertThat(due).describedAs("$zone $date: an overlap takes the earlier offset").isEqualTo(local.atOffset(overlap.offsetBefore).toInstant())
                        unusual += "$zone $date overlap ${overlap.duration}"
                    }
                }
                assertThat(due).describedAs("$zone $date is the instant ZonedDateTime gives").isEqualTo(ZonedDateTime.of(local, zone).toInstant())
                previous?.let { assertThat(due).describedAs("$zone $date after the day before").isAfter(it) }
                previous = due
                checked++
                date = date.plusDays(1)
            }
        }
        println("Scheduled actions, 06:00 in a clock change (spec §1.2): ${if (unusual.isEmpty()) "none" else unusual.joinToString("; ")}")
        assertThat(checked).isGreaterThan(zones.size * 700)
    }

    @Test
    fun `the run window is 72 hours, cut at midnight on an annual renewal that comes after the date`() {
        val flexible = ScheduleRules.schedule(LocalDate.of(2026, 12, 15), tenant(PlanType.FLEXIBLE, LocalDate.of(2026, 12, 16)), now)
        assertThat(flexible.runBy).describedAs("a Flexible renewal date cuts nothing").isEqualTo(flexible.dueAt.plus(Duration.ofHours(72)))
        assertThat(ScheduleRules.RUN_WINDOW).isEqualTo(Duration.ofHours(72))

        val renewal = LocalDate.of(2027, 6, 1)
        val dayBefore = ScheduleRules.schedule(LocalDate.of(2027, 5, 31), tenant(PlanType.ANNUAL_COMMITMENT, renewal), now)
        assertThat(dayBefore.dueAt).isEqualTo(Instant.parse("2027-05-31T04:00:00Z"))
        assertThat(dayBefore.runBy).describedAs("never on or after the renewal date").isEqualTo(Instant.parse("2027-05-31T22:00:00Z"))
        assertThat(dayBefore.renewal).isEqualTo(renewal)
        assertThat(dayBefore.plan).isEqualTo(PlanType.ANNUAL_COMMITMENT)

        val weekBefore = ScheduleRules.schedule(LocalDate.of(2027, 5, 25), tenant(PlanType.ANNUAL_COMMITMENT, renewal), now)
        assertThat(weekBefore.runBy).describedAs("the renewal is later than the 72 hours").isEqualTo(weekBefore.dueAt.plus(Duration.ofHours(72)))
        val onRenewal = ScheduleRules.schedule(renewal, tenant(PlanType.ANNUAL_COMMITMENT, renewal), now)
        assertThat(onRenewal.runBy).describedAs("a renewal not after the date cuts nothing").isEqualTo(onRenewal.dueAt.plus(Duration.ofHours(72)))

        assertThat(ScheduleRules.expiresAt(dayBefore)).describedAs("14 days after the window").isEqualTo(dayBefore.runBy.plus(Duration.ofDays(14)))
    }

    @Test
    fun `the week before renewal is offered only on an annual plan with a renewal date, a saving at renewal, and room before it`() {
        val renewal = LocalDate.of(2027, 6, 1)
        val annual = tenant(PlanType.ANNUAL_COMMITMENT, renewal)
        assertThat(ScheduleRules.beforeRenewal(annual, today, Realisable.AT_RENEWAL)).isEqualTo(LocalDate.of(2027, 5, 25))
        assertThat(ScheduleRules.beforeRenewal(tenant(PlanType.FLEXIBLE, renewal), today, Realisable.AT_RENEWAL)).describedAs("not annual").isNull()
        assertThat(ScheduleRules.beforeRenewal(tenant(PlanType.ANNUAL_COMMITMENT, null), today, Realisable.AT_RENEWAL)).describedAs("no renewal date").isNull()
        listOf(Realisable.NOW, Realisable.UNKNOWN_PLAN, Realisable.NONE).forEach {
            assertThat(ScheduleRules.beforeRenewal(annual, today, it)).describedAs("realisable $it").isNull()
        }
        assertThat(ScheduleRules.beforeRenewal(tenant(PlanType.ANNUAL_COMMITMENT, today.plusDays(8)), today, Realisable.AT_RENEWAL)).isEqualTo(today.plusDays(1))
        assertThat(ScheduleRules.beforeRenewal(tenant(PlanType.ANNUAL_COMMITMENT, today.plusDays(7)), today, Realisable.AT_RENEWAL)).describedAs("renewal − 7 is today").isNull()
        assertThat(ScheduleRules.beforeRenewal(tenant(PlanType.ANNUAL_COMMITMENT, today.plusDays(400)), today, Realisable.AT_RENEWAL))
            .describedAs("past the window's 366 days (ruling 626)").isNull()
    }

    @Test
    fun `a plan type change holds, so does an annual renewal date change, and nothing else does`() {
        val renewal = LocalDate.of(2027, 6, 1)
        val annual = tenant(PlanType.ANNUAL_COMMITMENT, renewal)
        val s = ScheduleRules.schedule(LocalDate.of(2027, 5, 25), annual, now)
        assertThat(ScheduleRules.planChanged(s, annual)).isFalse()
        assertThat(ScheduleRules.planChanged(s, annual.copy(currency = Currency.USD))).describedAs("a currency change").isFalse()
        assertThat(ScheduleRules.planChanged(s, annual.copy(planType = PlanType.FLEXIBLE))).isTrue()
        assertThat(ScheduleRules.planChanged(s, annual.copy(renewalDate = renewal.plusDays(1)))).isTrue()
        assertThat(ScheduleRules.planChanged(s, annual.copy(renewalDate = null))).isTrue()
        assertThat(ScheduleRules.planChanged(s, annual.copy(timeZone = ZoneId.of("UTC")))).describedAs("a zone change (ruling 604)").isFalse()
        val flexible = tenant(PlanType.FLEXIBLE, renewal)
        val f = ScheduleRules.schedule(LocalDate.of(2026, 12, 15), flexible, now)
        assertThat(ScheduleRules.planChanged(f, flexible.copy(renewalDate = null))).describedAs("a Flexible renewal date").isFalse()
        assertThat(ScheduleRules.planChanged(f, flexible.copy(planType = PlanType.UNKNOWN))).isTrue()
    }

    @Test
    fun `only a release or a suspension the admin approves can be scheduled, never an undo or a review`() {
        fun p(kind: ProposalKind, undo: UUID? = null) = Proposal(
            UUID.randomUUID(), UUID.randomUUID(), kind, SubjectType.SEAT, UUID.randomUUID(), null, "k", emptyList(), null, null, null,
            Realisable.NONE, "x", null, ProposalState.PROPOSED, CreatedVia.RULES, now, now, null, null, null, null, null, null, undoOfActionId = undo,
        )
        assertThat(ScheduleRules.schedulable(p(ProposalKind.RELEASE_LICENCE))).isTrue()
        assertThat(ScheduleRules.schedulable(p(ProposalKind.SUSPEND_USER))).isTrue()
        assertThat(ScheduleRules.schedulable(p(ProposalKind.REVIEW))).isFalse()
        assertThat(ScheduleRules.schedulable(p(ProposalKind.REASSIGN_LICENCE, UUID.randomUUID()))).isFalse()
        assertThat(ScheduleRules.schedulable(p(ProposalKind.UNSUSPEND_USER, UUID.randomUUID()))).isFalse()
        assertThat(ScheduleRules.schedulable(p(ProposalKind.RELEASE_LICENCE, UUID.randomUUID()))).describedAs("anything that undoes").isFalse()
        assertThat(ScheduleRules.MAX_PER_DATE).isEqualTo(ActionRules.MAX_PER_DAY)
        assertThat(ScheduleRules.MAX_WAITING).isEqualTo(200)
    }
}
