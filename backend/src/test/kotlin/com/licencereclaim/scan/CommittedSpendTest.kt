package com.licencereclaim.scan

import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.pricing.PricedLicence
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.UUID

/** [committedSpend]: the "Monthly licence spend" figure and the count of seats it leaves out. */
class CommittedSpendTest {

    private val a = UUID.randomUUID()
    private val b = UUID.randomUUID()

    private fun priced(seat: UUID, minor: Long) =
        PricedLicence(seat, "sku-priced", Money(minor, Currency.EUR), PriceProvenance.LIST_PRICE_ESTIMATE)

    private fun unpriced(seat: UUID) = PricedLicence(seat, "sku-unpriced", null, PriceProvenance.UNPRICED)

    /** An all-Enterprise domain used to read "Monthly licence spend 0.00". */
    @Test
    fun `nothing priced is no figure, not zero`() {
        assertThat(committedSpend(listOf(unpriced(a), unpriced(b)), Currency.EUR)).isEqualTo(null to 2)
    }

    @Test
    fun `a roster with no licences at all really does cost zero`() {
        assertThat(committedSpend(emptyList(), Currency.EUR)).isEqualTo(Money.zero(Currency.EUR) to 0)
    }

    /** The total leaves out every unpriced licence, so a seat with one of each is counted. */
    @Test
    fun `a partly priced seat counts as unpriced, and only priced licences are summed`() {
        val (total, unpricedSeats) = committedSpend(listOf(priced(a, 1360), unpriced(a), priced(b, 680)), Currency.EUR)
        assertThat(total).isEqualTo(Money(2040, Currency.EUR))
        assertThat(unpricedSeats).isEqualTo(1)
    }
}
