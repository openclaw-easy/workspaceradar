package com.licencereclaim.config

import org.springframework.boot.web.client.ClientHttpRequestFactories
import org.springframework.boot.web.client.ClientHttpRequestFactorySettings
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.web.client.RestClient
import java.time.Duration

/**
 * The one [RestClient] bean the app wires up -- [com.licencereclaim.auth.GoogleOAuthService]
 * takes it as a constructor dependency rather than building its own, so tests can supply a
 * throwaway instance instead of going through Spring at all.
 *
 * Item 8 of the batch-2 fix wave: `builder.build()` alone sets neither a connect nor a read
 * timeout, so a hung TCP handshake or a connection Google accepts but never answers holds the
 * calling thread forever -- one of the four bounded scan-pipeline threads
 * ([com.licencereclaim.config.AsyncConfig]), or the request thread handling a token exchange/
 * refresh, with nothing to time it out. [CONNECT_TIMEOUT] and [READ_TIMEOUT] are named
 * constants, not literals at the call site, so both are one place to read or retune. Google's
 * Admin SDK and OAuth endpoints normally answer in low seconds; [READ_TIMEOUT] is generous
 * (tens of seconds) because a paginated Reports call can legitimately take longer than a
 * single quick request, while still being far short of "forever".
 */
@Configuration
class RestClientConfig {
    @Bean
    fun restClient(builder: RestClient.Builder): RestClient {
        val settings = ClientHttpRequestFactorySettings.DEFAULTS
            .withConnectTimeout(CONNECT_TIMEOUT)
            .withReadTimeout(READ_TIMEOUT)
        return builder.requestFactory(ClientHttpRequestFactories.get(settings)).build()
    }

    companion object {
        val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(5)
        val READ_TIMEOUT: Duration = Duration.ofSeconds(30)
    }
}
