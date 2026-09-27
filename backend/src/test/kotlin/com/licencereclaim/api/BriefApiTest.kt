package com.licencereclaim.api

import com.licencereclaim.auth.OAuthController
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get

/** `GET /api/v1/scans/{id}/brief` (AI insights spec §3.3). */
class BriefApiTest : ApiTestBase() {

    @Test fun `a finished scan has a template brief when AI is off, with figures from the facts`() {
        val (tenantId, jobId) = runFixtureScan("brief")
        val body = mockMvc.get("/api/v1/scans/$jobId/brief") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenantId) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString
        val json = objectMapper.readTree(body)
        assertThat(json["writtenBy"].asText()).isEqualTo("TEMPLATE")
        assertThat(json["actions"].size()).isBetween(1, 5)
        json["actions"].forEach { a ->
            assertThat(a["title"].asText()).isNotBlank()
            a["figures"].forEach { f -> assertThat(f["value"].isIntegralNumber).isTrue() }
        }
    }

    @Test fun `no session is 401, another tenant's scan is 404, an unfinished scan is 404`() {
        val (_, jobId) = runFixtureScan("brief-guards")
        mockMvc.get("/api/v1/scans/$jobId/brief").andExpect { status { isUnauthorized() } }
        val other = tenants.create("C-brief-other", "brief-other.test").id
        mockMvc.get("/api/v1/scans/$jobId/brief") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, other) }
            .andExpect { status { isNotFound() } }
        val queued = jobs.create(other, 90)
        mockMvc.get("/api/v1/scans/${queued.id}/brief") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, other) }
            .andExpect { status { isNotFound() } }
    }

    @Test fun `a FAILED scan is 404, not a brief reconstructed from nothing`() {
        val tenant = tenants.create("C-brief-failed", "brief-failed.test")
        val failed = jobs.create(tenant.id, 90)
        jobs.markFailed(tenant.id, failed.id, "NO_USAGE_DATA", null)
        mockMvc.get("/api/v1/scans/${failed.id}/brief") { sessionAttr(OAuthController.TENANT_ATTRIBUTE, tenant.id) }
            .andExpect { status { isNotFound() } }
    }
}
