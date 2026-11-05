package com.licencereclaim.google

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.web.client.RestClient
import java.time.Instant
import java.time.LocalDate

/** The two reads behind the edition check (feature 15): pooled storage and Vault use. Unknown is never zero or "no". */
class HttpEditionFactsClientTest {

    private lateinit var server: MockWebServer

    @BeforeEach
    fun up() {
        server = MockWebServer()
        server.start()
    }

    @AfterEach
    fun down() = server.shutdown()

    private fun client() = HttpGoogleWorkspaceClient(
        restClient = RestClient.builder().build(),
        accessToken = { "t" },
        customerId = "C1",
        adminBaseUrl = server.url("").toString().trimEnd('/'),
        licensingBaseUrl = server.url("").toString().trimEnd('/'),
        maxAttempts = 2,
        baseBackoffMs = 1,
        now = { Instant.parse("2026-10-06T00:00:00Z") },
    )

    private fun ok(body: String) = MockResponse().setResponseCode(200).setBody(body)
    private val date = LocalDate.of(2026, 10, 2)

    @Test
    fun `reads the domain's used and total storage from the customer usage report`() {
        server.enqueue(
            ok(
                """{"usageReports":[{"date":"2026-10-02","entity":{"type":"CUSTOMER"},"parameters":[
                  {"name":"accounts:used_quota_in_mb","intValue":"48000"},
                  {"name":"accounts:total_quota_in_mb","intValue":"98304000"}]}]}""",
            ),
        )

        val s = client().getCustomerStorage(date)

        assertThat(s).isEqualTo(CustomerStorage(true, date, 48_000, 98_304_000))
        val path = server.takeRequest().path!!
        assertThat(path).startsWith("/admin/reports/v1/usage/dates/2026-10-02?parameters=")
        assertThat(path).contains("accounts%3Aused_quota_in_mb")
    }

    @Test
    fun `a negative total, which Google documents for some Business customers, is unknown and the used figure is kept`() {
        server.enqueue(
            ok(
                """{"usageReports":[{"date":"2026-10-02","entity":{"type":"CUSTOMER"},"parameters":[
                  {"name":"accounts:used_quota_in_mb","intValue":"48000"},
                  {"name":"accounts:total_quota_in_mb","intValue":"-1"}]}]}""",
            ),
        )

        assertThat(client().getCustomerStorage(date)).isEqualTo(CustomerStorage(true, date, 48_000, null))
    }

    @Test
    fun `a report with no data for the date is unknown, never zero`() {
        server.enqueue(ok("""{"warnings":[{"code":"DATA_NOT_AVAILABLE"}]}"""))

        val s = client().getCustomerStorage(date)
        assertThat(s.fetched).isFalse()
        assertThat(s.usedMb).isNull()
        assertThat(s.unavailableReason).isEqualTo("NO_REPORT_DATA")
    }

    @Test
    fun `a refused storage read is unknown`() {
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"code":403,"errors":[{"reason":"forbidden"}]}}"""))

        assertThat(client().getCustomerStorage(date).fetched).isFalse()
    }

    @Test
    fun `any Vault event means Vault is used, none means it is not`() {
        server.enqueue(ok("""{"items":[{"id":{"time":"2026-09-01T10:00:00Z"}}]}"""))
        server.enqueue(ok("""{"kind":"admin#reports#activities"}"""))

        val start = Instant.parse("2026-04-08T00:00:00Z")
        val end = Instant.parse("2026-10-05T00:00:00Z")
        assertThat(client().hasVaultActivity(start, end)).isTrue()
        assertThat(client().hasVaultActivity(start, end)).isFalse()
        assertThat(server.takeRequest().path).contains("/applications/vault").contains("maxResults=1")
    }

    @Test
    fun `a Vault log that can't be read is unknown, never 'not used'`() {
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"code":403,"errors":[{"reason":"forbidden"}]}}"""))

        assertThat(client().hasVaultActivity(Instant.parse("2026-04-08T00:00:00Z"), Instant.parse("2026-10-05T00:00:00Z"))).isNull()
    }
}
