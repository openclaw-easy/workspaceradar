package com.licencereclaim.billing

import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get
import java.util.UUID

/** Spec §4.3 and §8: each paid endpoint 402s for a free domain and answers a paid one. */
class PaidFeatureGateTest : BillingTestBase() {

    private fun paidPaths(jobId: UUID) = listOf(
        "/api/v1/history",
        "/api/v1/scans/$jobId/ai-seats",
        "/api/v1/scans/$jobId/seats.csv",
        "/api/v1/scans/$jobId/renewal-plan.csv",
        "/api/v1/scans/$jobId/report.pdf",
    )

    @Test
    fun `a free domain gets 402 PAID_FEATURE on every paid endpoint, and the free ones still answer`() {
        val (tenantId, jobId) = runFixtureScan("gate-free")
        for (path in paidPaths(jobId)) {
            mockMvc.get(path) { signedIn(tenantId) }.andExpect {
                status { isPaymentRequired() }
                jsonPath("$.reason") { value(BillingReasons.PAID_FEATURE) }
            }
        }
        // The renewal planner's JSON, the savings figure and the seat list stay free (spec §2).
        mockMvc.get("/api/v1/scans/$jobId/renewal-plan") { signedIn(tenantId) }.andExpect { status { isOk() } }
        mockMvc.get("/api/v1/scans/$jobId/savings") { signedIn(tenantId) }.andExpect { status { isOk() } }
        mockMvc.get("/api/v1/scans/$jobId/seats") { signedIn(tenantId) }.andExpect { status { isOk() } }
    }

    @Test
    fun `a paying domain gets them`() {
        val (tenantId, jobId) = runFixtureScan("gate-paid")
        subscribe(tenants.find(tenantId)!!.googleCustomerId)
        for (path in paidPaths(jobId)) {
            val code = mockMvc.get(path) { signedIn(tenantId) }.andReturn().response.status
            // renewal-plan.csv is 409 for a domain with no renewal plan; what matters is it isn't 402.
            assertThat(code).describedAs(path).isNotEqualTo(402).isLessThan(500)
        }
        mockMvc.get("/api/v1/history") { signedIn(tenantId) }.andExpect { status { isOk() } }
        mockMvc.get("/api/v1/scans/$jobId/report.pdf") { signedIn(tenantId) }.andExpect { status { isOk() } }
    }

    @Test
    fun `without a session it is still a 401, never a 402`() {
        val (_, jobId) = runFixtureScan("gate-anon")
        for (path in paidPaths(jobId)) mockMvc.get(path).andExpect { status { isUnauthorized() } }
    }
}
