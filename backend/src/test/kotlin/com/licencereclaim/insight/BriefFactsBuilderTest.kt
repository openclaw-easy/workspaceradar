package com.licencereclaim.insight

import com.licencereclaim.ai.AiSeatVerdict
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.dormancy.DormancyVerdict
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.AiSeatRecord
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.pricing.PricedLicence
import com.licencereclaim.savings.PlanType
import com.licencereclaim.savings.SeatSavings
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.UUID

class BriefFactsBuilderTest {
    private val eur = Currency.EUR
    private fun line(minor: Long?, prov: PriceProvenance = PriceProvenance.LIST_PRICE_ESTIMATE) =
        PricedLicence(UUID.randomUUID(), "sku", minor?.let { Money(it, eur) }, if (minor == null) PriceProvenance.UNPRICED else prov)
    private fun dormant(suspended: Boolean, minor: Long?, licences: List<PricedLicence> = listOf(line(minor))) = SeatSavings(
        DormancyVerdict(UUID.randomUUID(), DormancyState.DORMANT, null, 200, 90, null, Confidence.HIGH, suspended),
        licences,
    )

    /** A suspended ex-employee whose licence was already removed has nothing to release: not
     *  "still holding a licence", in words or in the count (2026-10-25 audit). */
    @Test fun `a suspended seat with no licence is not counted as still licensed`() {
        val facts = BriefFactsBuilder.build(inputs(seatSavings = listOf(dormant(true, 1_000), dormant(true, null, licences = emptyList()))))
        val action = facts.actions.single { it.kind == BriefActionKind.SUSPENDED_STILL_LICENSED }
        assertThat(action.figures.first().value).isEqualTo(1L)

        val none = BriefFactsBuilder.build(inputs(seatSavings = listOf(dormant(true, null, licences = emptyList()))))
        assertThat(none.actions.map { it.kind }).doesNotContain(BriefActionKind.SUSPENDED_STILL_LICENSED)
    }
    private fun inputs(
        seatSavings: List<SeatSavings> = emptyList(), plan: PlanType = PlanType.FLEXIBLE,
        admins: Int = 0, partial: Boolean = false, unpriced: Int = 0,
        aiSeats: List<AiSeatRecord> = emptyList(), neverUsed: List<List<PricedLicence>> = emptyList(),
        atRisk: List<List<PricedLicence>> = emptyList(),
    ) = BriefInputs(eur, plan, null, partial, seatSavings, aiSeats, neverUsed, atRisk, admins, unpriced)

    @Test fun `admins without 2-step verification come first whatever the money`() {
        val facts = BriefFactsBuilder.build(inputs(seatSavings = listOf(dormant(false, 99_999)), admins = 1))
        assertThat(facts.actions.map { it.kind }).startsWith(BriefActionKind.ADMINS_WITHOUT_2SV, BriefActionKind.DORMANT_ENABLED)
    }

    @Test fun `money actions are ordered by monthly sum, descending`() {
        val facts = BriefFactsBuilder.build(inputs(seatSavings = listOf(dormant(true, 1_000), dormant(false, 5_000))))
        assertThat(facts.actions.map { it.kind }).containsExactly(BriefActionKind.DORMANT_ENABLED, BriefActionKind.SUSPENDED_STILL_LICENSED)
    }

    @Test fun `equal sums fall back to the kind order`() {
        val facts = BriefFactsBuilder.build(inputs(seatSavings = listOf(dormant(true, 1_000), dormant(false, 1_000))))
        assertThat(facts.actions.map { it.kind }).containsExactly(BriefActionKind.SUSPENDED_STILL_LICENSED, BriefActionKind.DORMANT_ENABLED)
    }

    @Test fun `missing inputs and an incomplete scan come last, and zero counts are dropped`() {
        val facts = BriefFactsBuilder.build(inputs(seatSavings = listOf(dormant(false, 100)), plan = PlanType.UNKNOWN, partial = true, unpriced = 3))
        assertThat(facts.actions.map { it.kind }).containsExactly(
            BriefActionKind.DORMANT_ENABLED, BriefActionKind.DECLARE_PLAN, BriefActionKind.PRICE_MISSING, BriefActionKind.SCAN_INCOMPLETE,
        )
    }

    @Test fun `at most five actions, with ids a1 to a5 in rank order`() {
        val facts = BriefFactsBuilder.build(inputs(
            seatSavings = listOf(dormant(true, 1), dormant(false, 2)), admins = 1, plan = PlanType.UNKNOWN, partial = true, unpriced = 1,
            neverUsed = listOf(listOf(line(3))),
        ))
        assertThat(facts.actions).hasSize(5)
        assertThat(facts.actions.map { it.id }).containsExactly("a1", "a2", "a3", "a4", "a5")
    }

    @Test fun `a plan other than flexible means realisable at renewal only`() {
        assertThat(BriefFactsBuilder.build(inputs(plan = PlanType.UNKNOWN)).realisableAtRenewalOnly).isTrue()
        assertThat(BriefFactsBuilder.build(inputs(plan = PlanType.ANNUAL_COMMITMENT)).realisableAtRenewalOnly).isTrue()
        assertThat(BriefFactsBuilder.build(inputs(plan = PlanType.FLEXIBLE)).realisableAtRenewalOnly).isFalse()
    }

    @Test fun `at-risk figures are marked as projections`() {
        val facts = BriefFactsBuilder.build(inputs(atRisk = listOf(listOf(line(2_530)))))
        val action = facts.actions.single()
        assertThat(action.kind).isEqualTo(BriefActionKind.AT_RISK_BEFORE_RENEWAL)
        assertThat(action.figures.map { it.provenance }).containsOnly(FigureProvenance.PROJECTION)
    }

    @Test fun `money figures use the list-price label when any line is a list-price estimate`() {
        val mixed = SeatSavings(
            DormancyVerdict(UUID.randomUUID(), DormancyState.DORMANT, null, 200, 90, null, Confidence.HIGH, false),
            listOf(line(100, PriceProvenance.ADMIN_DECLARED), line(200, PriceProvenance.LIST_PRICE_ESTIMATE)),
        )
        val money = BriefFactsBuilder.build(inputs(seatSavings = listOf(mixed))).actions.single().figures.single { it.unit == FigureUnit.MONEY_MONTHLY }
        assertThat(money.provenance).isEqualTo(FigureProvenance.LIST_PRICE_ESTIMATE)
        assertThat(money.value).isEqualTo(300)
        assertThat(money.display).isEqualTo("3.00 EUR")
    }

    @Test fun `an action whose seats are all unpriced carries a count and no money`() {
        val action = BriefFactsBuilder.build(inputs(seatSavings = listOf(dormant(false, null)))).actions.single()
        assertThat(action.figures.map { it.unit }).containsExactly(FigureUnit.COUNT)
    }

    @Test fun `a money action says how many of its seats the total leaves out`() {
        // A seat with one priced and one unpriced licence is only partly in the total, so it counts too.
        val partly = SeatSavings(
            DormancyVerdict(UUID.randomUUID(), DormancyState.DORMANT, null, 200, 90, null, Confidence.HIGH, false),
            listOf(line(300), line(null)),
        )
        val action = BriefFactsBuilder.build(inputs(seatSavings = listOf(dormant(false, 1_000), dormant(false, null), partly))).actions.single()
        assertThat(action.figures.single { it.unit == FigureUnit.COUNT }.value).isEqualTo(3)
        assertThat(action.figures.single { it.unit == FigureUnit.MONEY_MONTHLY }.value).isEqualTo(1_300)
        assertThat(action.unpricedSeats).isEqualTo(2)

        val allPriced = BriefFactsBuilder.build(inputs(seatSavings = listOf(dormant(false, 1_000)))).actions.single()
        assertThat(allPriced.unpricedSeats).isZero()
    }

    @Test fun `unused AI add-ons count only no-activity verdicts`() {
        fun ai(v: AiSeatVerdict) = AiSeatRecord(UUID.randomUUID(), "x@y.test", "p", "sku", "Gemini", v, null, 0, null, 2_000, eur, PriceProvenance.ADMIN_DECLARED)
        val facts = BriefFactsBuilder.build(inputs(aiSeats = listOf(ai(AiSeatVerdict.NO_ACTIVITY_IN_APPS), ai(AiSeatVerdict.IN_USE))))
        assertThat(facts.actions.single().figures.first().value).isEqualTo(1)
    }

    @Test fun `a clean domain has no actions`() {
        assertThat(BriefFactsBuilder.build(inputs()).actions).isEmpty()
    }
}
