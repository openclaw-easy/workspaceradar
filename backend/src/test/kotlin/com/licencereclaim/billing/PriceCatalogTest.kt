package com.licencereclaim.billing

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration

class PriceCatalogTest {

    private fun props(enabled: Boolean = true, preview: String = "") =
        BillingProperties(enabled, "sk_test_x", "whsec_x", "", preview, "2026-01-01", "https://app.test", "https://api.stripe.com")

    private fun FakeStripeGateway.change(key: String, edit: (StripePrice) -> StripePrice) = apply { prices[key] = edit(prices.getValue(key)) }

    @Test
    fun `while billing is dark, Stripe is not asked at all`() {
        val stripe = FakeStripeGateway().apply { failing = true }
        assertThat(PriceCatalog(props(enabled = false), stripe).all).isEmpty()
    }

    @Test
    fun `the four prices load in lookup-key order`() {
        val catalog = PriceCatalog(props(), FakeStripeGateway())
        assertThat(catalog.all.map { it.lookupKey }).containsExactlyElementsOf(LookupKeys.ALL)
        assertThat(catalog.price("wr_business_year").unitAmountMinor).isEqualTo(15000)
    }

    @Test
    fun `a preview alone loads them too`() {
        assertThat(PriceCatalog(props(enabled = false, preview = "C0own"), FakeStripeGateway()).all).hasSize(4)
    }

    @Test
    fun `a missing lookup key fails startup, naming it`() {
        val stripe = FakeStripeGateway().apply { prices.remove("wr_business_year") }
        assertThatThrownBy { PriceCatalog(props(), stripe) }.hasMessageContaining("wr_business_year")
    }

    @Test
    fun `a price in another currency or on the wrong interval fails startup`() {
        val usd = FakeStripeGateway().change("wr_small_month") { it.copy(currency = "usd") }
        assertThatThrownBy { PriceCatalog(props(), usd) }.hasMessageContaining("wr_small_month").hasMessageContaining("usd")
        val wrong = FakeStripeGateway().change("wr_small_year") { it.copy(interval = "month") }
        assertThatThrownBy { PriceCatalog(props(), wrong) }.hasMessageContaining("wr_small_year")
    }

    @Test
    fun `each amount must be exactly the published one, every interval single, and VAT included`() {
        val cheap = FakeStripeGateway().change("wr_business_month") { it.copy(unitAmountMinor = 1499) }
        assertThatThrownBy { PriceCatalog(props(), cheap) }.hasMessageContaining("wr_business_month").hasMessageContaining("1500")
        val quarterly = FakeStripeGateway().change("wr_small_month") { it.copy(intervalCount = 3) }
        assertThatThrownBy { PriceCatalog(props(), quarterly) }.hasMessageContaining("wr_small_month")
        val exclusive = FakeStripeGateway().change("wr_small_year") { it.copy(taxBehavior = "exclusive") }
        assertThatThrownBy { PriceCatalog(props(), exclusive) }.hasMessageContaining("wr_small_year").hasMessageContaining("inclusive")
    }

    @Test
    fun `Stripe unreachable at startup does not stop the app, and the prices load on first use once it answers`() {
        val stripe = FakeStripeGateway().apply { failing = true }
        val catalog = PriceCatalog(props(), stripe)

        assertThat(catalog.all).isEmpty()
        assertThatThrownBy { catalog.price("wr_small_month") }.hasMessageContaining("wr_small_month")

        stripe.failing = false
        catalog.clock = Clock.offset(Clock.systemUTC(), PriceCatalog.RETRY_AFTER.plusSeconds(1))
        assertThat(catalog.price("wr_small_month").id).isEqualTo("price_small_month")
        assertThat(catalog.all).hasSize(4)
    }

    @Test
    fun `while unresolved, Stripe is asked again only after the retry interval`() {
        val stripe = FakeStripeGateway().apply { failing = true }
        val catalog = PriceCatalog(props(), stripe)

        stripe.failing = false
        catalog.clock = Clock.offset(Clock.systemUTC(), Duration.ofSeconds(5))
        assertThat(catalog.all).isEmpty()
    }

    @Test
    fun `a wrong configuration found on a later first use still fails loudly, naming the key`() {
        val stripe = FakeStripeGateway().apply { failing = true }
        val catalog = PriceCatalog(props(), stripe)
        stripe.failing = false
        stripe.change("wr_business_year") { it.copy(currency = "gbp") }
        catalog.clock = Clock.offset(Clock.systemUTC(), PriceCatalog.RETRY_AFTER.plusSeconds(1))
        assertThatThrownBy { catalog.all }.hasMessageContaining("wr_business_year")
    }
}
