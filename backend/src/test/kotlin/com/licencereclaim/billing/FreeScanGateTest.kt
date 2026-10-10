package com.licencereclaim.billing

import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.ScanTrigger
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.post
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/** Spec §2 and §8: completed, partial, failed, superseded, 29 vs 31 days. */
class FreeScanGateTest : BillingTestBase() {

    private val day: Duration = Duration.ofDays(1)

    private fun daysAgo(n: Long): Instant = Instant.now().minus(day.multipliedBy(n)).truncatedTo(ChronoUnit.SECONDS)

    private fun startScan(tenantId: UUID, force: Boolean = false) = mockMvc.post("/api/v1/scans") {
        signedIn(tenantId)
        contentType = MediaType.APPLICATION_JSON
        content = """{"force":$force}"""
    }

    /** A scan that was allowed to start runs for real and fails fast (no credential); wait it out. */
    private fun startsAScan(tenantId: UUID, force: Boolean = false) {
        val body = startScan(tenantId, force).andExpect { status { isAccepted() } }.andReturn().response.contentAsString
        awaitTerminal(tenantId, UUID.fromString(objectMapper.readTree(body)["jobId"].asText()))
    }

    @Test
    fun `a completed manual scan 29 days ago uses the free scan, and the 402 names the scan to show`() {
        val started = daysAgo(29)
        val (tenant, jobId) = tenantWithScan("free29", licensedUsers = 3, startedAt = started)
        val before = jobCount(tenant.id)

        startScan(tenant.id).andExpect {
            status { isPaymentRequired() }
            jsonPath("$.reason") { value(BillingReasons.FREE_SCAN_USED) }
            jsonPath("$.latestJobId") { value(jobId.toString()) }
        }

        val body = objectMapper.readTree(startScan(tenant.id, force = true).andReturn().response.contentAsString)
        assertThat(Instant.parse(body["nextFreeScanAt"].asText())).isEqualTo(started.plus(Duration.ofDays(30)))
        assertThat(jobCount(tenant.id)).isEqualTo(before)
    }

    @Test
    fun `31 days later the free scan is back`() {
        val (tenant, _) = tenantWithScan("free31", licensedUsers = 3, startedAt = daysAgo(31))
        startsAScan(tenant.id)
    }

    @Test
    fun `a partial scan uses it too`() {
        val (tenant, _) = tenantWithScan("partial", licensedUsers = 3, status = ScanStatus.PARTIAL, startedAt = daysAgo(1))
        startScan(tenant.id).andExpect { status { isPaymentRequired() } }
    }

    @Test
    fun `an abandoned or superseded scan does not`() {
        val (abandoned, _) = tenantWithScan("abandoned", 3, ScanStatus.FAILED, startedAt = daysAgo(1), errorCode = "SCAN_ABANDONED")
        startsAScan(abandoned.id)
        val (superseded, _) = tenantWithScan("superseded", 3, ScanStatus.FAILED, ScanTrigger.SCHEDULED, daysAgo(1), "SCAN_SUPERSEDED")
        startsAScan(superseded.id)
    }

    @Test
    fun `a lapsed payer's scheduled scans don't count against the free scan`() {
        val (tenant, _) = tenantWithScan("lapsedsched", 3, ScanStatus.COMPLETE, ScanTrigger.SCHEDULED, daysAgo(1))
        startsAScan(tenant.id)
    }

    @Test
    fun `reopening the app minutes after the free scan reuses it instead of refusing`() {
        val (tenant, jobId) = tenantWithScan("reopen", licensedUsers = 3, startedAt = Instant.now().minus(Duration.ofMinutes(5)))
        startScan(tenant.id).andExpect {
            status { isAccepted() }
            jsonPath("$.jobId") { value(jobId.toString()) }
            jsonPath("$.reused") { value(true) }
        }
    }

    @Test
    fun `a paying domain scans any time`() {
        val (tenant, _) = tenantWithScan("payerscan", licensedUsers = 3, startedAt = daysAgo(1))
        subscribe(tenant.googleCustomerId)
        startsAScan(tenant.id, force = true)
    }
}
