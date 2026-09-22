package com.licencereclaim.auth

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AES-GCM encryption for refresh tokens at rest.
 *
 * The stored value is `iv || ciphertext`, with a fresh random IV per call, so the same token
 * never produces the same bytes twice. Nothing in this class puts plaintext into a message,
 * a toString, or an exception -- a token in a log line is a credential leak.
 */
class TokenCipher(keyBase64: String) {

    private val key = SecretKeySpec(Base64.getDecoder().decode(keyBase64), "AES").also {
        require(it.encoded.size == KEY_BYTES) { "token key must be $KEY_BYTES bytes, was ${it.encoded.size}" }
    }
    private val random = SecureRandom()

    fun encrypt(plaintext: String): ByteArray {
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORM).apply {
            init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        }
        return iv + cipher.doFinal(plaintext.toByteArray())
    }

    fun decrypt(stored: ByteArray): String {
        require(stored.size > IV_BYTES) { "stored value is too short to contain an IV" }
        val cipher = Cipher.getInstance(TRANSFORM).apply {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, stored, 0, IV_BYTES))
        }
        return String(cipher.doFinal(stored, IV_BYTES, stored.size - IV_BYTES))
    }

    private companion object {
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val KEY_BYTES = 32
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
