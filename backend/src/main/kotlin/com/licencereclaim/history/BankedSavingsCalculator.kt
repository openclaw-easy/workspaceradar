package com.licencereclaim.history

import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.PlanType
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** When removing a licence actually lowers the bill (CLAUDE.md §6 risk 1). */
enum class BankedRealisation {
    /** Flexible plan: the bill drops the month the licence goes. */
    NOW,

    /** Annual commitment: the seat stays paid for until the plan renews. */
    AT_RENEWAL,

    /** The admin hasn't declared a plan, so we don't know which of the two applies. */
    DEPENDS_ON_PLAN,
}

/**
 * What the licences released since the first scan are worth (docs/FEATURES.md, Batch 4 feature 2,
 * "savings banked"). Amounts are in the tenant's minor currency units, like [ReleasedLicence].
 */
data class BankedSavings(
    val realisation: BankedRealisation,
    val count: Int,
    val unpricedCount: Int,
    /** Sum of the priced releases' monthly cost; null when none is priced (never a fake zero). */
    val monthlyMinor: Long?,
    /** [monthlyMinor] split by price provenance (Rule 3: a mixed total stays traceable). */
    val monthlyByProvenance: Map<PriceProvenance, Long>,
    /**
     * An estimate of what has been saved up to today: each priced release's monthly cost, prorated
     * by the days it has counted for. Null when it cannot be known honestly: no priced release,
     * an undeclared plan, or an annual plan with no renewal date.
     */
    val accruedMinor: Long?,
    /** The earliest day any priced release started counting; null when none has yet. */
    val countingFrom: LocalDate?,
    /** Annual plans: the next renewal at which a release still waiting starts counting. */
    val nextEffectiveOn: LocalDate?,
)

/**
 * Pure. Turns the released licences into the "saved with WorkspaceRadar" figure, qualified by the
 * declared plan the same way [com.licencereclaim.savings.SavingsEngine] qualifies the savings:
 * a flexible plan saves from the release day; an annual plan only from the first renewal on or
 * after it, so nothing is claimed for a seat the contract still pays for.
 *
 * Release days are calendar days in the business zone ([com.licencereclaim.config.BusinessCalendar]),
 * because they are compared with the renewal date the admin typed.
 */
class BankedSavingsCalculator(private val zone: ZoneId) {

    fun calculate(
        released: List<ReleasedLicence>,
        planType: PlanType,
        renewalDate: LocalDate?,
        today: LocalDate,
    ): BankedSavings {
        val priced = released.filter { it.monthlyMinor != null }
        val realisation = when (planType) {
            PlanType.FLEXIBLE -> BankedRealisation.NOW
            PlanType.ANNUAL_COMMITMENT -> BankedRealisation.AT_RENEWAL
            PlanType.UNKNOWN -> BankedRealisation.DEPENDS_ON_PLAN
        }

        // When each priced release starts lowering the bill; null when that can't be known.
        val starts: List<Pair<Long, LocalDate>>? = when (planType) {
            PlanType.FLEXIBLE -> priced.map { it.monthlyMinor!! to releaseDay(it) }
            PlanType.ANNUAL_COMMITMENT -> renewalDate?.let { renewal ->
                priced.map { it.monthlyMinor!! to firstRenewalOnOrAfter(renewal, releaseDay(it)) }
            }
            PlanType.UNKNOWN -> null
        }
        val counting = starts?.filter { (_, start) -> !start.isAfter(today) }

        return BankedSavings(
            realisation = realisation,
            count = released.size,
            unpricedCount = released.size - priced.size,
            monthlyMinor = priced.takeIf { it.isNotEmpty() }?.sumOf { it.monthlyMinor!! },
            monthlyByProvenance = priced.groupBy { it.provenance }.mapValues { (_, rs) -> rs.sumOf { it.monthlyMinor!! } },
            accruedMinor = counting?.takeIf { priced.isNotEmpty() }
                ?.sumOf { (monthly, start) -> prorate(monthly, ChronoUnit.DAYS.between(start, today)) },
            countingFrom = counting?.minOfOrNull { it.second },
            nextEffectiveOn = starts?.map { it.second }?.filter { it.isAfter(today) }?.minOrNull(),
        )
    }

    private fun releaseDay(r: ReleasedLicence): LocalDate = r.releasedBy.atZone(zone).toLocalDate()

    /**
     * The renewal anniversary on or after [day]. A release before the declared renewal waits for
     * that renewal, however far off: an earlier anniversary would precede the commitment's end.
     * `plusYears` clamps 29 February to the 28th.
     */
    private fun firstRenewalOnOrAfter(renewal: LocalDate, day: LocalDate): LocalDate {
        if (!day.isAfter(renewal)) return renewal
        var years = (day.year - renewal.year).toLong() - 1
        while (renewal.plusYears(years).isBefore(day)) years++
        return renewal.plusYears(years)
    }

    /** monthly × days ÷ (365.25 / 12), floored: an estimate never rounds itself up. */
    private fun prorate(monthlyMinor: Long, days: Long): Long = monthlyMinor * days * 48 / 1461
}
