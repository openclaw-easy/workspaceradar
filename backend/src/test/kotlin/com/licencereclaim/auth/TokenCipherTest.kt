package com.licencereclaim.auth

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.util.Base64

class TokenCipherTest {

    private val key = Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() })
    private val cipher = TokenCipher(key)
    private val token = "1//0eXaMpLe-refresh-token-value"

    @Test
    fun `round trips a token`() {
        assertThat(cipher.decrypt(cipher.encrypt(token))).isEqualTo(token)
    }

    @Test
    fun `the stored bytes are not the plaintext`() {
        val bytes = cipher.encrypt(token)
        assertThat(String(bytes, Charsets.ISO_8859_1)).doesNotContain(token)
    }

    @Test
    fun `encrypting twice gives different ciphertext`() {
        assertThat(cipher.encrypt(token)).isNotEqualTo(cipher.encrypt(token))
    }

    @Test
    fun `rejects tampered ciphertext rather than returning garbage`() {
        val bytes = cipher.encrypt(token)
        bytes[bytes.size - 1] = (bytes[bytes.size - 1] + 1).toByte()
        assertThatThrownBy { cipher.decrypt(bytes) }.isInstanceOf(Exception::class.java)
    }

    @Test
    fun `rejects a key that is not 32 bytes`() {
        val short = Base64.getEncoder().encodeToString(ByteArray(16))
        assertThatThrownBy { TokenCipher(short) }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `never puts the token in its own exception messages`() {
        val other = TokenCipher(Base64.getEncoder().encodeToString(ByteArray(32) { (it + 1).toByte() }))
        val bytes = cipher.encrypt(token)
        val message = runCatching { other.decrypt(bytes) }.exceptionOrNull()?.toString().orEmpty()
        assertThat(message).doesNotContain(token)
    }
}
