package com.licencereclaim.pricing

import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * [PricedLicence]'s own `init` invariant -- an amount is present exactly when the licence is
 * priced -- is what stops a caller from ever constructing an [PriceProvenance.UNPRICED] row
 * carrying a real [Money] amount, or a priced row carrying `null`. [PricingEngine] only ever
 * builds valid combinations, so the failing branch has no other test reaching it; this locks
 * the guard itself down, directly, since it is the one thing standing between a provenance
 * mismatch and a savings figure whose provenance tag (CLAUDE.md rule 3) lies about where the
 * number came from.
 */
class PricedLicenceTest {

    @Test
    fun `an UNPRICED licence carrying a real amount is rejected`() {
        assertThatThrownBy {
            PricedLicence(UUID.randomUUID(), "sku-1", Money(1200, Currency.EUR), PriceProvenance.UNPRICED)
        }.isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("an amount must be present exactly when the licence is priced")
    }

    @Test
    fun `a LIST_PRICE_ESTIMATE licence with no amount is rejected`() {
        assertThatThrownBy {
            PricedLicence(UUID.randomUUID(), "sku-1", null, PriceProvenance.LIST_PRICE_ESTIMATE)
        }.isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("an amount must be present exactly when the licence is priced")
    }
}
