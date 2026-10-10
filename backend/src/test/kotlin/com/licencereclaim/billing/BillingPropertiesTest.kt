package com.licencereclaim.billing

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.LocalDate

class BillingPropertiesTest {

    private fun props(
        enabled: Boolean = true,
        key: String = "sk_test_abc",
        webhook: String = "whsec_abc",
        comp: String = "",
        preview: String = "",
        chargesFrom: String = "2026-11-15",
        baseUrl: String = "https://workspaceradar.com/",
    ) = BillingProperties(enabled, key, webhook, comp, preview, chargesFrom, baseUrl, "https://api.stripe.com")

    @Test
    fun `billing is active only on and after the day charges may start`() {
        val p = props()
        assertThat(p.activeFor("C01", LocalDate.of(2026, 11, 14))).isFalse()
        assertThat(p.activeFor("C01", LocalDate.of(2026, 11, 15))).isTrue()
        assertThat(props(enabled = false).activeFor("C01", LocalDate.of(2027, 1, 1))).isFalse()
    }

    @Test
    fun `a previewing domain sees billing active while it is dark, and nobody else does`() {
        val p = props(enabled = false, preview = " C0own , C0other ", chargesFrom = "")
        assertThat(p.previewCustomerIds).containsExactlyInAnyOrder("C0own", "C0other")
        assertThat(p.activeFor("C0own", LocalDate.of(2026, 10, 10))).isTrue()
        assertThat(p.activeFor("C0stranger", LocalDate.of(2026, 10, 10))).isFalse()
        assertThat(p.needsStripe).isTrue()
    }

    @Test
    fun `the notice shows until the day charges start`() {
        assertThat(props().noticeShownOn(LocalDate.of(2026, 11, 14))).isTrue()
        assertThat(props().noticeShownOn(LocalDate.of(2026, 11, 15))).isFalse()
        assertThat(props(chargesFrom = "").noticeShownOn(LocalDate.of(2026, 11, 14))).isFalse()
    }

    @Test
    fun `lists and the base URL are tidied`() {
        val p = props(comp = "C1,,C2 ")
        assertThat(p.compCustomerIds).containsExactlyInAnyOrder("C1", "C2")
        assertThat(p.appBaseUrl).isEqualTo("https://workspaceradar.com")
    }

    @Test
    fun `a complete configuration passes, and each missing piece is named without echoing a secret`() {
        props().requireComplete()
        assertThatThrownBy { props(key = "").requireComplete() }.hasMessageContaining("STRIPE_SECRET_KEY")
        assertThatThrownBy { props(webhook = "nope").requireComplete() }.hasMessageContaining("STRIPE_WEBHOOK_SECRET").hasMessageNotContaining("nope")
        assertThatThrownBy { props(baseUrl = "").requireComplete() }.hasMessageContaining("APP_BASE_URL")
        assertThatThrownBy { props(chargesFrom = "").requireComplete() }.hasMessageContaining("BILLING_CHARGES_FROM")
        // A preview while dark needs no charges date.
        props(enabled = false, preview = "C0own", chargesFrom = "").requireComplete()
    }

    @Test
    fun `Stripe counts as configured with a key, and the webhook with both secrets`() {
        assertThat(props(key = "").stripeConfigured).isFalse()
        assertThat(props(webhook = "").webhookConfigured).isFalse()
        assertThat(props().webhookConfigured).isTrue()
        assertThat(props(enabled = false).needsStripe).isFalse()
    }

    @Test
    fun `a malformed charges date is ignored while billing is off, and fails startup by name while it is on`() {
        assertThat(props(enabled = false, chargesFrom = "2026-02-30").chargesFrom).isNull()
        assertThat(props(enabled = false, chargesFrom = "15.11.2026").noticeShownOn(LocalDate.of(2026, 11, 1))).isFalse()
        assertThatThrownBy { props(enabled = true, chargesFrom = "2026-13-01") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("BILLING_CHARGES_FROM")
            .hasMessageContaining("2026-13-01")
    }
}
