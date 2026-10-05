package com.licencereclaim.history

import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

class BankedSavingsCalculatorTest {

    private val berlin = ZoneId.of("Europe/Berlin")
    private val calc = BankedSavingsCalculator(berlin)

    private fun released(
        on: String,
        monthlyMinor: Long?,
        provenance: PriceProvenance = PriceProvenance.LIST_PRICE_ESTIMATE,
        seat: String = on,
    ) = ReleasedLicence(
        seatId = UUID.nameUUIDFromBytes(seat.toByteArray()),
        skuId = "1010020027",
        monthlyMinor = monthlyMinor,
        provenance = if (monthlyMinor == null) PriceProvenance.UNPRICED else provenance,
        fromJobId = UUID.randomUUID(),
        toJobId = UUID.randomUUID(),
        // 08:00 UTC is the same calendar day in Berlin
        releasedBy = Instant.parse("${on}T08:00:00Z"),
    )

    private fun day(s: String) = LocalDate.parse(s)

    @Test
    fun `nothing released yet reports zero counts and no money`() {
        val b = calc.calculate(emptyList(), PlanType.FLEXIBLE, null, day("2026-10-05"))

        assertThat(b.count).isZero()
        assertThat(b.monthlyMinor).isNull()
        assertThat(b.accruedMinor).isNull()
        assertThat(b.countingFrom).isNull()
        assertThat(b.nextEffectiveOn).isNull()
    }

    @Test
    fun `flexible plan banks from the release day, prorated by days over an average month`() {
        // 1360 a month for 61 days: 1360 * 61 * 12 / 365.25 = 2725.5 -> floor 2725
        val b = calc.calculate(listOf(released("2026-08-05", 1360)), PlanType.FLEXIBLE, null, day("2026-10-05"))

        assertThat(b.realisation).isEqualTo(BankedRealisation.NOW)
        assertThat(b.monthlyMinor).isEqualTo(1360)
        assertThat(b.accruedMinor).isEqualTo(2725)
        assertThat(b.countingFrom).isEqualTo(day("2026-08-05"))
        assertThat(b.nextEffectiveOn).isNull()
    }

    @Test
    fun `a release seen today has banked nothing yet but counts monthly`() {
        val b = calc.calculate(listOf(released("2026-10-05", 680)), PlanType.FLEXIBLE, null, day("2026-10-05"))

        assertThat(b.monthlyMinor).isEqualTo(680)
        assertThat(b.accruedMinor).isEqualTo(0)
        assertThat(b.countingFrom).isEqualTo(day("2026-10-05"))
    }

    @Test
    fun `the release day is the business-zone calendar day, not UTC's`() {
        // 23:30 UTC on 4 Oct is already 5 Oct in Berlin
        val late = released("2026-10-04", 680).copy(releasedBy = Instant.parse("2026-10-04T23:30:00Z"))

        val b = calc.calculate(listOf(late), PlanType.FLEXIBLE, null, day("2026-10-05"))

        assertThat(b.countingFrom).isEqualTo(day("2026-10-05"))
        assertThat(b.accruedMinor).isEqualTo(0)
    }

    @Test
    fun `annual plan with renewal still ahead banks nothing yet and names the renewal`() {
        val b = calc.calculate(
            listOf(released("2026-09-01", 1360)), PlanType.ANNUAL_COMMITMENT, day("2027-03-01"), day("2026-10-05"),
        )

        assertThat(b.realisation).isEqualTo(BankedRealisation.AT_RENEWAL)
        assertThat(b.monthlyMinor).isEqualTo(1360)
        assertThat(b.accruedMinor).isEqualTo(0)
        assertThat(b.countingFrom).isNull()
        assertThat(b.nextEffectiveOn).isEqualTo(day("2027-03-01"))
    }

    @Test
    fun `annual plan counts from the first renewal on or after each release`() {
        // Renewal anniversary 1 Sep. Released 1 Jul 2026 -> counts from 1 Sep 2026 (34 days to 5 Oct).
        // Released 10 Sep 2026 -> waits for 1 Sep 2027.
        val b = calc.calculate(
            listOf(released("2026-07-01", 1360, seat = "x"), released("2026-09-10", 680, seat = "y")),
            PlanType.ANNUAL_COMMITMENT,
            day("2025-09-01"),
            day("2026-10-05"),
        )

        // 1360 * 34 * 12 / 365.25 = 1519.1 -> 1519
        assertThat(b.accruedMinor).isEqualTo(1519)
        assertThat(b.monthlyMinor).isEqualTo(2040)
        assertThat(b.countingFrom).isEqualTo(day("2026-09-01"))
        assertThat(b.nextEffectiveOn).isEqualTo(day("2027-09-01"))
    }

    @Test
    fun `a release before a renewal more than a year away waits for that renewal, not an earlier anniversary`() {
        val b = calc.calculate(
            listOf(released("2026-09-01", 1360)), PlanType.ANNUAL_COMMITMENT, day("2028-03-01"), day("2026-10-05"),
        )

        assertThat(b.nextEffectiveOn).isEqualTo(day("2028-03-01"))
        assertThat(b.accruedMinor).isEqualTo(0)
    }

    @Test
    fun `a release on the renewal day itself counts from that day`() {
        val b = calc.calculate(
            listOf(released("2026-09-01", 1360)), PlanType.ANNUAL_COMMITMENT, day("2026-09-01"), day("2026-09-01"),
        )

        assertThat(b.countingFrom).isEqualTo(day("2026-09-01"))
        assertThat(b.nextEffectiveOn).isNull()
        assertThat(b.accruedMinor).isEqualTo(0)
    }

    @Test
    fun `a 29 February renewal falls back to 28 February in other years`() {
        val b = calc.calculate(
            listOf(released("2027-01-10", 1000)), PlanType.ANNUAL_COMMITMENT, day("2024-02-29"), day("2027-01-10"),
        )

        assertThat(b.nextEffectiveOn).isEqualTo(day("2027-02-28"))
    }

    @Test
    fun `annual plan without a renewal date cannot be dated or accrued`() {
        val b = calc.calculate(listOf(released("2026-09-01", 1360)), PlanType.ANNUAL_COMMITMENT, null, day("2026-10-05"))

        assertThat(b.realisation).isEqualTo(BankedRealisation.AT_RENEWAL)
        assertThat(b.monthlyMinor).isEqualTo(1360)
        assertThat(b.accruedMinor).isNull()
        assertThat(b.countingFrom).isNull()
        assertThat(b.nextEffectiveOn).isNull()
    }

    @Test
    fun `an undeclared plan shows the monthly value but claims no amount banked`() {
        val b = calc.calculate(listOf(released("2026-08-05", 1360)), PlanType.UNKNOWN, null, day("2026-10-05"))

        assertThat(b.realisation).isEqualTo(BankedRealisation.DEPENDS_ON_PLAN)
        assertThat(b.monthlyMinor).isEqualTo(1360)
        assertThat(b.accruedMinor).isNull()
        assertThat(b.countingFrom).isNull()
    }

    @Test
    fun `unpriced releases are counted but never turned into money`() {
        val b = calc.calculate(
            listOf(released("2026-08-05", null, seat = "u"), released("2026-08-05", 1360, seat = "p")),
            PlanType.FLEXIBLE, null, day("2026-10-05"),
        )

        assertThat(b.count).isEqualTo(2)
        assertThat(b.unpricedCount).isEqualTo(1)
        assertThat(b.monthlyMinor).isEqualTo(1360)
        assertThat(b.accruedMinor).isEqualTo(2725)
    }

    @Test
    fun `when every release is unpriced there is no figure, not a zero`() {
        val b = calc.calculate(listOf(released("2026-08-05", null)), PlanType.FLEXIBLE, null, day("2026-10-05"))

        assertThat(b.count).isEqualTo(1)
        assertThat(b.unpricedCount).isEqualTo(1)
        assertThat(b.monthlyMinor).isNull()
        assertThat(b.accruedMinor).isNull()
        assertThat(b.countingFrom).isNull()
    }

    @Test
    fun `the banked amount is split by where each price came from`() {
        val b = calc.calculate(
            listOf(
                released("2026-08-05", 1360, PriceProvenance.LIST_PRICE_ESTIMATE, seat = "l"),
                released("2026-08-05", 1000, PriceProvenance.ADMIN_DECLARED, seat = "a"),
            ),
            PlanType.FLEXIBLE, null, day("2026-10-05"),
        )

        assertThat(b.monthlyByProvenance).containsExactlyInAnyOrderEntriesOf(
            mapOf(PriceProvenance.LIST_PRICE_ESTIMATE to 1360L, PriceProvenance.ADMIN_DECLARED to 1000L),
        )
    }
}
