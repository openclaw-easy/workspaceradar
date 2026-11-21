package com.licencereclaim.api

import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get

/**
 * Alert center spec §6, ruling 900: with `ALERT_CENTER_ENABLED` off (the default), a scan asks the Alert Center nothing and stores
 * nothing, the endpoint says OFF and nothing else, the session says so, the grant link is 404, and Home has no alert line. The
 * full-scan parity is `AlertCenterStageTest`'s.
 */
class AlertCenterOffTest : ApiTestBase() {
    @Test
    fun `the endpoint answers OFF with nothing in it, the session says so, the grant is 404, and no row or alert evidence exists`() {
        val (t, j) = runFixtureScan("alert-off-api")
        val dto = objectMapper.readTree(mockMvc.get("/api/v1/scans/$j/alert-center") { signedIn(t) }.andExpect { status { isOk() } }.andReturn().response.contentAsString)
        assertThat(dto["state"].asText()).isEqualTo("OFF")
        assertThat(dto["groups"]).isEmpty()
        assertThat(dto["consoleUrl"].isNull).isTrue()
        val session = objectMapper.readTree(mockMvc.get("/api/v1/session") { signedIn(t) }.andReturn().response.contentAsString)
        assertThat(session.has("alertCenterEnabled")).describedAs("no new key with the flag off (review M-5)").isFalse()
        mockMvc.get("/oauth2/grant?feature=ALERT_CENTER&return=/security") { signedIn(t) }.andExpect { status { isNotFound() } }
        listOf("alert_center_scan", "alert_center_alert").forEach { table ->
            assertThat(jdbc.sql("select count(*) from $table where tenant_id = ?").param(t).query(Int::class.java).single()).describedAs(table).isZero()
        }
        assertThat(jdbc.sql("select count(*) from scan_evidence where tenant_id = ? and api = 'alertcenter'").param(t).query(Int::class.java).single()).isZero()
    }
}
