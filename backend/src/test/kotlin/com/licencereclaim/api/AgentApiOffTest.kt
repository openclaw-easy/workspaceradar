package com.licencereclaim.api

import com.licencereclaim.auth.OAuthController
import com.licencereclaim.signedInAttributes
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.util.UUID

/** With `agent.enabled` false (the default), nothing under `/api/v1/agent` exists, signed in or not. */
class AgentApiOffTest : ApiTestBase() {

    @Test
    fun `every agent path is 404 when the agent is off`() {
        val tenantId = tenants.create("C-agent-off", "agent-off.test").id
        val id = UUID.randomUUID()
        val calls = listOf(
            HttpMethod.GET to "/api/v1/agent/home",
            HttpMethod.GET to "/api/v1/agent/proposals",
            HttpMethod.POST to "/api/v1/agent/proposals",
            HttpMethod.POST to "/api/v1/agent/proposals/$id/decision",
            HttpMethod.GET to "/api/v1/agent/findings",
            HttpMethod.PUT to "/api/v1/agent/findings/$id/state",
            HttpMethod.GET to "/api/v1/agent/routines",
            HttpMethod.PUT to "/api/v1/agent/routines/WEEKLY_BRIEFING",
            HttpMethod.GET to "/api/v1/agent/activity",
            HttpMethod.GET to "/api/v1/agent/activity/$id",
            HttpMethod.GET to "/api/v1/agent/preferences",
            HttpMethod.POST to "/api/v1/agent/preferences",
            HttpMethod.DELETE to "/api/v1/agent/preferences/$id",
            HttpMethod.GET to "/api/v1/agent/settings",
            HttpMethod.PUT to "/api/v1/agent/settings",
            HttpMethod.GET to "/api/v1/agent/profile",
            HttpMethod.PUT to "/api/v1/agent/profile/answered",
            HttpMethod.GET to "/api/v1/agent/ask/SAVINGS_WHEN?jobId=$id",
            HttpMethod.PUT to "/api/v1/agent/proposals/$id/schedule",
            HttpMethod.GET to "/api/v1/agent/schedule-options",
        )
        val bodies = mapOf(
            "/api/v1/agent/proposals" to """{"seatId":"$id","kind":"SUSPEND_USER"}""",
            "/api/v1/agent/proposals/$id/decision" to """{"decision":"DECLINE"}""",
            "/api/v1/agent/proposals/$id/schedule" to """{"scheduledFor":null}""",
            "/api/v1/agent/findings/$id/state" to """{"state":"OPEN"}""",
            "/api/v1/agent/routines/WEEKLY_BRIEFING" to """{"enabled":true}""",
            "/api/v1/agent/preferences" to """{"kind":"IGNORE_KIND","value":"NO_2SV"}""",
            "/api/v1/agent/settings" to """{"namesInEmail":true}""",
        )
        for ((method, path) in calls) {
            for (session in listOf(true, false)) {
                val req = request(method, path).contentType(MediaType.APPLICATION_JSON).content(bodies[path] ?: "{}")
                if (session) {
                    signedInAttributes(tenantId).forEach { (k, v) -> req.sessionAttr(k, v) }
                    req.sessionAttr(OAuthController.ADMIN_EMAIL_ATTRIBUTE, "admin@agent-off.test")
                }
                mockMvc.perform(req).andExpect(status().isNotFound)
            }
        }
    }
}
