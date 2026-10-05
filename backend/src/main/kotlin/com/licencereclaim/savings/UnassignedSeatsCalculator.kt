package com.licencereclaim.savings

import com.licencereclaim.pricing.PriceProvenance

/**
 * One SKU as the paid-but-unassigned check sees it: how many seats Google says are assigned
 * (MEASURED, from the licensing API), how many the admin says they pay for (ADMIN_DECLARED, from
 * their invoice; null when not declared), and the monthly price per seat it is costed at.
 */
data class SkuSeats(
    val skuId: String,
    val skuName: String,
    val assigned: Int,
    val committed: Int?,
    /** Per seat per month in the tenant's minor units; null when unpriced. */
    val monthlyMinor: Long?,
    val provenance: PriceProvenance,
)

/** Whether an unassigned licence costs money, by plan (Google's billing rules). */
enum class UnassignedRealisation {
    /** Annual/fixed-term: every purchased licence is billed until renewal, assigned or not. */
    AT_RENEWAL,

    /** Flexible: Google bills per user account, so an unassigned licence costs nothing. */
    NOT_BILLED,

    /** No plan declared: which of the two applies is unknown. */
    DEPENDS_ON_PLAN,
}

data class UnassignedLine(
    val skuId: String,
    val skuName: String,
    val committed: Int,
    val assigned: Int,
    val unassigned: Int,
    /** What the unassigned seats cost a month; null when unpriced, not billed, or none. */
    val monthlyMinor: Long?,
    val provenance: PriceProvenance,
    /** More seats assigned than declared: the declared count is likely out of date. */
    val moreAssignedThanDeclared: Boolean,
)

data class UnassignedSeats(
    val realisation: UnassignedRealisation,
    /** Every SKU with a declared count, unassigned seats or not. */
    val lines: List<UnassignedLine>,
    val unassignedSeats: Int,
    /** Sum of the priced lines; null when nothing is priced or the plan doesn't bill them. */
    val monthlyMinor: Long?,
    val unpricedSkuCount: Int,
    val byProvenance: Map<PriceProvenance, Long>,
)

/**
 * Pure. Paid but unassigned seats (docs/FEATURES.md, feature 13): the declared count minus the
 * assigned count, costed per SKU. On a Flexible plan no money is claimed at all, because Google
 * bills per user account there. Kept apart from the dormant-seat savings: these licences sit on
 * no one, so no seat is ever counted twice.
 */
class UnassignedSeatsCalculator {

    fun calculate(skus: List<SkuSeats>, planType: PlanType): UnassignedSeats {
        val realisation = when (planType) {
            PlanType.ANNUAL_COMMITMENT -> UnassignedRealisation.AT_RENEWAL
            PlanType.FLEXIBLE -> UnassignedRealisation.NOT_BILLED
            PlanType.UNKNOWN -> UnassignedRealisation.DEPENDS_ON_PLAN
        }
        val billed = realisation != UnassignedRealisation.NOT_BILLED

        val lines = skus.filter { it.committed != null }.map { s ->
            val committed = s.committed!!
            val unassigned = (committed - s.assigned).coerceAtLeast(0)
            UnassignedLine(
                skuId = s.skuId,
                skuName = s.skuName,
                committed = committed,
                assigned = s.assigned,
                unassigned = unassigned,
                monthlyMinor = s.monthlyMinor?.takeIf { billed && unassigned > 0 }?.let { it * unassigned },
                provenance = s.provenance,
                moreAssignedThanDeclared = s.assigned > committed,
            )
        }
        val withUnassigned = lines.filter { it.unassigned > 0 }
        val priced = withUnassigned.filter { it.monthlyMinor != null }

        return UnassignedSeats(
            realisation = realisation,
            lines = lines,
            unassignedSeats = withUnassigned.sumOf { it.unassigned },
            monthlyMinor = priced.takeIf { it.isNotEmpty() }?.sumOf { it.monthlyMinor!! },
            unpricedSkuCount = withUnassigned.count { it.provenance == PriceProvenance.UNPRICED },
            byProvenance = priced.groupBy { it.provenance }.mapValues { (_, ls) -> ls.sumOf { it.monthlyMinor!! } },
        )
    }
}
