package com.licencereclaim.agent

import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Signed tokens for the agent's emails, under one key and two purposes.
 *
 * Unsubscribe links: `base64url(tenantId).base64url(HMAC-SHA256(key, "agent-unsubscribe|tenantId|recipient"))`.
 * The signature covers the recipient but the token does not carry it: [verify] is given the tenant's
 * *current* recipient, so a link from an earlier recipient's email cannot switch off a newer
 * recipient's emails.
 *
 * Confirm-page links (step 3a): `base64url("tenantId|messageId|target|expiresEpochSecond").base64url(HMAC-SHA256(key, "agent-link|payload"))`,
 * where target is a proposal id or `BATCH`. [readLink] verifies and parses but does not check expiry;
 * the page reports "expired" separately.
 *
 * Each purpose string is part of its signature, so a token signed for one purpose never verifies for the
 * other.
 */
class AgentTokens(keyBase64: String) {

    // Trimmed: a secret delivered with a trailing newline must still work.
    private val key = SecretKeySpec(Base64.getDecoder().decode(keyBase64.trim()), "HmacSHA256")

    companion object {
        /** How long a confirm-page link stays valid after the email that carries it is sent. */
        val LINK_VALIDITY: Duration = Duration.ofDays(14)
    }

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
        Mac.getInstance("HmacSHA256").apply { init(key) }.doFinal("agent-unsubscribe|$tenantId|$recipient".toByteArray())

    fun issueLink(tenantId: UUID, messageId: UUID, target: LinkTarget, expires: Instant): String {
        val payload = "$tenantId|$messageId|${target.wire()}|${expires.epochSecond}"
        return "${enc(payload.toByteArray())}.${enc(linkMac(payload))}"
    }

    /** The claim a link token carries if its signature verifies, or null. Does not check expiry. */
    fun readLink(token: String): LinkClaim? = runCatching {
        if (token.length > 512) return null
        val payload = String(Base64.getUrlDecoder().decode(token.substringBefore('.')))
        val sig = Base64.getUrlDecoder().decode(token.substringAfter('.', ""))
        if (!MessageDigest.isEqual(sig, linkMac(payload))) return null
        val (t, m, target, exp) = payload.split('|').takeIf { it.size == 4 } ?: return null
        LinkClaim(
            UUID.fromString(t),
            UUID.fromString(m),
            if (target == "BATCH") LinkTarget.Batch else LinkTarget.One(UUID.fromString(target)),
            Instant.ofEpochSecond(exp.toLong()),
        )
    }.getOrNull()

    private fun linkMac(payload: String): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(key) }.doFinal("agent-link|$payload".toByteArray())

    private fun enc(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}

/** What a confirm-page link token says: which tenant, which email message, what it acts on, and until when. */
data class LinkClaim(val tenantId: UUID, val messageId: UUID, val target: LinkTarget, val expires: Instant)

/** The one proposal a link acts on, or every proposal in the message's batch. */
sealed interface LinkTarget {
    data class One(val proposalId: UUID) : LinkTarget
    data object Batch : LinkTarget
}

private fun LinkTarget.wire() = when (this) {
    is LinkTarget.One -> proposalId.toString()
    LinkTarget.Batch -> "BATCH"
}
