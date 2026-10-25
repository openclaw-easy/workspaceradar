package com.licencereclaim.billing

import com.stripe.exception.SignatureVerificationException
import com.stripe.net.Webhook

/** `Stripe-Signature` verification (spec §4.5 step 1), with Stripe's own code and a 5-minute tolerance. */
object StripeSignature {
    const val TOLERANCE_SECONDS = 300L

    fun isValid(payload: String, header: String?, secret: String): Boolean {
        if (header.isNullOrBlank() || secret.isBlank()) return false
        return try {
            Webhook.Signature.verifyHeader(payload, header, secret, TOLERANCE_SECONDS)
        } catch (e: SignatureVerificationException) {
            false
        } catch (e: RuntimeException) {
            // Stripe's parser throws NumberFormatException on a malformed `t=` rather than its own
            // exception; a header nobody could have signed is a bad signature, not a server error.
            false
        }
    }
}
