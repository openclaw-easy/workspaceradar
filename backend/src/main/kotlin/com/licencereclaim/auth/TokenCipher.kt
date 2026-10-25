package com.licencereclaim.auth

import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AES-GCM encryption for refresh tokens at rest.
 *
 * The stored value is `version || keyId || iv || ciphertext`, with a fresh random IV per call,
 * so the same token never produces the same bytes twice. Two things were added by audit B16:
 *
 *  - The tenant id is GCM associated data. A ciphertext copied onto another tenant's row fails
 *    authentication instead of handing that tenant someone else's Google grant.
 *  - The key id names the key a value was written under. To rotate, make a new key current and
 *    move the old one to [retiredKeys]: old rows still decrypt, and every save re-encrypts under
 *    the current key.
 *
 * Nothing in this class puts plaintext into a message, a toString, or an exception -- a token in
 * a log line is a credential leak.
 */
class TokenCipher(
    currentKeyBase64: String,
    private val currentKeyId: Int = 1,
    retiredKeys: Map<Int, String> = emptyMap(),
) {

    private val keys: Map<Int, SecretKeySpec> = (retiredKeys + (currentKeyId to currentKeyBase64)).mapValues { (id, base64) ->
        require(id in 0..255) { "token key id must fit in one byte, was $id" }
        SecretKeySpec(Base64.getDecoder().decode(base64), "AES").also {
            require(it.encoded.size == KEY_BYTES) { "token key $id must be $KEY_BYTES bytes, was ${it.encoded.size}" }
        }
    }
    private val random = SecureRandom()

    fun encrypt(plaintext: String, tenantId: UUID): ByteArray {
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORM).apply {
            init(Cipher.ENCRYPT_MODE, keys.getValue(currentKeyId), GCMParameterSpec(TAG_BITS, iv))
            updateAAD(associatedData(tenantId))
        }
        return byteArrayOf(FORMAT_VERSION, currentKeyId.toByte()) + iv + cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
    }

    fun decrypt(stored: ByteArray, tenantId: UUID): String {
        require(stored.size > HEADER_BYTES + IV_BYTES) { "stored value is too short to contain a header and an IV" }
        check(stored[0] == FORMAT_VERSION) { "stored value has unknown format ${stored[0]}" }
        val keyId = stored[1].toInt() and 0xFF
        val key = keys[keyId] ?: throw IllegalStateException("stored value was written under key $keyId, which is not configured")
        val cipher = Cipher.getInstance(TRANSFORM).apply {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, stored, HEADER_BYTES, IV_BYTES))
            updateAAD(associatedData(tenantId))
        }
        val body = HEADER_BYTES + IV_BYTES
        return String(cipher.doFinal(stored, body, stored.size - body), Charsets.UTF_8)
    }

    private fun associatedData(tenantId: UUID): ByteArray =
        ByteBuffer.allocate(16).putLong(tenantId.mostSignificantBits).putLong(tenantId.leastSignificantBits).array()

    companion object {
        /** First byte of every stored value. Bumped if the layout ever changes. */
        const val FORMAT_VERSION: Byte = 1
        private const val HEADER_BYTES = 2
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val KEY_BYTES = 32
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
    }
}
