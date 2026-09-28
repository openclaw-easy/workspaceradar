package com.licencereclaim.digest

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

/**
 * `digest.*` settings (docs/superpowers/specs/2026-09-28-change-digest-email-design.md). Off by
 * default: then nothing is queued, no SES client exists, and the switch is not offered.
 */
@Component
class DigestProperties(
    @Value("\${digest.enabled:false}") val enabled: Boolean,
    /** The verified SES sender, e.g. `changes@<product domain>`. */
    @Value("\${digest.from:}") val from: String,
    /** Where the app is served, for the links in the email, e.g. `https://app.example`. */
    @Value("\${digest.app-base-url:}") val appBaseUrl: String,
    /** Base64 HMAC key for unsubscribe links. Separate from the token key: it signs, never encrypts. */
    @Value("\${digest.unsubscribe-key:}") val unsubscribeKey: String,
) {
    /** Refuses to run enabled with anything missing, so a misconfigured deploy fails at startup
     *  rather than sending emails with broken links or unsigned unsubscribes. */
    fun requireComplete() {
        require(from.isNotBlank()) { "digest.enabled=true requires digest.from" }
        require(appBaseUrl.startsWith("https://")) { "digest.enabled=true requires an https digest.app-base-url" }
        require(unsubscribeKey.isNotBlank()) { "digest.enabled=true requires digest.unsubscribe-key" }
        // Checked here, not first at send time: a key that is not valid base64 would otherwise
        // fail every email and every unsubscribe, with nothing but warnings in the log.
        val keyBytes = runCatching { java.util.Base64.getDecoder().decode(unsubscribeKey.trim()) }.getOrNull()
        require(keyBytes != null && keyBytes.size >= 32) { "digest.unsubscribe-key must be base64 of at least 32 bytes" }
    }
}
