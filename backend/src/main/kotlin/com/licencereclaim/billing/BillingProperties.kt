package com.licencereclaim.billing

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.time.format.DateTimeParseException

/**
 * `billing.*` (spec §6). Off by default: everyone is paid, as before billing existed.
 *
 * Billing is *active* for a tenant when it is switched on and [chargesFrom] has come, or when the
 * tenant previews it ([previewCustomerIds]: the owner's own domain, for a real test-mode checkout
 * on the live site while billing is dark). [chargesFrom] is what keeps the terms' 30 days' notice:
 * setting `BILLING_ENABLED=true` early changes nothing until that day.
 */
@Component
class BillingProperties(
    @Value("\${billing.enabled:false}") val enabled: Boolean,
    @Value("\${billing.stripe-secret-key:}") val stripeSecretKey: String,
    @Value("\${billing.stripe-webhook-secret:}") val stripeWebhookSecret: String,
    @Value("\${billing.comp-customer-ids:}") compCustomerIds: String,
    @Value("\${billing.preview-customer-ids:}") previewCustomerIds: String,
    @Value("\${billing.charges-from:}") chargesFrom: String,
    @Value("\${billing.app-base-url:}") appBaseUrl: String,
    /** Overridden only by tests that point the real gateway at a local server. */
    @Value("\${billing.stripe-api-base:https://api.stripe.com}") val stripeApiBase: String,
) {
    /** Always paid, with no UI: the owner's own domain and the Google reviewer's demo. */
    val compCustomerIds: Set<String> = idSet(compCustomerIds)
    val previewCustomerIds: Set<String> = idSet(previewCustomerIds)
    val chargesFrom: LocalDate? = parseChargesFrom(chargesFrom.trim(), enabled)
    val appBaseUrl: String = appBaseUrl.trim().trimEnd('/')

    val stripeConfigured: Boolean get() = stripeSecretKey.isNotBlank()
    val webhookConfigured: Boolean get() = stripeConfigured && stripeWebhookSecret.isNotBlank()

    /** Stripe must answer at startup: billing is on, or a domain previews it. */
    val needsStripe: Boolean get() = enabled || previewCustomerIds.isNotEmpty()

    fun activeFor(googleCustomerId: String, today: LocalDate): Boolean =
        googleCustomerId in previewCustomerIds ||
            (enabled && chargesFrom != null && !today.isBefore(chargesFrom))

    /** The dashboard banner (spec §7.2) runs from the new terms until charges start. */
    fun noticeShownOn(today: LocalDate): Boolean = chargesFrom != null && today.isBefore(chargesFrom)

    /** Refuses to start with billing needed and anything missing. Names the setting, never its value. */
    fun requireComplete() {
        require(stripeSecretKey.startsWith("sk_") || stripeSecretKey.startsWith("rk_")) {
            "billing needs STRIPE_SECRET_KEY (sk_… or rk_…)"
        }
        require(stripeWebhookSecret.startsWith("whsec_")) { "billing needs STRIPE_WEBHOOK_SECRET (whsec_…)" }
        require(appBaseUrl.startsWith("https://") || appBaseUrl.startsWith("http://localhost")) {
            "billing needs APP_BASE_URL (https://…), where Stripe sends the payer back"
        }
        require(!enabled || chargesFrom != null) {
            "BILLING_ENABLED=true needs BILLING_CHARGES_FROM: the day charges start, at least 30 days after the new terms were published"
        }
    }

    private companion object {
        private val log = LoggerFactory.getLogger(BillingProperties::class.java)

        fun idSet(raw: String): Set<String> = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()

        /**
         * Not a secret, so the value may be named. Off, a typo must not stop the app (billing is
         * dark and the date unused); on, it would leave the charges day unknown, so startup fails
         * naming the setting rather than with a bare DateTimeParseException.
         */
        fun parseChargesFrom(raw: String, enabled: Boolean): LocalDate? {
            if (raw.isEmpty()) return null
            return try {
                LocalDate.parse(raw)
            } catch (e: DateTimeParseException) {
                require(!enabled) { "BILLING_CHARGES_FROM must be a calendar date like 2026-11-15, not '$raw'" }
                log.warn("ignoring BILLING_CHARGES_FROM '{}' while billing is off: not a calendar date like 2026-11-15", raw)
                null
            }
        }
    }
}
