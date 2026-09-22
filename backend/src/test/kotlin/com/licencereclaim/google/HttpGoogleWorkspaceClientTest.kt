package com.licencereclaim.google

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
        )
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
