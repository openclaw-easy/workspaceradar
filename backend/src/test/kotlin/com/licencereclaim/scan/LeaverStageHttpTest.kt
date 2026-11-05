package com.licencereclaim.scan

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.LeaverStorageRepository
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
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The leaver check through the client production builds, against an HTTP server that would answer a whole-domain
 * storage request with an active user's figure. So a regression shows in the URLs asked for and in `scan_evidence`.
 */
class LeaverStageHttpTest(
    @Autowired val orchestrator: ScanOrchestrator,
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val evidence: EvidenceRepository,
    @Autowired val storage: LeaverStorageRepository,
) : PostgresTestBase() {

    private lateinit var server: MockWebServer
    private val paths = CopyOnWriteArrayList<String>()

    private fun row(id: String, vararg params: String) =
        """{"entity":{"type":"USER_ACCOUNT","profileId":"$id"},"parameters":[${params.joinToString(",")}]}"""

    private val login = """{"name":"accounts:last_login_time","datetimeValue":"2026-01-01T08:00:00.000Z"}"""
    private fun quota(mb: String) = """{"name":"accounts:used_quota_in_mb","intValue":"$mb"}"""
    private val activeFigure = "111111"
    private val suspendedFigure = "2222"

    @BeforeEach
    fun start() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                paths += path
                val body = when {
                    path.startsWith("/admin/directory/v1/users") -> USERS
                    path.startsWith("/apps/licensing/v1/product/") -> LICENCES
                    path.startsWith("/admin/reports/v1/usage/users/all/dates/") && path.contains("used_quota_in_mb") ->
                        """{"usageReports":[${row("2001", quota(activeFigure))},${row("2002", quota(suspendedFigure))}]}"""
                    path.startsWith("/admin/reports/v1/usage/users/all/dates/") -> """{"usageReports":[${row("2001", login)},${row("2002", login)}]}"""
                    path.startsWith("/admin/reports/v1/usage/users/2002/dates/") -> """{"usageReports":[${row("2002", quota(suspendedFigure))}]}"""
                    else -> return MockResponse().setResponseCode(404)
                }
                return MockResponse().setResponseCode(200).setBody(body)
            }
        }
        server.start()
    }

    @AfterEach
    fun stop() = server.shutdown()

    @Test
    fun `no request for storage names all users, and the evidence holds no row and no figure for an active user`() {
        val tenant = tenants.create("C-leaver-http", "leaver-http.test")
        val base = server.url("").toString().trimEnd('/')
        val queued = orchestrator.start(
            tenantId = tenant.id, thresholdDays = 30, restClient = RestClient.builder().build(), accessToken = { "token" },
            customerId = "C123", adminBaseUrl = base, licensingBaseUrl = base,
        )
        val terminal = setOf(ScanStatus.COMPLETE, ScanStatus.PARTIAL, ScanStatus.FAILED)
        val deadline = System.currentTimeMillis() + 15_000
        var job = jobs.find(tenant.id, queued.id)!!
        while (job.status !in terminal && System.currentTimeMillis() < deadline) {
            Thread.sleep(50)
            job = jobs.find(tenant.id, queued.id)!!
        }
        assertThat(job.status).isIn(ScanStatus.COMPLETE, ScanStatus.PARTIAL)

        // The customer report at /usage/dates/ holds the domain's total, and names nobody.
        val storagePaths = paths.filter { it.contains("/usage/users/") && it.contains("used_quota_in_mb") }
        assertThat(storagePaths).isNotEmpty.noneMatch { it.contains("/users/all/") }
        assertThat(storagePaths).allMatch { it.matches(Regex("/admin/reports/v1/usage/users/2002/dates/\\d{4}-\\d{2}-\\d{2}\\?parameters=accounts:used_quota_in_mb")) }

        val rows = evidence.all(tenant.id, job.id)
        assertThat(rows.filter { it.responseBody.contains("used_quota_in_mb") }).isNotEmpty.allSatisfy {
            assertThat(it.responseBody).contains("2002").doesNotContain("2001")
        }
        assertThat(rows).noneMatch { it.responseBody.contains(activeFigure) }
        assertThat(storage.usedMbBySeat(tenant.id, job.id).values).containsExactly(suspendedFigure.toLong())
    }

    private companion object {
        val LICENCES = """{"items":[
            {"userId":"active@leaver-http.example","productId":"Google-Apps","skuId":"1010020027","skuName":"Standard"},
            {"userId":"gone@leaver-http.example","productId":"Google-Apps","skuId":"1010020027","skuName":"Standard"}
        ]}"""
        val USERS = """{"users":[
            {"id":"2001","primaryEmail":"active@leaver-http.example","suspended":false,"archived":false,"orgUnitPath":"/","creationTime":"2024-01-01T00:00:00.000Z"},
            {"id":"2002","primaryEmail":"gone@leaver-http.example","suspended":true,"archived":false,"orgUnitPath":"/","creationTime":"2024-01-01T00:00:00.000Z"}
        ]}"""
    }
}
