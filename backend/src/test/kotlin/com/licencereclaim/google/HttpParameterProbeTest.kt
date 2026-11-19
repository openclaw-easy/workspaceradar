package com.licencereclaim.google

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.QueueDispatcher
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.web.client.RestClient
import java.time.LocalDate

/** Spec 2026-11-19 §1, ruling 164: what one probe of the optional usage parameters makes of Google's answer. */
class HttpParameterProbeTest {
    private lateinit var server: MockWebServer
    private val recorded = mutableListOf<Pair<String, Int>>()
    private val date = LocalDate.of(2026, 9, 16)
    private val keys = ActivitySignalMapper.MAIL_APP_SIGNAL_KEYS

    @BeforeEach
    fun start() {
        server = MockWebServer()
        (server.dispatcher as QueueDispatcher).setFailFast(true)
        server.start()
    }

    @AfterEach
    fun stop() = server.shutdown()

    private fun client() = HttpGoogleWorkspaceClient(
        restClient = RestClient.builder().build(), accessToken = { "t" }, customerId = "C1",
        rawRecorder = RawResponseRecorder { _, endpoint, _, _, status -> recorded += endpoint to status },
        adminBaseUrl = server.url("").toString().trimEnd('/'), licensingBaseUrl = server.url("").toString().trimEnd('/'),
        maxAttempts = 2, baseBackoffMs = 1L,
    )

    private fun json(status: Int, body: String) = MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body)

    @Test
    fun `rows back means Google accepted the names, asked for one row of those keys only`() {
        server.enqueue(json(200, """{"usageReports":[{"entity":{"profileId":"1"},"parameters":[]}]}"""))
        assertThat(client().probeUsageParameters(date, keys)).isEqualTo(ParameterProbe.ACCEPTED)
        val path = server.takeRequest().path!!
        assertThat(path).startsWith("/admin/reports/v1/usage/users/all/dates/2026-09-16?maxResults=1&parameters=")
            .endsWith("parameters=${keys.joinToString(",")}")
        assertThat(recorded).containsExactly("userUsageReport.get" to 200)
    }

    @Test
    fun `a 400 that is not the not-landed answer is a refused name`() {
        server.enqueue(json(400, """{"error":{"code":400,"message":"Invalid value '[gmail:timestamp_last_imap]'. Values must match the format"}}"""))
        assertThat(client().probeUsageParameters(date, keys)).isEqualTo(ParameterProbe.REJECTED)
    }

    @Test
    fun `the not-landed 400, a 404 and a 200 with only a not-landed warning say nothing about the names`() {
        server.enqueue(json(400, """{"error":{"code":400,"message":"Data for dates later than 2026-09-15 is not yet available. Please check back later"}}"""))
        server.enqueue(json(404, """{"error":{"code":404}}"""))
        server.enqueue(json(200, """{"warnings":[{"code":"DATA_NOT_AVAILABLE","message":"not yet"}]}"""))
        repeat(3) { assertThat(client().probeUsageParameters(date, keys)).isEqualTo(ParameterProbe.NOT_LANDED) }
    }

    @Test
    fun `a landed date with no rows and no warning accepted the names`() {
        server.enqueue(json(200, """{"kind":"admin#reports#usageReports"}"""))
        assertThat(client().probeUsageParameters(date, keys)).isEqualTo(ParameterProbe.ACCEPTED)
    }

    @Test
    fun `retries exhausted, a refused permission or an odd status is unavailable, never a refusal`() {
        server.enqueue(json(503, "{}")); server.enqueue(json(503, "{}"))
        assertThat(client().probeUsageParameters(date, keys)).isEqualTo(ParameterProbe.UNAVAILABLE)
        server.enqueue(json(403, """{"error":{"code":403,"errors":[{"reason":"forbidden"}]}}"""))
        assertThat(client().probeUsageParameters(date, keys)).isEqualTo(ParameterProbe.UNAVAILABLE)
        server.enqueue(json(418, "{}"))
        assertThat(client().probeUsageParameters(date, keys)).isEqualTo(ParameterProbe.UNAVAILABLE)
    }
}
