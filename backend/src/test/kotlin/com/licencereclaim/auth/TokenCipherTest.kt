package com.licencereclaim.auth

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.util.Base64
import java.util.UUID

class TokenCipherTest {

    private fun keyOf(seed: Int) = Base64.getEncoder().encodeToString(ByteArray(32) { (it + seed).toByte() })
    private val key = keyOf(0)
    private val cipher = TokenCipher(key)
    private val token = "1//0eXaMpLe-refresh-token-value"
    private val tenantA = UUID.fromString("00000000-0000-0000-0000-00000000000a")
    private val tenantB = UUID.fromString("00000000-0000-0000-0000-00000000000b")

    @Test
    fun `round trips a token`() {
        assertThat(cipher.decrypt(cipher.encrypt(token, tenantA), tenantA)).isEqualTo(token)
    }

    @Test
    fun `the stored bytes are not the plaintext`() {
        val bytes = cipher.encrypt(token, tenantA)
        assertThat(String(bytes, Charsets.ISO_8859_1)).doesNotContain(token)
    }

    @Test
    fun `encrypting twice gives different ciphertext`() {
        assertThat(cipher.encrypt(token, tenantA)).isNotEqualTo(cipher.encrypt(token, tenantA))
    }

    @Test
    fun `rejects tampered ciphertext rather than returning garbage`() {
        val bytes = cipher.encrypt(token, tenantA)
        bytes[bytes.size - 1] = (bytes[bytes.size - 1] + 1).toByte()
        assertThatThrownBy { cipher.decrypt(bytes, tenantA) }.isInstanceOf(Exception::class.java)
    }

    /** B16: someone who can write the table must not be able to move one tenant's token to another. */
    @Test
    fun `a ciphertext moved to another tenant does not decrypt`() {
        val bytes = cipher.encrypt(token, tenantA)
        assertThatThrownBy { cipher.decrypt(bytes, tenantB) }.isInstanceOf(Exception::class.java)
    }

    @Test
    fun `the stored value names its format and key, so the key can be rotated`() {
        val bytes = TokenCipher(key, currentKeyId = 7).encrypt(token, tenantA)
        assertThat(bytes[0]).isEqualTo(TokenCipher.FORMAT_VERSION)
        assertThat(bytes[1]).isEqualTo(7.toByte())
    }

    @Test
    fun `after rotation a token written under the retired key still decrypts, and new ones use the new key`() {
        val old = TokenCipher(keyOf(0), currentKeyId = 1).encrypt(token, tenantA)
        val rotated = TokenCipher(keyOf(9), currentKeyId = 2, retiredKeys = mapOf(1 to keyOf(0)))

        assertThat(rotated.decrypt(old, tenantA)).isEqualTo(token)
        assertThat(rotated.encrypt(token, tenantA)[1]).isEqualTo(2.toByte())
    }

    @Test
    fun `a token under a key this cipher does not hold fails without naming the token`() {
        val bytes = TokenCipher(key, currentKeyId = 3).encrypt(token, tenantA)
        val thrown = runCatching { cipher.decrypt(bytes, tenantA) }.exceptionOrNull()
        assertThat(thrown).isInstanceOf(IllegalStateException::class.java).hasMessageContaining("key 3")
        assertThat(thrown.toString()).doesNotContain(token)
    }

    @Test
    fun `rejects a key that is not 32 bytes`() {
        val short = Base64.getEncoder().encodeToString(ByteArray(16))
        assertThatThrownBy { TokenCipher(short) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { TokenCipher(key, retiredKeys = mapOf(2 to short)) }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `never puts the token in its own exception messages`() {
        val other = TokenCipher(keyOf(1))
        val bytes = cipher.encrypt(token, tenantA)
        val message = runCatching { other.decrypt(bytes, tenantA) }.exceptionOrNull()?.toString().orEmpty()
        assertThat(message).doesNotContain(token)
    }
}
