package com.licencereclaim.scan

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.TenantRepository
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.web.client.RestClient
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Item 1 of the batch-2 fix wave: proves [ScanOrchestrator.start] (the [RestClient] /
 * `accessToken` / `customerId` overload [com.licencereclaim.api.ScanController] actually
 * calls) wires a real [com.licencereclaim.google.RawResponseRecorder] into the
 * [com.licencereclaim.google.HttpGoogleWorkspaceClient] it builds -- not the no-op default.
 *
 * Drives the pipeline through a real HTTP client against MockWebServer, deliberately
 * including one date whose usage report has genuinely NOT landed yet (a real Google 404,
 * distinct from an empty-but-200 report). Two things can only be true if the raw recorder
 * from [ScanOrchestrator.buildHttpClient] is actually reaching [HttpGoogleWorkspaceClient]:
 *
 *  1. `scan_evidence` has any `reports` rows at all -- drop the `rawRecorder` argument back
 *     to its no-op default (as [com.licencereclaim.api.ScanController] used to) and this
 *     production path records nothing, because [runPipeline] no longer wraps an
 *     [com.licencereclaim.google.HttpGoogleWorkspaceClient] in
 *     [com.licencereclaim.google.RecordingGoogleWorkspaceClient] either -- there would be
 *     zero evidence for a live domain, the exact regression this test exists to catch.
 *  2. One of those rows carries the real `404` status. [RecordingGoogleWorkspaceClient]'s own
 *     hardcoded-200 bug (the "riding along" half of Item 1) would have reported this same
 *     call as a successful 200 -- so a `404` actually present in `scan_evidence` is only
 *     possible via the raw recorder, wired with the real status [HttpGoogleWorkspaceClient]
 *     observed, not a value any parsed-view recorder invents.
 */
class ScanOrchestratorHttpWiringTest(
    @Autowired val orchestrator: ScanOrchestrator,
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val evidence: EvidenceRepository,
) : PostgresTestBase() {

    private lateinit var server: MockWebServer

    // The dispatcher below keys its routes off these dates, so the scan must sample exactly
    // them. Every `start` call passes this `today` explicitly, so the scan does not read the
    // clock itself; and it is derived in UTC, the zone production's BusinessCalendar.reportDay()
    // uses, never the JVM's default zone (which disagrees with UTC for the hour after a local
    // midnight and made this test fail every night between 00:00 and 01:00 CET).
    private val today = LocalDate.now(ZoneOffset.UTC)

    // SnapshotDateResolver probes today-2 first (OLDEST_LAG_DAYS); that candidate's usage
    // report genuinely has not landed -- Google's real signal for that is a 404, and it must
    // be recorded as 404, never silently promoted to 200.
    private val notLandedDate = today.minusDays(2)
    private val dataDate = today.minusDays(3)

    @BeforeEach
    fun start() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                val notLandedStr = notLandedDate.format(DateTimeFormatter.ISO_LOCAL_DATE)
                return when {
                    path.startsWith("/admin/directory/v1/users") ->
                        MockResponse().setResponseCode(200).setBody(USERS_BODY)
                    path.startsWith("/apps/licensing/v1/product/") ->
                        MockResponse().setResponseCode(200).setBody(LICENCES_BODY)
                    path.startsWith("/admin/reports/v1/usage/users/all/dates/$notLandedStr") ->
                        MockResponse().setResponseCode(404).setBody("""{"error":{"code":404,"message":"not found"}}""")
                    path.startsWith("/admin/reports/v1/usage/users/all/dates/") ->
                        MockResponse().setResponseCode(200).setBody(usageWithDataBody())
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }

    @AfterEach
    fun stop() {
        server.shutdown()
    }

    @Test
    fun `the production start overload records real evidence, including a genuine 404, not a hardcoded 200`() {
        val tenant = tenants.create("C-http-wiring", "http-wiring.test")
        val baseUrl = server.url("").toString().trimEnd('/')
        val restClient = RestClient.builder().build()

        // A short threshold keeps this to one extra sample date beyond the resolved snapshot,
        // which is all this test needs -- the point is the recorder wiring, not the scan's
        // dormancy arithmetic. adminBaseUrl/licensingBaseUrl retarget the client this
        // production overload builds at MockWebServer instead of the real Google hosts.
        val queued = orchestrator.start(
            tenantId = tenant.id,
            thresholdDays = 30,
            restClient = restClient,
            accessToken = { "test-access-token" },
            customerId = "C123",
            adminBaseUrl = baseUrl,
            licensingBaseUrl = baseUrl,
            today = today,
        )

        val terminal = setOf(ScanStatus.COMPLETE, ScanStatus.PARTIAL, ScanStatus.FAILED)
        val deadline = System.currentTimeMillis() + 15_000
        var finished = jobs.find(tenant.id, queued.id)!!
        while (finished.status !in terminal && System.currentTimeMillis() < deadline) {
            Thread.sleep(50)
            finished = jobs.find(tenant.id, queued.id)!!
        }

        val reportsRows = evidence.all(tenant.id, finished.id).filter { it.api == "reports" }
        assertThat(reportsRows).isNotEmpty()
        assertThat(reportsRows.map { it.httpStatus }).contains(404)
    }

    /**
     * Fix-wave regression 1, proved end to end against real Postgres (not just at
     * [com.licencereclaim.google.HttpGoogleWorkspaceClientTest]'s unit level): before the fix,
     * a 5xx whose body is HTML (Google's front end, not the API itself, returning the error)
     * would have its literal body handed straight to `evidence.record`, which casts it
     * `?::jsonb` -- failing with a [org.springframework.dao.DataAccessException] that
     * [com.licencereclaim.google.GoogleRetry] does not retry (it isn't a
     * [com.licencereclaim.google.RetryableGoogleException]), turning exactly the transient
     * failure the retry logic exists for into a hard `SCAN_ERROR`, with no evidence row for
     * the failed attempt either. This test forces one HTML 502 on the very first Reports call,
     * succeeding on the automatic retry, and asserts the scan still reaches a real terminal
     * status with the 502 attempt's evidence intact.
     */
    @Test
    fun `a transient 5xx with an HTML body does not abort the scan as SCAN_ERROR, and its evidence row is still written`() {
        val tenant = tenants.create("C-http-wiring-502", "http-wiring-502.test")
        val notLandedStr = notLandedDate.format(DateTimeFormatter.ISO_LOCAL_DATE)
        var reportsAttempts = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path.startsWith("/admin/directory/v1/users") ->
                        MockResponse().setResponseCode(200).setBody(USERS_BODY)
                    path.startsWith("/apps/licensing/v1/product/") ->
                        MockResponse().setResponseCode(200).setBody(LICENCES_BODY)
                    path.startsWith("/admin/reports/v1/usage/users/all/dates/$notLandedStr") -> {
                        reportsAttempts++
                        if (reportsAttempts == 1) {
                            MockResponse().setResponseCode(502).setBody("<html><body>Bad Gateway</body></html>")
                        } else {
                            MockResponse().setResponseCode(200).setBody(usageWithDataBody())
                        }
                    }
                    path.startsWith("/admin/reports/v1/usage/users/all/dates/") ->
                        MockResponse().setResponseCode(200).setBody(usageWithDataBody())
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val baseUrl = server.url("").toString().trimEnd('/')
        val restClient = RestClient.builder().build()

        val queued = orchestrator.start(
            tenantId = tenant.id,
            thresholdDays = 30,
            restClient = restClient,
            accessToken = { "test-access-token" },
            customerId = "C123",
            adminBaseUrl = baseUrl,
            licensingBaseUrl = baseUrl,
            today = today,
        )

        val terminal = setOf(ScanStatus.COMPLETE, ScanStatus.PARTIAL, ScanStatus.FAILED)
        val deadline = System.currentTimeMillis() + 20_000
        var finished = jobs.find(tenant.id, queued.id)!!
        while (finished.status !in terminal && System.currentTimeMillis() < deadline) {
            Thread.sleep(50)
            finished = jobs.find(tenant.id, queued.id)!!
        }

        // The transient HTML 502 must never surface as SCAN_ERROR -- it recovered on retry,
        // exactly like a JSON 503 already did before this fix.
        assertThat(finished.status).isIn(ScanStatus.COMPLETE, ScanStatus.PARTIAL)
        assertThat(finished.errorCode).isNull()

        val reportsRows = evidence.all(tenant.id, finished.id).filter { it.api == "reports" }
        val failedRow = reportsRows.first { it.httpStatus == 502 }
        // The row exists at all (proving the insert didn't throw) and its body is the
        // wrapped, still-traceable HTML, not silently dropped.
        assertThat(failedRow.responseBody).contains("Bad Gateway")
    }

    companion object {
        private val USERS_BODY = """
            {
              "kind": "admin#directory#users",
              "users": [
                {
                  "kind": "admin#directory#user",
                  "id": "1001",
                  "primaryEmail": "alice@http-wiring.example",
                  "suspended": false,
                  "archived": false,
                  "orgUnitPath": "/",
                  "creationTime": "2024-01-01T00:00:00.000Z",
                  "lastLoginTime": "2026-09-15T08:00:00.000Z"
                }
              ]
            }
        """.trimIndent()

        private val LICENCES_BODY = """
            {
              "kind": "licensing#licenseAssignmentList",
              "items": []
            }
        """.trimIndent()

        private fun usageWithDataBody() = """
            {
              "kind": "admin#reports#usageReports",
              "usageReports": [
                {
                  "kind": "admin#reports#usageReport",
                  "entity": { "type": "USER_ACCOUNT", "profileId": "1001" },
                  "parameters": [
                    { "name": "accounts:last_login_time", "datetimeValue": "2026-09-15T08:00:00.000Z" }
                  ]
                }
              ]
            }
        """.trimIndent()
    }
}
