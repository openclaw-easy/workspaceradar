package com.licencereclaim.billing

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class BillingModelTest {

    @Test
    fun `25 licensed users is Small and 26 is Business`() {
        assertThat(Tier.forLicensedUsers(0)).isEqualTo(Tier.SMALL)
        assertThat(Tier.forLicensedUsers(1)).isEqualTo(Tier.SMALL)
        assertThat(Tier.forLicensedUsers(25)).isEqualTo(Tier.SMALL)
        assertThat(Tier.forLicensedUsers(26)).isEqualTo(Tier.BUSINESS)
        assertThat(Tier.forLicensedUsers(316)).isEqualTo(Tier.BUSINESS)
    }

    @Test
    fun `the four lookup keys are exactly the ones created in Stripe`() {
        assertThat(LookupKeys.ALL).containsExactly("wr_small_month", "wr_small_year", "wr_business_month", "wr_business_year")
        assertThat(LookupKeys.of(Tier.BUSINESS, BillingInterval.YEAR)).isEqualTo("wr_business_year")
    }

    @Test
    fun `a lookup key reads back as its tier and interval, and anything else as nothing`() {
        assertThat(LookupKeys.tierOf("wr_business_month")).isEqualTo(Tier.BUSINESS)
        assertThat(LookupKeys.intervalOf("wr_business_month")).isEqualTo(BillingInterval.MONTH)
        assertThat(LookupKeys.tierOf("wr_small_year")).isEqualTo(Tier.SMALL)
        assertThat(LookupKeys.intervalOf("wr_small_year")).isEqualTo(BillingInterval.YEAR)
        assertThat(LookupKeys.tierOf(null)).isNull()
        assertThat(LookupKeys.intervalOf("price_123")).isNull()
        assertThat(LookupKeys.tierOf("wr_enterprise_month")).isNull()
    }

    @Test
    fun `the analytics label carries tier and interval only`() {
        assertThat(LookupKeys.analyticsLabel("wr_small_month")).isEqualTo("small_month")
    }
}
