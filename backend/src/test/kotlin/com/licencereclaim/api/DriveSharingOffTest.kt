package com.licencereclaim.api

import com.licencereclaim.agent.AgentTestBase
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get

/** Drive sharing spec §7.2: with `DRIVE_SHARING_ENABLED` off, the endpoint says OFF and nothing else, and the Ask chip does not exist. */
class DriveSharingOffTest : AgentTestBase() {
    @Test
    fun `the endpoint answers OFF with nothing in it, the session says so, and the chip, its related link and its answer are gone`() {
        val (t, j) = runFixtureScan("drive-off-api")
        val dto = objectMapper.readTree(mockMvc.get("/api/v1/scans/$j/drive-sharing") { signedIn(t) }.andExpect { status { isOk() } }.andReturn().response.contentAsString)
        assertThat(dto["state"].asText()).isEqualTo("OFF")
        assertThat(dto["rows"]).isEmpty()
        assertThat(dto["windowStart"].isNull).isTrue()
        val session = objectMapper.readTree(mockMvc.get("/api/v1/session") { signedIn(t) }.andReturn().response.contentAsString)
        assertThat(session["driveSharingEnabled"].asBoolean()).isFalse()
        val home = objectMapper.readTree(mockMvc.get("/api/v1/agent/home") { signedIn(t) }.andReturn().response.contentAsString)
        assertThat(home["ask"].map { it["id"].asText() }).doesNotContain("DRIVE_SHARED_OUTSIDE").contains("FORWARDING_OUTSIDE")
        assertThat(home["driveLine"].isNull).isTrue()
        mockMvc.get("/api/v1/agent/ask/DRIVE_SHARED_OUTSIDE?jobId=$j") { signedIn(t) }.andExpect { status { isNotFound() } }
        val forwarding = objectMapper.readTree(mockMvc.get("/api/v1/agent/ask/FORWARDING_OUTSIDE?jobId=$j") { signedIn(t) }.andReturn().response.contentAsString)
        assertThat(forwarding["related"].map { it["id"].asText() }).containsExactly("MAIL_ACCESS")
    }
}
