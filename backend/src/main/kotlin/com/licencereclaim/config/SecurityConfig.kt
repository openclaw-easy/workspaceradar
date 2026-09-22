package com.licencereclaim.config

import com.licencereclaim.auth.TokenCipher
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration
class SecurityConfig {

    @Bean
    fun tokenCipher(@Value("\${licencereclaim.token-key}") keyBase64: String) = TokenCipher(keyBase64)
}
