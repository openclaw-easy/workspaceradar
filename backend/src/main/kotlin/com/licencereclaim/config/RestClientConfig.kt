package com.licencereclaim.config

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.web.client.RestClient

/**
 * The one [RestClient] bean the app wires up -- [com.licencereclaim.auth.GoogleOAuthService]
 * takes it as a constructor dependency rather than building its own, so tests can supply a
 * throwaway instance instead of going through Spring at all.
 */
@Configuration
class RestClientConfig {
    @Bean
    fun restClient(builder: RestClient.Builder): RestClient = builder.build()
}
