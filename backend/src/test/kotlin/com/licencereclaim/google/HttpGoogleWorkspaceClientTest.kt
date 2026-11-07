package com.licencereclaim.google

import com.fasterxml.jackson.databind.ObjectMapper
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.web.client.RestClient
import java.time.LocalDate

/**
 * HTTP-specific behaviour that the shared [GoogleClientContractTest] can't express: retry
 * classification (Review Focus 4), pagination, and the raw-response recorder (Ruling 2).
 */
class HttpGoogleWorkspaceClientTest {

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

    private fun client(
        rawRecorder: RawResponseRecorder = RawResponseRecorder { _, _, _, _, _ -> },
        maxAttempts: Int = 3,
        baseBackoffMs: Long = 5L,
        maxBackoffMs: Long = GoogleRetry.DEFAULT_MAX_BACKOFF_MS,
        maxRetryAfterMs: Long = GoogleRetry.DEFAULT_MAX_RETRY_AFTER_MS,
    ): HttpGoogleWorkspaceClient {
        val baseUrl = server.url("").toString().trimEnd('/')
        return HttpGoogleWorkspaceClient(
            restClient = RestClient.builder().build(),
            accessToken = { "test-token" },
            customerId = "C123",
            rawRecorder = rawRecorder,
            adminBaseUrl = baseUrl,
            licensingBaseUrl = baseUrl,
            maxAttempts = maxAttempts,
            baseBackoffMs = baseBackoffMs,
            maxBackoffMs = maxBackoffMs,
            maxRetryAfterMs = maxRetryAfterMs,
        )
    }

    // ---- One user's report ----

    private val quota = listOf("accounts:used_quota_in_mb")
    private val onDate = LocalDate.of(2026, 9, 16)

    private fun quotaRow(profileId: String, mb: String = "2048") =
        """{"date":"2026-09-16","entity":{"type":"USER_ACCOUNT","profileId":"$profileId"},"parameters":[{"name":"accounts:used_quota_in_mb","intValue":"$mb"}]}"""

    private fun recordingBodies(): Pair<MutableList<String>, RawResponseRecorder> {
        val bodies = mutableListOf<String>()
        return bodies to RawResponseRecorder { _, _, _, body, _ -> bodies += body }
    }

    @Test
    fun `one user's report asks for that user alone, in one request, with only the parameters given`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"nextPageToken":"more","usageReports":[${quotaRow("1001")}]}"""))

        val report = client().getSingleUserUsageReport(onDate, quota, "1001")

        assertThat(report.hasData).isTrue()
        assertThat(report.rows.single().parameters).containsEntry("accounts:used_quota_in_mb", "2048")
        assertThat(server.requestCount).describedAs("never follows nextPageToken").isEqualTo(1)
        assertThat(server.takeRequest().path).isEqualTo("/admin/reports/v1/usage/users/1001/dates/2026-09-16?parameters=accounts:used_quota_in_mb")
    }

    @Test
    fun `the user id is encoded as one path segment`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"usageReports":[]}"""))

        client().getSingleUserUsageReport(onDate, quota, "a/b c?d")

        assertThat(server.takeRequest().path).startsWith("/admin/reports/v1/usage/users/a%2Fb%20c%3Fd/dates/2026-09-16?")
    }

    @Test
    fun `an id that would ask for everyone, or for nobody in particular, is refused before any request`() {
        for (id in listOf("all", "ALL", "", "  ")) {
            assertThatThrownBy { client().getSingleUserUsageReport(onDate, quota, id) }.describedAs(id).isInstanceOf(IllegalArgumentException::class.java)
        }
        assertThat(server.requestCount).isZero()
    }

    @Test
    fun `a date that has not landed is an empty report, by 404 or by Google's not-yet-available 400`() {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"code":404}}"""))
        assertThat(client().getSingleUserUsageReport(onDate, quota, "1001").availability).isEqualTo(UsageAvailability.NONE)

        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"code":400,"message":"Data for dates later than 2026-09-14 is not yet available. Please check back later"}}"""))
        assertThat(client().getSingleUserUsageReport(onDate, quota, "1001").availability).isEqualTo(UsageAvailability.NONE)
    }

    @Test
    fun `a partial-data warning is kept, so the caller does not read the row`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"warnings":[{"code":"PARTIAL_DATA_AVAILABLE"}],"usageReports":[${quotaRow("1001")}]}"""))

        val report = client().getSingleUserUsageReport(onDate, quota, "1001")

        assertThat(report.availability).isEqualTo(UsageAvailability.PARTIAL)
        assertThat(report.hasData).isFalse()
    }

    @Test
    fun `any other refusal of the request throws, for the caller to treat as unknown`() {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"code":400,"message":"Invalid value for parameters"}}"""))

        assertThatThrownBy { client().getSingleUserUsageReport(onDate, quota, "1001") }.isInstanceOf(PermanentGoogleException::class.java)
    }

    @Test
    fun `the evidence keeps Google's literal answer when it names only that user`() {
        val (bodies, recorder) = recordingBodies()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"usageReports":[${quotaRow("1001")}]}"""))

        client(rawRecorder = recorder).getSingleUserUsageReport(onDate, quota, "1001")

        assertThat(bodies.single()).contains("1001").contains("2048")
    }

    @Test
    fun `an answer naming anyone else is no data for that user either, since no figure may come from a response not kept`() {
        val (bodies, recorder) = recordingBodies()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"usageReports":[${quotaRow("1001")},${quotaRow("9009", "7777")}]}"""))

        val report = client(rawRecorder = recorder).getSingleUserUsageReport(onDate, quota, "1001")

        assertThat(report.rows).isEmpty()
        assertThat(report.hasData).isFalse()
        assertThat(bodies.single()).doesNotContain("9009").doesNotContain("7777").doesNotContain("2048")
    }

    @Test
    fun `an answer that is not kept is logged as a warning naming no user, so a silent walk-back can be seen`() {
        val logger = org.slf4j.LoggerFactory.getLogger(HttpGoogleWorkspaceClient::class.java) as ch.qos.logback.classic.Logger
        val appender = ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>().apply { start() }
        logger.addAppender(appender)
        try {
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"usageReports":[${quotaRow("1001")},${quotaRow("9009", "7777")}]}"""))
            client().getSingleUserUsageReport(onDate, quota, "1001")
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"usageReports":[${quotaRow("1001")}]}"""))
            client().getSingleUserUsageReport(onDate, quota, "1001")
        } finally {
            logger.detachAppender(appender)
        }
        val warnings = appender.list.filter { it.level == ch.qos.logback.classic.Level.WARN }.map { it.formattedMessage }
        assertThat(warnings).describedAs("one warning, for the answer not kept").hasSize(1)
        assertThat(warnings.single()).contains("2026-09-16").contains("2 rows").doesNotContain("1001").doesNotContain("9009").doesNotContain("7777")
    }

    @Test
    fun `an answer about someone else alone is an empty report`() {
        val (bodies, recorder) = recordingBodies()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"usageReports":[${quotaRow("9009", "7777")}]}"""))

        assertThat(client(rawRecorder = recorder).getSingleUserUsageReport(onDate, quota, "1001").rows).isEmpty()
        assertThat(bodies.single()).doesNotContain("9009").doesNotContain("7777")
    }

    @Test
    fun `an answer whose rows cannot be checked is not kept, and reads as no figure`() {
        val (bodies, recorder) = recordingBodies()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"usageReports":{"a":"9009"}}"""))

        assertThat(client(rawRecorder = recorder).getSingleUserUsageReport(onDate, quota, "1001").hasData).isFalse()
        assertThat(bodies.single()).doesNotContain("9009")
    }

    @Test
    fun `an answer that is not JSON is not kept, and throws rather than reading as empty`() {
        val (bodies, recorder) = recordingBodies()
        server.enqueue(MockResponse().setResponseCode(200).setBody("not json 9009"))

        assertThatThrownBy { client(rawRecorder = recorder).getSingleUserUsageReport(onDate, quota, "1001") }.isInstanceOf(PermanentGoogleException::class.java)
        assertThat(bodies.single()).doesNotContain("9009")
    }

    // ---- B10: the snapshot probe ----

    private val oneRow = """{"kind":"admin#reports#usageReports","nextPageToken":"more",
        "usageReports":[{"date":"2026-09-16","entity":{"type":"USER_ACCOUNT","profileId":"1001"},
          "parameters":[{"name":"accounts:last_login_time","datetimeValue":"2026-09-16T08:00:00.000Z"}]}]}"""

    private val probeParams = listOf("accounts:last_login_time")

    /** It used to download the whole report -- every page, stored as evidence -- up to six times. */
    @Test
    fun `probing a date asks for one row, reads one page, and says whether the date has data`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(oneRow))

        assertThat(client().usageAvailability(LocalDate.of(2026, 9, 16), probeParams)).isEqualTo(UsageAvailability.COMPLETE)

        assertThat(server.requestCount).describedAs("never follows nextPageToken").isEqualTo(1)
        assertThat(server.takeRequest().path).contains("/usage/users/all/dates/2026-09-16").contains("maxResults=1&")
            .contains("parameters=accounts:last_login_time")
    }

    @Test
    fun `a probe of a date not landed or empty is no data, and one flagged partial is partial`() {
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"usageReports":[]}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody(oneRow.replace("\"nextPageToken\":\"more\",", "\"warnings\":[{\"code\":\"PARTIAL_DATA_AVAILABLE\"}],")))
        // Flagged, but with no rows at all: nothing to use, so no data rather than partial.
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"warnings":[{"code":"DATA_NOT_AVAILABLE"}],"usageReports":[]}"""))

        val date = LocalDate.of(2026, 9, 16)
        assertThat(client().usageAvailability(date, probeParams)).isEqualTo(UsageAvailability.NONE)
        assertThat(client().usageAvailability(date, probeParams)).isEqualTo(UsageAvailability.NONE)
        assertThat(client().usageAvailability(date, probeParams)).isEqualTo(UsageAvailability.PARTIAL)
        assertThat(client().usageAvailability(date, probeParams)).isEqualTo(UsageAvailability.NONE)
    }

    /**
     * 2026-10-10 audit: the probe asked only for `accounts:last_login_time`. Accounts data can
     * land a day before Gmail/Drive's, so the probe said "yes", the scan's full-parameter report
     * for that date then carried a partial-data warning and was dropped, and with the snapshot
     * dropped every seat was UNKNOWN. The probe now asks for exactly what the scan will, and a
     * fully landed older date is preferred to a partial newer one.
     */
    @Test
    fun `the snapshot resolver probes with the scan's own parameters and prefers a fully landed older date`() {
        val params = ActivitySignalMapper().parameterNames()
        server.enqueue(MockResponse().setResponseCode(200).setBody(oneRow.replace("\"nextPageToken\":\"more\",", "\"warnings\":[{\"code\":\"PARTIAL_DATA_AVAILABLE\"}],")))
        server.enqueue(MockResponse().setResponseCode(200).setBody(oneRow))

        val resolved = SnapshotDateResolver(client(), params).resolve(LocalDate.of(2026, 9, 20))

        assertThat(resolved).isEqualTo(LocalDate.of(2026, 9, 17))
        repeat(2) {
            assertThat(server.takeRequest().path).contains("parameters=${params.joinToString(",")}")
        }
    }

    /** Google's real body for a date that hasn't landed (as reported by GAM users, March 2025). */
    private val notYetAvailable = MockResponse().setResponseCode(400).setBody(
        """{"error":{"code":400,"message":"Data for dates later than 2026-09-14 is not yet available. Please check back later",
            "errors":[{"message":"Data for dates later than 2026-09-14 is not yet available. Please check back later",
            "domain":"global","reason":"invalid"}],"status":"INVALID_ARGUMENT"}}""",
    )

    /**
     * Pre-launch audit blocker: Google answers a date that has not landed with a 400, not the
     * 404 the fake client modelled. As a permanent error it failed the whole scan on the
     * resolver's first probe; it must read as "not landed", exactly like the 404.
     */
    @Test
    fun `Google's 400 for a date not yet available is data that has not landed, not an error`() {
        server.enqueue(notYetAvailable)
        server.enqueue(notYetAvailable)

        assertThat(client(maxAttempts = 5).usageAvailability(LocalDate.of(2026, 9, 16), probeParams)).isEqualTo(UsageAvailability.NONE)
        val report = client(maxAttempts = 5).getUserUsageReport(LocalDate.of(2026, 9, 16), listOf("accounts:last_login_time"))
        assertThat(report.hasData).isFalse()
        assertThat(server.requestCount).describedAs("never retried").isEqualTo(2)
    }

    /** The resolver end to end over HTTP: the two newest dates 400, the third has data. */
    @Test
    fun `the snapshot resolver moves past not-yet-available dates to the newest one with data`() {
        server.enqueue(notYetAvailable)
        server.enqueue(notYetAvailable)
        server.enqueue(MockResponse().setResponseCode(200).setBody(oneRow))

        val resolved = SnapshotDateResolver(client()).resolve(LocalDate.of(2026, 9, 20))

        assertThat(resolved).isEqualTo(LocalDate.of(2026, 9, 16))
    }

    /**
     * Google's own bodies from the first completed-connection live scan (2026-10-13), trimmed to
     * one parameter: the newest date not yet available, then six days each carrying a row and a
     * Gmail partial-data warning that never cleared. Every date was refused, so the scan failed
     * NO_USAGE_DATA with data in hand. It now resolves to the freshest partly landed date.
     */
    @Test
    fun `when Google flags every recent date partial, the resolver settles on the freshest one`() {
        fun partialFor(date: String) = MockResponse().setResponseCode(200).setBody(
            """{"kind":"admin#reports#usageReports",
                "warnings":[{"code":"PARTIAL_DATA_AVAILABLE",
                  "data":[{"key":"date","value":"$date"},{"key":"application","value":"gmail"}],
                  "message":"Data for date $date for application gmail is not available right now, please try again after a few hours."}],
                "usageReports":[{"date":"$date","entity":{"type":"USER_ACCOUNT","profileId":"1001"},
                  "parameters":[{"name":"accounts:last_login_time","datetimeValue":"2026-10-10T21:25:32.000Z"}]}]}""",
        )
        server.enqueue(notYetAvailable)
        listOf("2026-10-10", "2026-10-09", "2026-10-08", "2026-10-07", "2026-10-06").forEach { server.enqueue(partialFor(it)) }

        val resolved = SnapshotDateResolver(client(), probeParams).resolve(LocalDate.of(2026, 10, 13))

        assertThat(resolved).isEqualTo(LocalDate.of(2026, 10, 10))
        assertThat(server.requestCount).describedAs("looked for a fully landed date first").isEqualTo(6)
    }

    @Test
    fun `any other 400 is still a permanent error, and so is not-yet-available on a later page`() {
        server.enqueue(
            MockResponse().setResponseCode(400)
                .setBody("""{"error":{"code":400,"message":"Invalid value 'foo:bar'. Values must match the following regular expression","errors":[{"reason":"invalid"}]}}"""),
        )
        assertThatThrownBy { client().usageAvailability(LocalDate.of(2026, 9, 16), probeParams) }
            .isInstanceOf(PermanentGoogleException::class.java)

        server.enqueue(MockResponse().setResponseCode(200).setBody(oneRow.replace("\"nextPageToken\":\"more\",", "\"nextPageToken\":\"PAGE2\",")))
        server.enqueue(notYetAvailable)
        assertThatThrownBy {
            client().getUserUsageReport(LocalDate.of(2026, 9, 16), listOf("accounts:last_login_time"))
        }.isInstanceOf(PermanentGoogleException::class.java)
    }

    /** Google's "never signed in" is 1970-01-01, not an absent field. */
    @Test
    fun `a user who has never signed in has no last login time, not 1 January 1970`() {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"users":[
                    {"id":"1","primaryEmail":"new@x.test","creationTime":"2026-09-01T00:00:00.000Z","lastLoginTime":"1970-01-01T00:00:00.000Z"},
                    {"id":"2","primaryEmail":"old@x.test","creationTime":"2025-01-01T00:00:00.000Z","lastLoginTime":"2026-09-10T09:00:00.000Z"}
                   ]}""",
            ),
        )

        val users = client().listUsers().associateBy { it.id }

        assertThat(users.getValue("1").lastLoginTime).isNull()
        assertThat(users.getValue("2").lastLoginTime).isEqualTo(java.time.Instant.parse("2026-09-10T09:00:00Z"))
    }

    // ---- backoff sized to Google's quota windows (pre-launch audit) ----

    /** Google says how long to wait; waiting less just spends another attempt on a 429. */
    @Test
    fun `a Retry-After from Google is the least the retry waits`() {
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "1"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"users":[]}"""))

        val started = System.nanoTime()
        client(maxAttempts = 3).listUsers()
        val waitedMs = (System.nanoTime() - started) / 1_000_000

        assertThat(waitedMs).isGreaterThanOrEqualTo(950L)
        assertThat(server.requestCount).isEqualTo(2)
    }

    /** A huge or hostile Retry-After can never park a scan thread beyond the cap -- since the
     *  2026-10-10 audit its own cap ([GoogleRetry.DEFAULT_MAX_RETRY_AFTER_MS]), shrunk here. */
    @Test
    fun `a Retry-After beyond the cap is capped`() {
        server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "3600"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"users":[]}"""))

        val started = System.nanoTime()
        client(maxAttempts = 3, maxBackoffMs = 50, maxRetryAfterMs = 50).listUsers()

        assertThat((System.nanoTime() - started) / 1_000_000).isLessThan(2_000L)
    }

    /**
     * Admin SDK quotas refill per minute. The old schedule gave up after about 4 s, failing a
     * scan over a burst that would have cleared. The default waits must span a full minute.
     */
    @Test
    fun `the default retry schedule outlasts a one-minute quota window`() {
        val shortestTotalWaitMs = (0 until GoogleRetry.DEFAULT_MAX_ATTEMPTS - 1).sumOf { attempt ->
            ((1L shl attempt) * GoogleRetry.DEFAULT_BASE_BACKOFF_MS).coerceAtMost(GoogleRetry.DEFAULT_MAX_BACKOFF_MS)
        }
        assertThat(shortestTotalWaitMs).isGreaterThanOrEqualTo(60_000L)
    }

    // ---- Review Focus 4: retry classification ----

    @Test
    fun `a 429 that succeeds on retry returns the eventual data, not an empty report`() {
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"code":429}}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody(usageReportBody("2026-09-16")))

        val report = client().getUserUsageReport(LocalDate.of(2026, 9, 16), listOf("accounts:last_login_time"))

        assertThat(report.hasData).isTrue()
        assertThat(report.rows).hasSize(1)
        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun `a 503 that succeeds on retry returns the eventual data`() {
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setResponseCode(200).setBody(usageReportBody("2026-09-16")))

        val report = client().getUserUsageReport(LocalDate.of(2026, 9, 16), listOf("accounts:last_login_time"))

        assertThat(report.hasData).isTrue()
    }

    @Test
    fun `retries exhausted propagates RetryableGoogleException rather than degrading to an empty report`() {
        repeat(5) { server.enqueue(MockResponse().setResponseCode(500)) }

        assertThatThrownBy {
            client(maxAttempts = 3).getUserUsageReport(LocalDate.of(2026, 9, 16), listOf("accounts:last_login_time"))
        }.isInstanceOf(RetryableGoogleException::class.java)

        assertThat(server.requestCount).isEqualTo(3)
    }

    /**
     * The Admin SDK reports quota exhaustion as a 403, not a 429. Treated as permanent, one
     * burst failed the whole scan -- and on an optional read told the admin to grant a
     * permission they already had.
     */
    @Test
    fun `a 403 whose reason is a rate limit is retried like a 429`() {
        listOf("userRateLimitExceeded", "rateLimitExceeded", "quotaExceeded").forEach { reason ->
            server.enqueue(
                MockResponse().setResponseCode(403)
                    .setBody("""{"error":{"code":403,"message":"Quota exceeded","errors":[{"domain":"usageLimits","reason":"$reason"}]}}"""),
            )
            server.enqueue(MockResponse().setResponseCode(200).setBody(usageReportBody("2026-09-16")))

            val report = client().getUserUsageReport(LocalDate.of(2026, 9, 16), listOf("accounts:last_login_time"))

            assertThat(report.hasData).describedAs(reason).isTrue()
        }
        assertThat(server.requestCount).isEqualTo(6)
    }

    @Test
    fun `a 403 that is a real permission refusal is still permanent and never retried`() {
        server.enqueue(
            MockResponse().setResponseCode(403)
                .setBody("""{"error":{"code":403,"message":"Not Authorized","errors":[{"domain":"global","reason":"forbidden"}]}}"""),
        )

        assertThatThrownBy { client(maxAttempts = 5).listUsers() }.isInstanceOf(PermanentGoogleException::class.java)
        assertThat(server.requestCount).isEqualTo(1)
    }

    /**
     * The exception message is logged and stored as the job's failure detail. Google error
     * bodies can name users, so only Google's reason code goes in it; the body is evidence.
     */
    @Test
    fun `a permanent error names Google's reason, never the response body`() {
        server.enqueue(
            MockResponse().setResponseCode(404)
                .setBody("""{"error":{"code":404,"message":"Resource Not Found: jane.doe@example.com","errors":[{"reason":"notFound"}]}}"""),
        )

        assertThatThrownBy { client(maxAttempts = 5).listUsers() }
            .isInstanceOf(PermanentGoogleException::class.java)
            .hasMessageContaining("404 (notFound)")
            .hasMessageNotContaining("jane.doe")
    }

    @Test
    fun `a non-429 4xx is a permanent error and is never retried`() {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"code":400}}"""))

        assertThatThrownBy {
            client(maxAttempts = 5).listUsers()
        }.isInstanceOf(PermanentGoogleException::class.java)

        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun `a socket-level failure retries like a 5xx rather than escaping the retry boundary`() {
        // Generous headroom against a JDK HttpClient's own internal one-shot connection
        // retry, so this exercises OUR retry loop, not an incidental lower-level one.
        repeat(4) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START)) }
        server.enqueue(MockResponse().setResponseCode(200).setBody(usageReportBody("2026-09-16")))

        val report = client(maxAttempts = 5).getUserUsageReport(LocalDate.of(2026, 9, 16), listOf("accounts:last_login_time"))

        assertThat(report.hasData).isTrue()
    }

    @Test
    fun `a socket-level failure that never recovers exhausts retries as RetryableGoogleException, not an unclassified crash`() {
        repeat(10) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START)) }

        assertThatThrownBy {
            client(maxAttempts = 3).getUserUsageReport(LocalDate.of(2026, 9, 16), listOf("accounts:last_login_time"))
        }.isInstanceOf(RetryableGoogleException::class.java)
    }

    @Test
    fun `a malformed payload is a permanent error, not an unclassified crash`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("not json at all"))

        assertThatThrownBy {
            client(maxAttempts = 5).listUsers()
        }.isInstanceOf(PermanentGoogleException::class.java)

        // a parse failure is not a Google outage: it must not be retried
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun `an object-shaped users field is guarded like the report path, not an unclassified NPE`() {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"kind":"admin#directory#users","users":{"unexpected":"shape"}}"""),
        )

        val users = client().listUsers()

        assertThat(users).isEmpty()
    }

    // ---- "data has not landed yet" must never look like an error ----

    @Test
    fun `a 404 for a usage report date is data that has not landed, not an error`() {
        server.enqueue(MockResponse().setResponseCode(404))

        val report = client().getUserUsageReport(LocalDate.of(2026, 9, 23), listOf("accounts:last_login_time"))

        assertThat(report.hasData).isFalse()
        assertThat(report.rows).isEmpty()
    }

    @Test
    fun `an empty usageReports array is data that has not landed, not an error`() {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"kind":"admin#reports#usageReports","usageReports":[]}"""),
        )

        val report = client().getUserUsageReport(LocalDate.of(2026, 9, 23), listOf("accounts:last_login_time"))

        assertThat(report.hasData).isFalse()
        assertThat(report.rows).isEmpty()
    }

    @Test
    fun `an absent usageReports field is also treated as data that has not landed`() {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"kind":"admin#reports#usageReports"}"""),
        )

        val report = client().getUserUsageReport(LocalDate.of(2026, 9, 23), listOf("accounts:last_login_time"))

        assertThat(report.hasData).isFalse()
    }

    /**
     * Google answers 200 with rows for a date that has only partly landed, and says so only in
     * `warnings`. Its rows are kept (live scan, 2026-10-13) but the report is PARTIAL, never
     * complete data: reading it as complete would judge every user missing from it on older
     * data, at HIGH confidence -- the false-dormant verdict this product exists to avoid.
     */
    @Test
    fun `a report Google flags as partial or unavailable keeps its rows but is not complete data`() {
        listOf("PARTIAL_DATA_AVAILABLE", "DATA_NOT_AVAILABLE").forEach { code ->
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"kind":"admin#reports#usageReports",
                        "warnings":[{"code":"$code","message":"Data for dates later than 2026-09-15 is not yet available."}],
                        "usageReports":[
                          {"date":"2026-09-16","entity":{"type":"USER_ACCOUNT","profileId":"1001"},
                           "parameters":[{"name":"accounts:last_login_time","datetimeValue":"2026-09-16T08:00:00.000Z"}]}
                        ]}""",
                ),
            )

            val report = client().getUserUsageReport(LocalDate.of(2026, 9, 16), listOf("accounts:last_login_time"))

            assertThat(report.hasData).describedAs(code).isFalse()
            assertThat(report.availability).describedAs(code).isEqualTo(UsageAvailability.PARTIAL)
            assertThat(report.rows.map { it.userId }).describedAs(code).containsExactly("1001")
        }
    }

    @Test
    fun `a warning that is not about data availability leaves the report usable`() {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"kind":"admin#reports#usageReports",
                    "warnings":[{"code":"SOMETHING_ELSE","message":"unrelated"}],
                    "usageReports":[
                      {"date":"2026-09-16","entity":{"type":"USER_ACCOUNT","profileId":"1001"},
                       "parameters":[{"name":"accounts:last_login_time","datetimeValue":"2026-09-16T08:00:00.000Z"}]}
                    ]}""",
            ),
        )

        assertThat(client().getUserUsageReport(LocalDate.of(2026, 9, 16), listOf("accounts:last_login_time")).hasData).isTrue()
    }

    @Test
    fun `a 404 on a later page is a permanent error, not the end of a partial report`() {
        // Page 1 has real rows AND a nextPageToken -- only reachable through pagination, so a
        // 404 here can never mean "data hasn't landed": page 1 just proved it has.
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"kind":"admin#reports#usageReports","usageReports":[
                      {"date":"2026-09-16","entity":{"type":"USER_ACCOUNT","profileId":"1001"},
                       "parameters":[{"name":"accounts:last_login_time","datetimeValue":"2026-09-16T08:00:00.000Z"}]}
                    ],"nextPageToken":"PAGE2"}""",
            ),
        )
        server.enqueue(MockResponse().setResponseCode(404))

        assertThatThrownBy {
            client().getUserUsageReport(LocalDate.of(2026, 9, 16), listOf("accounts:last_login_time"))
        }.isInstanceOf(PermanentGoogleException::class.java)
    }

    // ---- pagination ----

    /** Google's page tokens are opaque and may carry `+`, `/`, `=` -- a `+` sent raw reaches
     *  Google as a space, and a `{` was read as a URI template variable. */
    @Test
    fun `a page token is sent back to Google exactly as it was received`() {
        val token = "AbC+d/e=={x}"
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"users":[{"id":"1","primaryEmail":"a@x.test","creationTime":"2025-01-01T00:00:00.000Z"}],
                    "nextPageToken":"$token"}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"users":[{"id":"2","primaryEmail":"b@x.test","creationTime":"2025-01-01T00:00:00.000Z"}]}""",
            ),
        )

        assertThat(client().listUsers()).hasSize(2)

        server.takeRequest()
        assertThat(server.takeRequest().requestUrl!!.queryParameter("pageToken")).isEqualTo(token)
    }

    @Test
    fun `pagination assembles users across pages via nextPageToken`() {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"kind":"admin#directory#users","users":[${userJson("1001", "alice@fixture.example")}],"nextPageToken":"PAGE2"}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"kind":"admin#directory#users","users":[${userJson("1002", "bob@fixture.example")}]}""",
            ),
        )

        val users = client().listUsers()

        assertThat(users).extracting<String> { it.id }.containsExactlyInAnyOrder("1001", "1002")
        assertThat(server.requestCount).isEqualTo(2)
        // A dropped pageToken would re-request page 1 forever -- both requests being enqueued
        // and consumed proves nothing about *which* URL was requested, so assert it directly.
        server.takeRequest()
        val secondRequest = server.takeRequest()
        assertThat(secondRequest.path).contains("pageToken=PAGE2")
    }

    @Test
    fun `pagination assembles licence assignments across pages via nextPageToken`() {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"kind":"licensing#licenseAssignmentList","items":[${licenceJson("1001", "1010020027")}],"nextPageToken":"PAGE2"}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"kind":"licensing#licenseAssignmentList","items":[${licenceJson("1002", "1010020027")}]}""",
            ),
        )

        val assignments = client().listLicenceAssignments()

        assertThat(assignments).extracting<String> { it.userId }.containsExactlyInAnyOrder("1001", "1002")
        assertThat(server.requestCount).isEqualTo(2)
        server.takeRequest()
        val secondRequest = server.takeRequest()
        assertThat(secondRequest.path).contains("pageToken=PAGE2")
    }

    // ---- Ruling 2: raw response recorder ----

    @Test
    fun `the raw recorder is called once per page with the literal body and the real http status`() {
        val calls = mutableListOf<RawCall>()
        val recorder = RawResponseRecorder { api, endpoint, params, body, status ->
            calls += RawCall(api, endpoint, params, body, status)
        }
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"kind":"admin#directory#users","users":[${userJson("1001", "alice@fixture.example")}],"nextPageToken":"PAGE2"}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"kind":"admin#directory#users","users":[${userJson("1002", "bob@fixture.example")}]}""",
            ),
        )

        client(rawRecorder = recorder).listUsers()

        assertThat(calls).hasSize(2)
        assertThat(calls).allSatisfy {
            assertThat(it.status).isEqualTo(200)
            assertThat(it.api).isEqualTo("directory")
        }
        assertThat(calls[0].body).contains("1001")
        assertThat(calls[1].body).contains("1002")
    }

    @Test
    fun `the raw recorder also sees a failed attempt's literal status before the retry succeeds`() {
        val calls = mutableListOf<RawCall>()
        val recorder = RawResponseRecorder { api, endpoint, params, body, status ->
            calls += RawCall(api, endpoint, params, body, status)
        }
        server.enqueue(MockResponse().setResponseCode(429))
        server.enqueue(MockResponse().setResponseCode(200).setBody(usageReportBody("2026-09-16")))

        client(rawRecorder = recorder).getUserUsageReport(LocalDate.of(2026, 9, 16), listOf("accounts:last_login_time"))

        assertThat(calls.map { it.status }).containsExactly(429, 200)
        assertThat(calls).allSatisfy { assertThat(it.api).isEqualTo("reports") }
    }

    /**
     * Fix-wave regression 1: `scan_evidence.response_body` is `jsonb not null`, and Google's
     * literal body for a 502/503 from its own front end is routinely an HTML error page, not
     * JSON. Recording that as-is would fail the repository's `?::jsonb` cast with a
     * [org.springframework.dao.DataAccessException] -- not a [RetryableGoogleException], so
     * [GoogleRetry] would not retry it, turning the exact transient this retry logic exists
     * for into a hard failure, and losing the evidence row in the process. The recorded body
     * must always be valid JSON, wrapped as `{"raw": "..."}` when the literal body isn't --
     * and the retry/eventual-success path must be completely unaffected by that wrapping.
     */
    @Test
    fun `a non-JSON 5xx body -- an HTML error page -- is still recorded as valid JSON, and the call is still retried`() {
        val calls = mutableListOf<RawCall>()
        val recorder = RawResponseRecorder { api, endpoint, params, body, status ->
            calls += RawCall(api, endpoint, params, body, status)
        }
        server.enqueue(
            MockResponse().setResponseCode(502)
                .setBody("<html><body><h1>502 Bad Gateway</h1></body></html>"),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"kind":"admin#directory#users","users":[]}"""))

        client(rawRecorder = recorder).listUsers()

        assertThat(calls).hasSize(2)
        val failedCall = calls.first { it.status == 502 }
        // Must parse as JSON -- this is exactly what a real ?::jsonb insert requires.
        val parsed = ObjectMapper().readTree(failedCall.body)
        assertThat(parsed["raw"].asText()).contains("502 Bad Gateway")
    }

    @Test
    fun `an empty body -- readTree returns null rather than throwing -- is also wrapped as valid JSON`() {
        val calls = mutableListOf<RawCall>()
        val recorder = RawResponseRecorder { api, endpoint, params, body, status ->
            calls += RawCall(api, endpoint, params, body, status)
        }
        // A 500 with no body at all -- MockWebServer's default body is empty -- exercises the
        // same fallback performGet's `?: RawResponse(0, "")` covers for a null exchange result.
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"kind":"admin#directory#users","users":[]}"""))

        client(rawRecorder = recorder).listUsers()

        val failedCall = calls.first { it.status == 500 }
        // readTree("") returns null rather than throwing -- the fix must check for that null
        // result explicitly, not just a caught exception, or an empty body slips through
        // unwrapped and still fails a real ?::jsonb cast.
        val parsed = ObjectMapper().readTree(failedCall.body)
        assertThat(parsed["raw"].asText()).isEmpty()
    }

    @Test
    fun `retries exhausted against a persistently non-JSON 5xx body still classifies as retryable, evidence intact`() {
        repeat(5) {
            server.enqueue(MockResponse().setResponseCode(503).setBody("<html>upstream error</html>"))
        }
        val calls = mutableListOf<RawCall>()
        val recorder = RawResponseRecorder { api, endpoint, params, body, status ->
            calls += RawCall(api, endpoint, params, body, status)
        }

        assertThatThrownBy {
            client(rawRecorder = recorder, maxAttempts = 3).listUsers()
        }.isInstanceOf(RetryableGoogleException::class.java)

        // Every attempt recorded, every one valid JSON -- the JSON-safety fix does not change
        // 503's retryable classification at all.
        assertThat(calls).hasSize(3)
        assertThat(calls).allSatisfy {
            assertThat(it.status).isEqualTo(503)
            ObjectMapper().readTree(it.body) // does not throw
        }
    }

    @Test
    fun `a recorder failure is not swallowed`() {
        val recorder = RawResponseRecorder { _, _, _, _, _ -> throw IllegalStateException("boom") }
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"kind":"admin#directory#users","users":[]}"""))

        assertThatThrownBy { client(rawRecorder = recorder).listUsers() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("boom")
    }

    // ---- request shape ----

    @Test
    fun `sends the bearer token from the access token supplier`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"kind":"admin#directory#users","users":[]}"""))

        client(rawRecorder = RawResponseRecorder { _, _, _, _, _ -> }).listUsers()

        val request = server.takeRequest()
        assertThat(request.getHeader("Authorization")).isEqualTo("Bearer test-token")
    }

    // ---- permission lost after connect (2026-10-10 audit) ----

    /**
     * A grant the admin narrowed or an admin role removed after connect used to fail as a plain
     * permanent error -- SCAN_ERROR, retried by monitoring every few hours for 90 days, and the
     * admin never told to reconnect. It is now its own type, which the scan reports as AUTH_FAILED.
     */
    @Test
    fun `a 401 or a non-quota 403 on Directory, Licensing or Reports is a lost permission`() {
        val forbidden = """{"error":{"code":403,"message":"Not Authorized to access this resource/api","errors":[{"reason":"forbidden"}]}}"""
        server.enqueue(MockResponse().setResponseCode(403).setBody(forbidden))
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"code":401,"status":"UNAUTHENTICATED"}}"""))
        server.enqueue(MockResponse().setResponseCode(403).setBody(forbidden))

        assertThatThrownBy { client(maxAttempts = 5).listUsers() }.isInstanceOf(GooglePermissionDeniedException::class.java)
        assertThatThrownBy { client(maxAttempts = 5).listLicenceAssignments() }.isInstanceOf(GooglePermissionDeniedException::class.java)
        assertThatThrownBy { client(maxAttempts = 5).getUserUsageReport(LocalDate.of(2026, 9, 16), probeParams) }
            .isInstanceOf(GooglePermissionDeniedException::class.java)
        assertThat(server.requestCount).describedAs("never retried").isEqualTo(3)
    }

    @Test
    fun `other permanent errors are not mistaken for a lost permission`() {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"code":404}}"""))
        assertThatThrownBy { client().listUsers() }
            .isInstanceOf(PermanentGoogleException::class.java)
            .isNotInstanceOf(GooglePermissionDeniedException::class.java)
    }

    /** An optional read refused keeps degrading only its own feature, as before. */
    @Test
    fun `a 403 on an optional read still only makes that read unavailable`() {
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"code":403,"errors":[{"reason":"forbidden"}]}}"""))
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"code":403,"errors":[{"reason":"forbidden"}]}}"""))

        val from = java.time.Instant.parse("2026-09-01T00:00:00Z")
        val to = java.time.Instant.parse("2026-09-02T00:00:00Z")
        assertThat(client().getMailForwardingEvents(from, to).unavailableReason).isEqualTo("PERMISSION_DENIED")
        assertThat(client().hasVaultActivity(from, to)).isNull()
    }

    // ---- page loop guard (2026-10-10 audit) ----

    /** A server repeating a page token would have looped for ever, re-reading the same page. */
    @Test
    fun `a repeated page token fails the listing instead of looping`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"users":[${userJson("1", "a@x.test")}],"nextPageToken":"T1"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"users":[${userJson("2", "b@x.test")}],"nextPageToken":"T2"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"users":[${userJson("1", "a@x.test")}],"nextPageToken":"T1"}"""))

        assertThatThrownBy { client().listUsers() }
            .isInstanceOf(PermanentGoogleException::class.java)
            .hasMessageContaining("repeated")
        assertThat(server.requestCount).isEqualTo(3)
    }

    @Test
    fun `a listing that never ends stops at the page cap`() {
        repeat(4) { i ->
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"items":[${licenceJson("u$i", "1010020027")}],"nextPageToken":"P$i"}"""))
        }

        val capped = HttpGoogleWorkspaceClient(
            restClient = RestClient.builder().build(), accessToken = { "t" }, customerId = "C123",
            adminBaseUrl = server.url("").toString().trimEnd('/'), licensingBaseUrl = server.url("").toString().trimEnd('/'),
            maxAttempts = 1, baseBackoffMs = 1, maxPages = 3,
        )

        assertThatThrownBy { capped.listLicenceAssignments() }
            .isInstanceOf(PermanentGoogleException::class.java)
            .hasMessageContaining("3 pages")
        assertThat(server.requestCount).isEqualTo(3)
    }

    @Test
    fun `a repeated page token on an optional read makes it unavailable, not an endless loop`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"items":[],"nextPageToken":"same"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"items":[],"nextPageToken":"same"}"""))

        val from = java.time.Instant.parse("2026-09-01T00:00:00Z")
        val result = client().getMailForwardingEvents(from, from.plusSeconds(86_400))

        assertThat(result.fetched).isFalse()
        assertThat(server.requestCount).isEqualTo(2)
    }

    private data class RawCall(val api: String, val endpoint: String, val params: String, val body: String, val status: Int)

    private fun userJson(id: String, email: String) =
        """{"id":"$id","primaryEmail":"$email","suspended":false,"archived":false,"orgUnitPath":"/","creationTime":"2024-01-01T00:00:00.000Z","lastLoginTime":null}"""

    private fun licenceJson(userId: String, skuId: String) =
        """{"userId":"$userId","productId":"Google-Apps","skuId":"$skuId","skuName":"Google Workspace Business Standard"}"""

    private fun usageReportBody(date: String): String =
        """{"kind":"admin#reports#usageReports","usageReports":[
              {"date":"$date","entity":{"type":"USER_ACCOUNT","profileId":"1001","userEmail":"alice@fixture.example"},
               "parameters":[{"name":"accounts:last_login_time","datetimeValue":"${date}T08:00:00.000Z"}]}
            ]}"""
}
