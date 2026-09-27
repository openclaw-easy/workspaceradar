package com.licencereclaim.config

import com.licencereclaim.auth.TokenCipher
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration
class SecurityConfig {

    /**
     * `token-key` encrypts; `token-key-id` is written beside each value so the key can be rotated
     * (audit B16). To rotate: move the old key into `retired-token-keys` as `id:base64`
     * (comma-separated), then set a new `token-key` and `token-key-id`.
     */
    @Bean
    fun tokenCipher(
        @Value("\${licencereclaim.token-key}") keyBase64: String,
        @Value("\${licencereclaim.token-key-id:1}") keyId: Int,
        @Value("\${licencereclaim.retired-token-keys:}") retired: String,
    ) = TokenCipher(keyBase64, keyId, parseRetiredKeys(retired))

    internal fun parseRetiredKeys(raw: String): Map<Int, String> =
        raw.split(",").map(String::trim).filter(String::isNotEmpty).associate { entry ->
            val (id, key) = entry.split(":", limit = 2).also {
                require(it.size == 2) { "retired-token-keys entries must be id:base64" }
            }
            id.trim().toInt() to key.trim()
        }
}
