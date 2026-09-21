package com.licencereclaim.pricing

import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.UUID

class PricingEngineTest {

    private val engine = PricingEngine()
    private val seat: UUID = UUID.randomUUID()
    private val today: LocalDate = LocalDate.of(2026, 9, 21)
    private val standard = "1010020027"

    private fun listPrice(minor: Long, currency: Currency = Currency.EUR, from: LocalDate = LocalDate.of(2025, 1, 1)) =
        SkuPrice(standard, Money(minor, currency), "google-list-2026-01", from)

    @Test
    fun `uses the list price when there is no override`() {
        val priced = engine.price(seat, standard, Currency.EUR, emptyMap(), listOf(listPrice(1380)), today)
        assertThat(priced.monthlyAmount).isEqualTo(Money(1380, Currency.EUR))
        assertThat(priced.provenance).isEqualTo(PriceProvenance.LIST_PRICE_ESTIMATE)
    }

    @Test
    fun `an admin override beats the list price`() {
        val priced = engine.price(
            seat, standard, Currency.EUR,
            mapOf(standard to PriceOverride(standard, Money(1150, Currency.EUR))),
            listOf(listPrice(1380)), today,
        )
        assertThat(priced.monthlyAmount).isEqualTo(Money(1150, Currency.EUR))
        assertThat(priced.provenance).isEqualTo(PriceProvenance.ADMIN_DECLARED)
    }

    @Test
    fun `an unknown sku is unpriced, not zero`() {
        val priced = engine.price(seat, "unknown-sku", Currency.EUR, emptyMap(), listOf(listPrice(1380)), today)
        assertThat(priced.monthlyAmount).isNull()
        assertThat(priced.provenance).isEqualTo(PriceProvenance.UNPRICED)
    }

    @Test
    fun `a list price in another currency is unpriced, never converted`() {
        val priced = engine.price(
            seat, standard, Currency.EUR, emptyMap(),
            listOf(listPrice(1500, currency = Currency.USD)), today,
        )
        assertThat(priced.monthlyAmount).isNull()
        assertThat(priced.provenance).isEqualTo(PriceProvenance.UNPRICED)
    }

    @Test
    fun `an override in another currency is rejected rather than applied`() {
        val priced = engine.price(
            seat, standard, Currency.EUR,
            mapOf(standard to PriceOverride(standard, Money(1150, Currency.USD))),
            listOf(listPrice(1380)), today,
        )
        assertThat(priced.provenance).isEqualTo(PriceProvenance.LIST_PRICE_ESTIMATE)
        assertThat(priced.monthlyAmount).isEqualTo(Money(1380, Currency.EUR))
    }

    @Test
    fun `picks the most recent price that has taken effect`() {
        val priced = engine.price(
            seat, standard, Currency.EUR, emptyMap(),
            listOf(
                listPrice(1200, from = LocalDate.of(2024, 1, 1)),
                listPrice(1380, from = LocalDate.of(2025, 1, 1)),
                listPrice(1600, from = LocalDate.of(2027, 1, 1)),
            ),
            today,
        )
        assertThat(priced.monthlyAmount).isEqualTo(Money(1380, Currency.EUR))
    }

    @Test
    fun `a price taking effect exactly today is applied, not excluded`() {
        val priced = engine.price(
            seat, standard, Currency.EUR, emptyMap(),
            listOf(listPrice(1380, from = today)),
            today,
        )
        assertThat(priced.monthlyAmount).isEqualTo(Money(1380, Currency.EUR))
        assertThat(priced.provenance).isEqualTo(PriceProvenance.LIST_PRICE_ESTIMATE)
    }

    @Test
    fun `a tie on effectiveFrom breaks deterministically on source, not input order`() {
        val sameDay = LocalDate.of(2026, 1, 1)
        val a = SkuPrice(standard, Money(1380, Currency.EUR), "source-a", sameDay)
        val b = SkuPrice(standard, Money(1600, Currency.EUR), "source-b", sameDay)

        val forward = engine.price(seat, standard, Currency.EUR, emptyMap(), listOf(a, b), today)
        val reversed = engine.price(seat, standard, Currency.EUR, emptyMap(), listOf(b, a), today)

        assertThat(forward.monthlyAmount).isEqualTo(reversed.monthlyAmount)
        assertThat(forward.monthlyAmount).isEqualTo(Money(1600, Currency.EUR))
    }

    @Test
    fun `two licences on one seat are priced independently`() {
        val plus = "1010020020"
        val prices = listOf(listPrice(1380), SkuPrice(plus, Money(2200, Currency.EUR), "google-list-2026-01", LocalDate.of(2025, 1, 1)))
        val a = engine.price(seat, standard, Currency.EUR, emptyMap(), prices, today)
        val b = engine.price(seat, plus, Currency.EUR, emptyMap(), prices, today)
        assertThat(a.monthlyAmount).isEqualTo(Money(1380, Currency.EUR))
        assertThat(b.monthlyAmount).isEqualTo(Money(2200, Currency.EUR))
        assertThat(a.seatId).isEqualTo(b.seatId)
    }
}
