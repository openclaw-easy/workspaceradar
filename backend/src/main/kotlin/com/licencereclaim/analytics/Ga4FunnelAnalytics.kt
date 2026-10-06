package com.licencereclaim.analytics

import com.fasterxml.jackson.databind.ObjectMapper
import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.web.client.ClientHttpRequestFactories
import org.springframework.boot.web.client.ClientHttpRequestFactorySettings
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.time.Duration
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Sends funnel events to Google Analytics 4 from the server, through the Measurement Protocol.
 * No script runs in the visitor's browser and no cookie is set for these events, so nothing is
 * read from or stored on their device (§ 25 TDDDG does not apply). What is sent is [Ga4Payload],
 * which carries nothing that identifies a person. Separate from the consent-gated browser GA on
 * the start page (frontend/src/lib/analytics.ts), and counted for every visitor, consent or not.
 *
 * Off unless both `analytics.ga4.measurement-id` and `analytics.ga4.api-secret` are set, so dev,
 * tests and a deploy without the secret send nothing. Sending happens on one background thread
 * with a bounded queue: a full queue (a burst of requests) drops events rather than queueing
 * without limit, and a slow or failing Google endpoint is never seen by a request or a scan.
 * Google's EU collection endpoint is used, so the events are received in the EU.
 */
@Component
class Ga4FunnelAnalytics internal constructor(
    private val measurementId: String,
    private val apiSecret: String,
    private val objectMapper: ObjectMapper,
    private val endpoint: String,
    private val executor: Executor,
) : FunnelAnalytics {

    /** Spring's constructor; the other one lets tests point at a local server and send inline. */
    @Autowired
    constructor(
        @Value("\${analytics.ga4.measurement-id:}") measurementId: String,
        @Value("\${analytics.ga4.api-secret:}") apiSecret: String,
        objectMapper: ObjectMapper,
    ) : this(measurementId, apiSecret, objectMapper, ENDPOINT, defaultExecutor())

    private val log = LoggerFactory.getLogger(Ga4FunnelAnalytics::class.java)

    val enabled: Boolean = measurementId.isNotBlank() && apiSecret.isNotBlank()

    private val client: RestClient by lazy {
        val settings = ClientHttpRequestFactorySettings.DEFAULTS.withConnectTimeout(TIMEOUT).withReadTimeout(TIMEOUT)
        RestClient.builder().requestFactory(ClientHttpRequestFactories.get(settings)).build()
    }

    override fun record(event: FunnelEvent, source: TrafficSource?, reason: String?) {
        if (!enabled) return
        try {
            val body = objectMapper.writeValueAsString(Ga4Payload.build(event, source, reason))
            executor.execute { send(body) }
        } catch (e: Exception) {
            // A rejected task (queue full) or a serialisation error: drop the event, never the request.
            log.debug("analytics event {} dropped: {}", event.eventName, e.javaClass.simpleName)
        }
    }

    private fun send(body: String) {
        try {
            client.post()
                .uri("$endpoint?measurement_id={id}&api_secret={secret}", measurementId, apiSecret)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .toBodilessEntity()
        } catch (e: Exception) {
            // The type only: the request URL carries the API secret.
            log.debug("analytics event not delivered: {}", e.javaClass.simpleName)
        }
    }

    @PreDestroy
    fun shutdown() {
        (executor as? ThreadPoolExecutor)?.shutdown()
    }

    companion object {
        const val ENDPOINT = "https://region1.google-analytics.com/mp/collect"
        val TIMEOUT: Duration = Duration.ofSeconds(3)

        private fun defaultExecutor(): Executor = ThreadPoolExecutor(
            1, 1, 0, TimeUnit.SECONDS, ArrayBlockingQueue(200),
            { r -> Thread(r, "ga4-analytics").apply { isDaemon = true } },
            ThreadPoolExecutor.AbortPolicy(),
        )
    }
}
