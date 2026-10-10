package com.licencereclaim.billing

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class PriceCatalogTest {

    private fun props(enabled: Boolean = true, preview: String = "") =
        BillingProperties(enabled, "sk_test_x", "whsec_x", "", preview, "2026-01-01", "https://app.test", "https://api.stripe.com")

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
        val usd = FakeStripeGateway().apply { prices["wr_small_month"] = prices.getValue("wr_small_month").copy(currency = "usd") }
        assertThatThrownBy { PriceCatalog(props(), usd) }.hasMessageContaining("wr_small_month").hasMessageContaining("usd")
        val wrong = FakeStripeGateway().apply { prices["wr_small_year"] = prices.getValue("wr_small_year").copy(interval = "month") }
        assertThatThrownBy { PriceCatalog(props(), wrong) }.hasMessageContaining("wr_small_year")
    }
}
