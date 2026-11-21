package com.licencereclaim.agent

import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get

/** Alert center spec §6, review M-5: with `ALERT_CENTER_ENABLED` off, Home's answer has no `alertsLine` key at all. */
class AlertCenterHomeOffTest : AgentTestBase() {
    @Test
    fun `Home has no alertsLine key with the flag off`() {
        val (t, _) = runFixtureScan("alerts-home-off")
        val home = objectMapper.readTree(mockMvc.get("/api/v1/agent/home") { signedIn(t) }.andExpect { status { isOk() } }.andReturn().response.contentAsString)
        assertThat(home.has("lead")).describedAs("a real Home answer").isTrue()
        assertThat(home.has("alertsLine")).isFalse()
    }
}
