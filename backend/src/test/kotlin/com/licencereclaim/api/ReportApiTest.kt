package com.licencereclaim.api

import com.licencereclaim.auth.OAuthController
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.ScanStatus
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.test.web.servlet.get
import java.util.Locale
import java.util.UUID

/** `GET /api/v1/scans/{id}/report.pdf`: the forwarded savings report. Shared setup: [ApiTestBase]. */
class ReportApiTest : ApiTestBase() {

    private fun pdfText(bytes: ByteArray): String =
        Loader.loadPDF(bytes).use { PDFTextStripper().getText(it) }.replace(Regex("\\s+"), " ")

    @Test
    fun `the report is a PDF attachment named for the domain and the measured date`() {
        val (tenantId, jobId) = runFixtureScan("report-headers")

        val response = mockMvc.get("/api/v1/scans/$jobId/report.pdf") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId) }
            .andExpect { status { isOk() } }
            .andReturn().response

        assertThat(response.getHeader(HttpHeaders.CONTENT_TYPE)).isEqualTo("application/pdf")
        assertThat(response.getHeader(HttpHeaders.CONTENT_DISPOSITION))
            .isEqualTo("attachment; filename=\"licence-savings-api-report-headers.test-${FixtureDomain.SNAPSHOT_DATE}.pdf\"")
        assertThat(String(response.contentAsByteArray, 0, 5)).isEqualTo("%PDF-")
    }

    @Test
    fun `the report states the same figure the dashboard shows, and lists every dormant seat`() {
        val (tenantId, jobId) = runFixtureScan("report-figure")
        val savings = objectMapper.readTree(
            mockMvc.get("/api/v1/scans/$jobId/savings") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId) }
                .andReturn().response.contentAsString,
        )
        val now = savings["realisableNow"]["minorUnits"].asLong()
        val dormantEmails = allSeats(tenantId, jobId, "&state=DORMANT").map { it["primaryEmail"].asText() }

        val text = pdfText(
            mockMvc.get("/api/v1/scans/$jobId/report.pdf") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId) }
                .andReturn().response.contentAsByteArray,
        )

        assertThat(now).isPositive()
        assertThat(text).contains(String.format(Locale.UK, "%,d.%02d", now / 100, now % 100))
        assertThat(dormantEmails).hasSize(savings["dormantSeatCount"].asInt()).isNotEmpty()
        dormantEmails.forEach { assertThat(text).contains(it) }
        assertThat(text).contains(jobId.toString())
    }

    @Test
    fun `a scan still running has no report yet`() {
        val tenant = tenants.create("C-api-report-queued", "api-report-queued.test")
        val job = jobs.create(tenant.id, FixtureDomain.THRESHOLD_DAYS)

        mockMvc.get("/api/v1/scans/${job.id}/report.pdf") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
            .andExpect { status { isEqualTo(409) } }
    }

    @Test
    fun `a failed scan has no report`() {
        seedPrices()
        val tenant = tenants.create("C-api-report-failed", "api-report-failed.test")
        val empty = FakeGoogleWorkspaceClient(
            FixtureDomain.client.listUsers(), FixtureDomain.client.listLicenceAssignments(),
            usageByDate = emptyMap(),
        )
        val job = orchestrator.runNow(tenant.id, 90, empty, FixtureDomain.TODAY)
        assertThat(job.status).isEqualTo(ScanStatus.FAILED)

        mockMvc.get("/api/v1/scans/${job.id}/report.pdf") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
            .andExpect { status { isEqualTo(409) } }
    }

    @Test
    fun `another tenant's report is 404`() {
        val (_, jobId) = runFixtureScan("report-cross-a")
        val tenantB = tenants.create("C-api-report-cross-b", "api-report-cross-b.test")

        mockMvc.get("/api/v1/scans/$jobId/report.pdf") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantB.id) }
            .andExpect { status { isNotFound() } }
    }

    @Test
    fun `no session, or a session whose tenant is gone, is 401`() {
        val jobId = UUID.randomUUID()
        mockMvc.get("/api/v1/scans/$jobId/report.pdf").andExpect { status { isUnauthorized() } }
        mockMvc.get("/api/v1/scans/$jobId/report.pdf") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, UUID.randomUUID()) }
            .andExpect { status { isUnauthorized() } }
    }
}
