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
import java.util.concurrent.CopyOnWriteArrayList

/** Spec 2026-11-20 §6, §7: the storage bands and the app list, each its own request, parsed defensively; unknown is never "none". */
class HttpCustomerReportClientTest {
    private lateinit var server: MockWebServer
    private val recorded = CopyOnWriteArrayList<Pair<String, Int>>()
    private val date = LocalDate.of(2026, 11, 17)

    @BeforeEach
    fun up() {
        server = MockWebServer()
        server.start()
    }

    @AfterEach
    fun down() = server.shutdown()

    private fun client() = HttpGoogleWorkspaceClient(
        restClient = RestClient.builder().build(), accessToken = { "t" }, customerId = "C1",
        rawRecorder = RawResponseRecorder { _, endpoint, _, _, status -> recorded += endpoint to status },
        adminBaseUrl = server.url("").toString().trimEnd('/'), licensingBaseUrl = server.url("").toString().trimEnd('/'),
        maxAttempts = 2, baseBackoffMs = 1, now = { Instant.parse("2026-11-20T00:00:00Z") },
    )

    private fun respond(status: Int, body: String) = server.enqueue(MockResponse().setResponseCode(status).setBody(body))
    private fun report(vararg params: String) = respond(200, """{"usageReports":[{"date":"2026-11-17","entity":{"type":"CUSTOMER"},"parameters":[${params.joinToString(",")}]}]}""")
    private fun int(name: String, value: String) = """{"name":"accounts:$name","intValue":$value}"""
    private fun apps(msgValue: String) = report("""{"name":"accounts:authorized_apps","msgValue":$msgValue}""")
    private fun app(name: String?, users: String, key: String = "client_name") =
        """{"client_id":"client-123.apps.googleusercontent.com",${name?.let { "\"$key\":\"$it\"," } ?: ""}"num_users":$users}"""

    // ---- storage bands ----

    @Test
    fun `reads the three bands from one request of their own, a number or a numeric string`() {
        report(int("num_users_used_quota_lt_50percent", "\"40\""), int("num_users_used_quota_ge_50_lt_80percent", "5"), int("num_users_used_quota_ge_80percent", "\"2\""))

        assertThat(client().getCustomerStorageBands(date)).isEqualTo(StorageBands(ReadState.READ, date, 40, 5, 2, null))
        val url = server.takeRequest().requestUrl!!
        assertThat(url.encodedPath).isEqualTo("/admin/reports/v1/usage/dates/2026-11-17")
        assertThat(url.queryParameter("parameters")).isEqualTo(HttpGoogleWorkspaceClient.BAND_PARAMETERS.joinToString(","))
        assertThat(recorded).containsExactly("customerUsageReports.get accounts storage bands" to 200)
    }

    @Test
    fun `a band Google leaves out is unknown, and none of them is no data for the date`() {
        report(int("num_users_used_quota_ge_80percent", "\"3\""), int("num_users_used_quota_lt_50percent", "\"-1\""))
        assertThat(client().getCustomerStorageBands(date)).isEqualTo(StorageBands(ReadState.READ, date, null, null, 3, null))

        report(int("used_quota_in_mb", "\"10\""))
        assertThat(client().getCustomerStorageBands(date)).isEqualTo(StorageBands.unavailable("NO_REPORT_DATA", date = date))
        respond(200, """{"warnings":[{"code":"DATA_NOT_AVAILABLE"}]}""")
        assertThat(client().getCustomerStorageBands(date).reason).isEqualTo("NO_REPORT_DATA")
    }

    @Test
    fun `400 is not readable, not landed yet is no data, 403 and an outage are unread`() {
        respond(400, """{"error":{"code":400,"message":"Invalid parameter"}}""")
        assertThat(client().getCustomerStorageBands(date).state).isEqualTo(ReadState.NOT_READABLE)
        respond(400, """{"error":{"code":400,"message":"Data for dates later than 2026-11-15 is not yet available. Please check back later"}}""")
        assertThat(client().getCustomerStorageBands(date)).isEqualTo(StorageBands.unavailable("NO_REPORT_DATA", date = date))
        respond(403, """{"error":{"code":403,"errors":[{"reason":"forbidden"}]}}""")
        assertThat(client().getCustomerStorageBands(date)).isEqualTo(StorageBands.unavailable("PERMISSION_DENIED", date = date))
        respond(503, "")
        respond(503, "")
        assertThat(client().getCustomerStorageBands(date)).isEqualTo(StorageBands.unavailable("TRANSIENT_ERROR", date = date))
        respond(200, "<html>not json</html>")
        assertThat(client().getCustomerStorageBands(date).state).isEqualTo(ReadState.UNREAD)
    }

    // ---- authorized apps ----

    @Test
    fun `lists each app with its name and user count, highest first, and never Google's client id`() {
        apps("[${app("Slack", "3")},${app("Zoom", "\"12\"")},${app(null, "1", "app_name")},${app("Legacy CRM", "2", "app_name")}]")

        val result = client().getAuthorizedApps(date)
        assertThat(result.state).isEqualTo(AppsState.READ)
        assertThat(result.reportDate).isEqualTo(date)
        assertThat(result.apps).containsExactly(AuthorizedApp("Zoom", 12), AuthorizedApp("Slack", 3), AuthorizedApp("Legacy CRM", 2), AuthorizedApp(null, 1))
        assertThat(result.truncated).isFalse()
        assertThat(result.toString()).doesNotContain("client-123")
        val url = server.takeRequest().requestUrl!!
        assertThat(url.queryParameter("parameters")).isEqualTo("accounts:authorized_apps")
        assertThat(recorded).containsExactly("customerUsageReports.get accounts authorized_apps" to 200)
    }

    @Test
    fun `only a present, empty list says Google lists no apps`() {
        apps("[]")
        assertThat(client().getAuthorizedApps(date)).isEqualTo(AuthorizedApps(AppsState.NONE_LISTED, date, emptyList(), false, null))
    }

    @Test
    fun `every shape Radar cannot count is unreadable, never no apps`() {
        val shapes = listOf(
            { report(int("used_quota_in_mb", "\"1\"")) },                                     // the parameter absent
            { report("""{"name":"accounts:authorized_apps","stringValue":"Slack"}""") },      // not a list
            { apps("""{"client_name":"Slack","num_users":3}""") },                           // an object, not a list
            { apps("""["Slack","Zoom"]""") },                                                 // entries that are not objects
            { apps("[${app("Slack", "-2")},${app("Zoom", "2.5")},${app("Meet", "\"many\"")}]") }, // no count Radar can read
            { apps("""[{"client_name":"Slack"}]""") },                                        // no count at all
            { respond(200, "not json") },
        )
        shapes.forEachIndexed { i, enqueue ->
            enqueue()
            assertThat(client().getAuthorizedApps(date).state).describedAs("shape $i").isEqualTo(AppsState.UNREADABLE)
        }
    }

    @Test
    fun `a list with some countable entries keeps those`() {
        apps("[${app("Slack", "3")},${app("Broken", "-1")}]")
        assertThat(client().getAuthorizedApps(date).apps).containsExactly(AuthorizedApp("Slack", 3))
    }

    @Test
    fun `600 apps keep the 500 with the most users, and say so, and a long name is cut at 200`() {
        val long = "A".repeat(250)
        apps((1..600).joinToString(",", "[", "]") { app(if (it == 600) long else "App $it", "$it") })

        val result = client().getAuthorizedApps(date)
        assertThat(result.apps).hasSize(500)
        assertThat(result.truncated).isTrue()
        assertThat(result.apps.first()).isEqualTo(AuthorizedApp("A".repeat(200), 600))
        assertThat(result.apps.last().users).isEqualTo(101)
    }

    @Test
    fun `400 is not readable, 403 and an outage are unread, no report is no data`() {
        respond(400, """{"error":{"code":400,"message":"Invalid parameter"}}""")
        assertThat(client().getAuthorizedApps(date).state).isEqualTo(AppsState.NOT_READABLE)
        respond(403, """{"error":{"code":403}}""")
        assertThat(client().getAuthorizedApps(date)).isEqualTo(AuthorizedApps.unavailable("PERMISSION_DENIED", AppsState.UNREAD, date))
        respond(500, "")
        respond(500, "")
        assertThat(client().getAuthorizedApps(date)).isEqualTo(AuthorizedApps.unavailable("TRANSIENT_ERROR", AppsState.UNREAD, date))
        respond(200, """{"usageReports":[]}""")
        assertThat(client().getAuthorizedApps(date)).isEqualTo(AuthorizedApps.unavailable("NO_REPORT_DATA", AppsState.UNREAD, date))
    }
}
