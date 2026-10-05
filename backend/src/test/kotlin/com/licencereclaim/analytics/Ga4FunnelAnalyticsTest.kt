package com.licencereclaim.analytics

import com.fasterxml.jackson.databind.ObjectMapper
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/** The sender against a local server, sending inline so each test sees its request at once. */
class Ga4FunnelAnalyticsTest {

    private val server = MockWebServer().apply { start() }
    private val inline = Executor { it.run() }
    private val mapper = ObjectMapper()

    @AfterEach
    fun stop() = server.shutdown()

    private fun analytics(id: String = "G-TEST123", secret: String = "s3cret", executor: Executor = inline) =
        Ga4FunnelAnalytics(id, secret, mapper, server.url("/mp/collect").toString(), executor)

    @Test
    fun `an event is posted to the Measurement Protocol with the id and secret, and the allow-listed body`() {
        server.enqueue(MockResponse().setResponseCode(204))

        analytics().record(FunnelEvent.CONNECT_CLICK, TrafficSource.PERPLEXITY, null)

        val request = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertThat(request.method).isEqualTo("POST")
        assertThat(request.requestUrl!!.queryParameter("measurement_id")).isEqualTo("G-TEST123")
        assertThat(request.requestUrl!!.queryParameter("api_secret")).isEqualTo("s3cret")
        val body = mapper.readTree(request.body.readUtf8())
        assertThat(body.fieldNames().asSequence().toList()).containsExactlyInAnyOrder("client_id", "non_personalized_ads", "events")
        assertThat(body["events"][0]["name"].asText()).isEqualTo("connect_click")
        assertThat(body["events"][0]["params"]["source"].asText()).isEqualTo("perplexity")
    }

    @Test
    fun `without a measurement id or secret nothing is sent`() {
        val noId = analytics(id = "")
        val noSecret = analytics(secret = " ")

        noId.record(FunnelEvent.LANDING_VIEW, TrafficSource.DIRECT, null)
        noSecret.record(FunnelEvent.LANDING_VIEW, TrafficSource.DIRECT, null)

        assertThat(noId.enabled).isFalse()
        assertThat(noSecret.enabled).isFalse()
        assertThat(server.requestCount).isZero()
    }

    @Test
    fun `a failing or unreachable endpoint never reaches the caller`() {
        server.enqueue(MockResponse().setResponseCode(500))
        assertThatCode { analytics().record(FunnelEvent.CONSENT_OK, null, null) }.doesNotThrowAnyException()

        server.shutdown()
        assertThatCode { analytics().record(FunnelEvent.CONSENT_OK, null, null) }.doesNotThrowAnyException()
    }

    @Test
    fun `a full queue drops the event instead of failing the request`() {
        val full = Executor { throw RejectedExecutionException("queue full") }

        assertThatCode { analytics(executor = full).record(FunnelEvent.LANDING_VIEW, TrafficSource.DIRECT, null) }
            .doesNotThrowAnyException()
    }
}
