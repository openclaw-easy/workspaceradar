package com.licencereclaim.digest

import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Signed unsubscribe links: `base64url(tenantId).base64url(HMAC-SHA256(key, "digest-unsubscribe|tenantId|recipient"))`.
 *
 * The signature covers the recipient, but the token does not carry it: [verify] is given the
 * tenant's *current* recipient, so a link from an earlier recipient's email simply no longer
 * matches and cannot switch off a newer recipient's emails.
 */
class UnsubscribeTokens(keyBase64: String) {

    // Trimmed exactly as DigestProperties validates it: a secret delivered with a trailing
    // newline passed that check, then failed here on every send and every unsubscribe.
    private val key = SecretKeySpec(Base64.getDecoder().decode(keyBase64.trim()), "HmacSHA256")

    fun issue(tenantId: UUID, recipient: String): String =
        "${enc(tenantId.toString().toByteArray())}.${enc(mac(tenantId, recipient))}"

    /** The tenant id a well-formed token names, or null. Says nothing about validity. */
    fun tenantOf(token: String): UUID? = runCatching {
        UUID.fromString(String(Base64.getUrlDecoder().decode(token.substringBefore('.'))))
    }.getOrNull()

    /** True when [token] was issued for exactly this tenant and recipient. Constant-time. */
    fun verify(token: String, tenantId: UUID, recipient: String): Boolean {
        val signature = runCatching { Base64.getUrlDecoder().decode(token.substringAfter('.', "")) }.getOrNull()
            ?: return false
        return tenantOf(token) == tenantId && MessageDigest.isEqual(signature, mac(tenantId, recipient))
    }

    private fun mac(tenantId: UUID, recipient: String): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(key) }.doFinal("digest-unsubscribe|$tenantId|$recipient".toByteArray())

    private fun enc(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}
