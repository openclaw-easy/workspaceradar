package com.licencereclaim.renewal

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.dormancy.DormancyVerdict
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.pricing.PricedLicence
import com.licencereclaim.savings.PlanType
import com.licencereclaim.savings.SavingsEngine
import com.licencereclaim.savings.SeatSavings
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.UUID

class RenewalPlannerTest {

    private val planner = RenewalPlanner(SavingsEngine())
    private val today = LocalDate.of(2026, 9, 25)
    private val renewal = LocalDate.of(2027, 1, 1)

    private fun id(n: Int) = UUID.fromString("00000000-0000-0000-0000-%012d".format(n))

    private fun seat(
        n: Int,
        state: DormancyState,
        vararg prices: Long?,
        confidence: Confidence = Confidence.HIGH,
        provenance: PriceProvenance = PriceProvenance.LIST_PRICE_ESTIMATE,
    ): SeatSavings {
        val seatId = id(n)
        return SeatSavings(
            DormancyVerdict(seatId, state, null, 120, 90, null, confidence, false),
            prices.mapIndexed { i, minor ->
                PricedLicence(
                    seatId, "sku-$i",
                    minor?.let { Money(it, Currency.EUR) },
                    if (minor == null) PriceProvenance.UNPRICED else provenance,
                )
            },
        )
    }

    private fun plan(seats: List<SeatSavings>, planType: PlanType = PlanType.ANNUAL_COMMITMENT, date: LocalDate? = renewal) =
        planner.plan(seats, planType, date, Currency.EUR, today)

    @Test
    fun `dormant seats are ordered by what releasing them saves, with the days to renewal`() {
        val result = plan(listOf(seat(1, DormancyState.DORMANT, 1380), seat(2, DormancyState.DORMANT, 2200), seat(3, DormancyState.DORMANT, 1380, 2200)))
        assertThat(result.state).isEqualTo(RenewalPlanState.READY)
        assertThat(result.daysToRenewal).isEqualTo(98)
        assertThat(result.seats.map { it.seatId }).containsExactly(id(3), id(2), id(1))
        assertThat(result.seats.first().monthlyAtRenewal).isEqualTo(Money(3580, Currency.EUR))
        assertThat(result.seats.first().skuIds).containsExactly("sku-0", "sku-1")
    }

    @Test
    fun `the total is the savings envelope's at-renewal figure, and equals the sum of the seats`() {
        val seats = listOf(
            seat(1, DormancyState.DORMANT, 1380),
            seat(2, DormancyState.DORMANT, 2200, null),
            seat(3, DormancyState.ACTIVE, 9999),
            seat(4, DormancyState.UNKNOWN, 9999),
        )
        val result = plan(seats)
        val envelope = SavingsEngine().summarise(seats, PlanType.ANNUAL_COMMITMENT, renewal, Currency.EUR).realisableAtRenewal
        assertThat(result.atRenewalTotal).isEqualTo(envelope).isEqualTo(Money(3580, Currency.EUR))
        assertThat(result.seats.mapNotNull { it.monthlyAtRenewal?.minorUnits }.sum()).isEqualTo(3580)
        // Only dormant seats are candidates; active and unknown ones never appear.
        assertThat(result.seats.map { it.seatId }).containsExactly(id(2), id(1))
        assertThat(result.seats.first().unpricedLicenceCount).isEqualTo(1)
    }

    @Test
    fun `at the same price a confident verdict comes first, and unpriced seats come last`() {
        val result = plan(
            listOf(
                seat(1, DormancyState.DORMANT, null),
                seat(2, DormancyState.DORMANT, 1380, confidence = Confidence.DEGRADED),
                seat(3, DormancyState.DORMANT, 1380),
            ),
        )
        assertThat(result.seats.map { it.seatId }).containsExactly(id(3), id(2), id(1))
        assertThat(result.seats.last().monthlyAtRenewal).isNull()
        assertThat(result.seats[1].confidence).isEqualTo(Confidence.DEGRADED)
    }

    @Test
    fun `a dormant seat with no licence has nothing to release and is left out`() {
        val result = plan(listOf(seat(1, DormancyState.DORMANT), seat(2, DormancyState.DORMANT, 1380)))
        assertThat(result.seats.map { it.seatId }).containsExactly(id(2))
    }

    @Test
    fun `mixed provenance on one seat is not reported as either`() {
        val seatId = id(1)
        val mixed = SeatSavings(
            DormancyVerdict(seatId, DormancyState.DORMANT, null, 120, 90, null, Confidence.HIGH, false),
            listOf(
                PricedLicence(seatId, "a", Money(100, Currency.EUR), PriceProvenance.ADMIN_DECLARED),
                PricedLicence(seatId, "b", Money(100, Currency.EUR), PriceProvenance.LIST_PRICE_ESTIMATE),
            ),
        )
        assertThat(plan(listOf(mixed)).seats.single().provenance).isNull()
    }

    @Test
    fun `list prices on an annual plan are flagged, admin-declared prices are not`() {
        assertThat(plan(listOf(seat(1, DormancyState.DORMANT, 1380))).listPriceOnAnnualPlan).isTrue()
        assertThat(plan(listOf(seat(1, DormancyState.DORMANT, 1380, provenance = PriceProvenance.ADMIN_DECLARED))).listPriceOnAnnualPlan).isFalse()
    }

    @Test
    fun `no plan for a flexible or unknown plan, without a renewal date, or with one in the past`() {
        val seats = listOf(seat(1, DormancyState.DORMANT, 1380))
        assertThat(plan(seats, PlanType.FLEXIBLE).state).isEqualTo(RenewalPlanState.NOT_ANNUAL)
        assertThat(plan(seats, PlanType.UNKNOWN).state).isEqualTo(RenewalPlanState.NOT_ANNUAL)
        assertThat(plan(seats, date = null).state).isEqualTo(RenewalPlanState.NEEDS_RENEWAL_DATE)
        assertThat(plan(seats, date = today.minusDays(1)).state).isEqualTo(RenewalPlanState.RENEWAL_PASSED)
        listOf(PlanType.FLEXIBLE, PlanType.UNKNOWN).forEach {
            val p = plan(seats, it)
            assertThat(p.seats).isEmpty()
            assertThat(p.atRenewalTotal).isNull()
        }
    }

    @Test
    fun `a renewal today is still a plan, with zero days to go`() {
        val result = plan(listOf(seat(1, DormancyState.DORMANT, 1380)), date = today)
        assertThat(result.state).isEqualTo(RenewalPlanState.READY)
        assertThat(result.daysToRenewal).isZero()
    }
}
