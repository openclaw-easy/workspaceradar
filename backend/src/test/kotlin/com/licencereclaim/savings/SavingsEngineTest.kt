package com.licencereclaim.savings

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.dormancy.DormancyVerdict
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.pricing.PricedLicence
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.UUID
import kotlin.reflect.full.memberProperties

class SavingsEngineTest {

    private val engine = SavingsEngine()
    private val renewal: LocalDate = LocalDate.of(2027, 3, 31)

    private fun verdict(state: DormancyState, suspended: Boolean = false, id: UUID = UUID.randomUUID()) =
        DormancyVerdict(id, state, null, null, 90, null, Confidence.HIGH, suspended)

    private fun licence(seatId: UUID, minor: Long?) = PricedLicence(
        seatId, "sku-$minor",
        minor?.let { Money(it, Currency.EUR) },
        if (minor == null) PriceProvenance.UNPRICED else PriceProvenance.LIST_PRICE_ESTIMATE,
    )

    private fun dormantSeat(minor: Long?): SeatSavings {
        val v = verdict(DormancyState.DORMANT)
        return SeatSavings(v, listOf(licence(v.seatId, minor)))
    }

    @Test
    fun `a flexible plan can realise the saving now`() {
        val s = engine.summarise(listOf(dormantSeat(1380)), PlanType.FLEXIBLE, null, Currency.EUR)
        assertThat(s.realisableNow).isEqualTo(Money(1380, Currency.EUR))
        assertThat(s.realisableAtRenewal).isNull()
    }

    @Test
    fun `an annual commitment can only realise at renewal`() {
        val s = engine.summarise(listOf(dormantSeat(1380)), PlanType.ANNUAL_COMMITMENT, renewal, Currency.EUR)
        assertThat(s.realisableNow).isNull()
        assertThat(s.realisableAtRenewal).isEqualTo(Money(1380, Currency.EUR))
        assertThat(s.renewalDate).isEqualTo(renewal)
    }

    @Test
    fun `an unknown plan shows both figures`() {
        val s = engine.summarise(listOf(dormantSeat(1380)), PlanType.UNKNOWN, null, Currency.EUR)
        assertThat(s.realisableNow).isEqualTo(Money(1380, Currency.EUR))
        assertThat(s.realisableAtRenewal).isEqualTo(Money(1380, Currency.EUR))
    }

    @Test
    fun `only dormant seats contribute money`() {
        val active = verdict(DormancyState.ACTIVE)
        val unknown = verdict(DormancyState.UNKNOWN)
        val s = engine.summarise(
            listOf(
                dormantSeat(1380),
                SeatSavings(active, listOf(licence(active.seatId, 2200))),
                SeatSavings(unknown, listOf(licence(unknown.seatId, 2530))),
            ),
            PlanType.FLEXIBLE, null, Currency.EUR,
        )
        assertThat(s.realisableNow).isEqualTo(Money(1380, Currency.EUR))
        assertThat(s.dormantSeatCount).isEqualTo(1)
        assertThat(s.unknownSeatCount).isEqualTo(1)
        assertThat(s.activeSeatCount).isEqualTo(1)
    }

    @Test
    fun `an unpriced dormant seat is counted but adds no money`() {
        val s = engine.summarise(
            listOf(dormantSeat(1380), dormantSeat(null)),
            PlanType.FLEXIBLE, null, Currency.EUR,
        )
        assertThat(s.realisableNow).isEqualTo(Money(1380, Currency.EUR))
        assertThat(s.dormantSeatCount).isEqualTo(2)
        assertThat(s.unpricedDormantSeatCount).isEqualTo(1)
    }

    @Test
    fun `a dormant seat holding no licence at all is not counted as unpriced`() {
        val bare = verdict(DormancyState.DORMANT, suspended = true)
        val s = engine.summarise(
            listOf(dormantSeat(1380), SeatSavings(bare, emptyList())),
            PlanType.FLEXIBLE, null, Currency.EUR,
        )
        assertThat(s.realisableNow).isEqualTo(Money(1380, Currency.EUR))
        assertThat(s.dormantSeatCount).isEqualTo(2)
        assertThat(s.unpricedDormantSeatCount).isZero()
        assertThat(s.suspendedDormantSeatCount).isEqualTo(1)
    }

    @Test
    fun `a seat with two licences counts once but sums both amounts`() {
        val v = verdict(DormancyState.DORMANT)
        val s = engine.summarise(
            listOf(SeatSavings(v, listOf(licence(v.seatId, 1380), licence(v.seatId, 2200)))),
            PlanType.FLEXIBLE, null, Currency.EUR,
        )
        assertThat(s.realisableNow).isEqualTo(Money(3580, Currency.EUR))
        assertThat(s.dormantSeatCount).isEqualTo(1)
    }

    @Test
    fun `breaks the figure down by provenance`() {
        val v = verdict(DormancyState.DORMANT)
        val declared = PricedLicence(v.seatId, "sku-a", Money(1150, Currency.EUR), PriceProvenance.ADMIN_DECLARED)
        val listed = PricedLicence(v.seatId, "sku-b", Money(2200, Currency.EUR), PriceProvenance.LIST_PRICE_ESTIMATE)
        val s = engine.summarise(listOf(SeatSavings(v, listOf(declared, listed))), PlanType.FLEXIBLE, null, Currency.EUR)
        assertThat(s.byProvenance[PriceProvenance.ADMIN_DECLARED]).isEqualTo(Money(1150, Currency.EUR))
        assertThat(s.byProvenance[PriceProvenance.LIST_PRICE_ESTIMATE]).isEqualTo(Money(2200, Currency.EUR))
    }

    @Test
    fun `an empty domain produces zero, not an error`() {
        val s = engine.summarise(emptyList(), PlanType.FLEXIBLE, null, Currency.EUR)
        assertThat(s.realisableNow).isEqualTo(Money.zero(Currency.EUR))
        assertThat(s.dormantSeatCount).isZero()
    }

    @Test
    fun `the summary exposes no unqualified total`() {
        val names = SavingsSummary::class.memberProperties.map { it.name }
        assertThat(names).doesNotContain("total", "totalSavings", "monthlySavings")
        assertThat(names).contains("realisableNow", "realisableAtRenewal")
    }

    /**
     * The name-blocklist test above only catches spellings we thought of. This is the guard
     * that actually protects the invariant: no Money-typed field on the summary may exist
     * without a realisability qualifier, whatever it is called. A future field named
     * `payout`, `headline` or `amount` fails this test and forces a deliberate decision,
     * rather than slipping through a naming blocklist.
     */
    @Test
    fun `the summary exposes no unqualified money field`() {
        val moneyFields = SavingsSummary::class.memberProperties
            .filter { it.returnType.classifier == Money::class }
            .map { it.name }
        assertThat(moneyFields).containsExactlyInAnyOrder("realisableNow", "realisableAtRenewal")
    }
}
