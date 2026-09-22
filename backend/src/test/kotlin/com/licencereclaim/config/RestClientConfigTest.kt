package com.licencereclaim.config

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.boot.web.client.ClientHttpRequestFactories
import org.springframework.boot.web.client.ClientHttpRequestFactorySettings
import org.springframework.web.client.RestClient
import java.time.Duration

/**
 * Item 8 of the batch-2 fix wave: before this fix, [RestClientConfig.restClient] called
 * `builder.build()` with no connect or read timeout at all, so a connection Google accepted
 * but never answered on held the calling thread forever -- one of
 * [AsyncConfig]'s four bounded scan threads, or a request thread handling a token exchange.
 *
 * [RestClientConfig.CONNECT_TIMEOUT]/[RestClientConfig.READ_TIMEOUT] are generous (seconds,
 * tens of seconds) by design -- too slow to wait out directly in a unit test. This test proves
 * the actual mechanism [RestClientConfig.restClient] wires up
 * ([ClientHttpRequestFactories.get] with [ClientHttpRequestFactorySettings.withReadTimeout])
 * genuinely enforces a read timeout, using a short one instead of production's, against a
 * MockWebServer that deliberately never answers.
 */
class RestClientConfigTest {

    private lateinit var server: MockWebServer

    @BeforeEach
    fun start() {
        server = MockWebServer()
        server.start()
    }

    @AfterEach
    fun stop() {
        server.shutdown()
    }

    @Test
    fun `the production timeouts are named constants, not literals, and are not zero or unset`() {
        assertThat(RestClientConfig.CONNECT_TIMEOUT).isEqualTo(Duration.ofSeconds(5))
        assertThat(RestClientConfig.READ_TIMEOUT).isEqualTo(Duration.ofSeconds(30))
    }

    @Test
    fun `a connection that is accepted but never answered is timed out, not hung forever`() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val shortReadTimeout = Duration.ofMillis(300)
        val settings = ClientHttpRequestFactorySettings.DEFAULTS
            .withConnectTimeout(Duration.ofSeconds(2))
            .withReadTimeout(shortReadTimeout)
        val client = RestClient.builder()
            .requestFactory(ClientHttpRequestFactories.get(settings))
            .build()

        val started = System.currentTimeMillis()
        assertThatThrownBy {
            client.get().uri(server.url("/").toString()).retrieve().body(String::class.java)
        }
        val elapsedMs = System.currentTimeMillis() - started

        // Generous upper bound (well under the 30s production READ_TIMEOUT, and nowhere near
        // "forever") -- the point is that the call failed close to shortReadTimeout, not that
        // it hung until some external test-runner kill switch stepped in.
        assertThat(elapsedMs).isLessThan(shortReadTimeout.toMillis() + 5_000)
    }
}
