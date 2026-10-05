package com.licencereclaim.savings

import com.licencereclaim.pricing.PriceProvenance
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class UnassignedSeatsCalculatorTest {

    private val calc = UnassignedSeatsCalculator()

    private fun sku(
        id: String,
        assigned: Int,
        committed: Int?,
        price: Long? = 1360,
        provenance: PriceProvenance = if (price == null) PriceProvenance.UNPRICED else PriceProvenance.LIST_PRICE_ESTIMATE,
    ) = SkuSeats(skuId = id, skuName = "Name $id", assigned = assigned, committed = committed, monthlyMinor = price, provenance = provenance)

    @Test
    fun `nothing declared means nothing to report`() {
        val r = calc.calculate(listOf(sku("std", 26, null)), PlanType.ANNUAL_COMMITMENT)

        assertThat(r.lines).isEmpty()
        assertThat(r.unassignedSeats).isZero()
        assertThat(r.monthlyMinor).isNull()
    }

    @Test
    fun `on an annual plan unassigned seats are money to drop at renewal`() {
        val r = calc.calculate(listOf(sku("std", 26, 30), sku("plus", 7, 7, price = 2110)), PlanType.ANNUAL_COMMITMENT)

        assertThat(r.realisation).isEqualTo(UnassignedRealisation.AT_RENEWAL)
        assertThat(r.unassignedSeats).isEqualTo(4)
        assertThat(r.monthlyMinor).isEqualTo(4 * 1360L)
        with(r.lines.single { it.skuId == "std" }) {
            assertThat(unassigned).isEqualTo(4)
            assertThat(monthlyMinor).isEqualTo(4 * 1360L)
        }
        // A fully used commitment is listed, with nothing unassigned.
        assertThat(r.lines.single { it.skuId == "plus" }.unassigned).isZero()
    }

    @Test
    fun `on a flexible plan Google bills per user, so unassigned seats cost nothing and no money is claimed`() {
        val r = calc.calculate(listOf(sku("std", 26, 30)), PlanType.FLEXIBLE)

        assertThat(r.realisation).isEqualTo(UnassignedRealisation.NOT_BILLED)
        assertThat(r.unassignedSeats).isEqualTo(4)
        assertThat(r.monthlyMinor).isNull()
        assertThat(r.lines.single().monthlyMinor).isNull()
    }

    @Test
    fun `with no plan declared the figure is shown, qualified`() {
        val r = calc.calculate(listOf(sku("std", 26, 30)), PlanType.UNKNOWN)

        assertThat(r.realisation).isEqualTo(UnassignedRealisation.DEPENDS_ON_PLAN)
        assertThat(r.monthlyMinor).isEqualTo(4 * 1360L)
    }

    @Test
    fun `a declared count below what is assigned is flagged, never a negative saving`() {
        val r = calc.calculate(listOf(sku("std", 30, 26)), PlanType.ANNUAL_COMMITMENT)

        with(r.lines.single()) {
            assertThat(unassigned).isZero()
            assertThat(moreAssignedThanDeclared).isTrue()
            assertThat(monthlyMinor).isNull()
        }
        assertThat(r.monthlyMinor).isNull()
    }

    @Test
    fun `an unpriced SKU counts its seats but adds no money, and is reported as unpriced`() {
        val r = calc.calculate(listOf(sku("gem", 3, 5, price = null), sku("std", 26, 28)), PlanType.ANNUAL_COMMITMENT)

        assertThat(r.unassignedSeats).isEqualTo(4)
        assertThat(r.unpricedSkuCount).isEqualTo(1)
        assertThat(r.monthlyMinor).isEqualTo(2 * 1360L)
        assertThat(r.lines.single { it.skuId == "gem" }.monthlyMinor).isNull()
    }

    @Test
    fun `when only unpriced SKUs have unassigned seats there is no figure, not a zero`() {
        val r = calc.calculate(listOf(sku("gem", 3, 5, price = null)), PlanType.ANNUAL_COMMITMENT)

        assertThat(r.unassignedSeats).isEqualTo(2)
        assertThat(r.monthlyMinor).isNull()
    }

    @Test
    fun `the figure is split by where each price came from`() {
        val r = calc.calculate(
            listOf(
                sku("std", 26, 30, provenance = PriceProvenance.LIST_PRICE_ESTIMATE),
                sku("plus", 6, 7, price = 1990, provenance = PriceProvenance.ADMIN_DECLARED),
            ),
            PlanType.ANNUAL_COMMITMENT,
        )

        assertThat(r.byProvenance).containsExactlyInAnyOrderEntriesOf(
            mapOf(PriceProvenance.LIST_PRICE_ESTIMATE to 4 * 1360L, PriceProvenance.ADMIN_DECLARED to 1990L),
        )
    }

    @Test
    fun `a declared commitment for a SKU no seat holds counts every seat as unassigned`() {
        val r = calc.calculate(listOf(sku("std", 0, 3)), PlanType.ANNUAL_COMMITMENT)

        assertThat(r.unassignedSeats).isEqualTo(3)
    }
}
