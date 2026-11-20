package com.licencereclaim.billing

import com.licencereclaim.agent.AGENT_TEST_KEY
import com.licencereclaim.agent.RecordingMailConfig
import com.licencereclaim.signedIn
import org.junit.jupiter.api.Test
import org.springframework.context.annotation.Import
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.get

/** Spec 2026-11-20 §3: the Gemini question is paid, as the AI seat screen is; a free tenant's answer carries nothing of its domain. */
@TestPropertySource(
    properties = [
        "agent.enabled=true", "agent.from=radar@app.test", "agent.app-base-url=https://app.test",
        "agent.link-key=$AGENT_TEST_KEY", "agent.name=Radar",
    ],
)
@Import(RecordingMailConfig::class)
class AskRadarBillingTest : BillingTestBase() {

    @Test
    fun `a free tenant gets a locked Gemini answer with no counts, and its chip is locked`() {
        val (t, j) = runFixtureScan("ask-free")
        mockMvc.get("/api/v1/agent/ask/GEMINI_NO_ACTIVITY?jobId=$j") { signedIn(t) }.andExpect {
            status { isOk() }
            jsonPath("$.state") { value("LOCKED") }
            jsonPath("$.sentence") { value("Gemini licence use is part of the paid plan.") }
            jsonPath("$.figures.length()") { value(0) }
            jsonPath("$.items.length()") { value(0) }
            jsonPath("$.moreCount") { value(0) }
            jsonPath("$.next[0].kind") { value("UPGRADE") }
        }
        mockMvc.get("/api/v1/agent/home?jobId=$j") { signedIn(t) }.andExpect { jsonPath("$.ask[4].locked") { value(true) } }
    }

    @Test
    fun `a paying tenant is answered`() {
        val (t, j) = runFixtureScan("ask-paying")
        subscribe(tenants.find(t)!!.googleCustomerId)
        mockMvc.get("/api/v1/agent/ask/GEMINI_NO_ACTIVITY?jobId=$j") { signedIn(t) }.andExpect {
            status { isOk() }
            jsonPath("$.state") { value("ANSWERED") }
            jsonPath("$.sentence") { value("Radar found no Gemini add-on licence on your accounts.") }
        }
    }
}
