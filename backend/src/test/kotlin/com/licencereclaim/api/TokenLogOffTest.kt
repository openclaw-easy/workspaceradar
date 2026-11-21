package com.licencereclaim.api

import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get

/**
 * Token log spec §6, ruling 817: with `TOKEN_LOG_ENABLED` off (the default), a scan asks Google's token log nothing and stores
 * nothing, the endpoint says OFF and nothing else, and the session says so. The full-scan parity is `TokenLogStageTest`'s.
 */
class TokenLogOffTest : ApiTestBase() {
    @Test
    fun `the endpoint answers OFF with nothing in it, the session says so, and no row or token evidence exists`() {
        val (t, j) = runFixtureScan("token-off-api")
        val dto = objectMapper.readTree(mockMvc.get("/api/v1/scans/$j/token-log") { signedIn(t) }.andExpect { status { isOk() } }.andReturn().response.contentAsString)
        assertThat(dto["state"].asText()).isEqualTo("OFF")
        assertThat(dto["requested"]).isEmpty()
        assertThat(dto["changed"]).isEmpty()
        assertThat(dto["windowStart"].isNull).isTrue()
        val session = objectMapper.readTree(mockMvc.get("/api/v1/session") { signedIn(t) }.andReturn().response.contentAsString)
        assertThat(session["tokenLogEnabled"].asBoolean()).isFalse()
        listOf("token_log_scan", "token_log_app").forEach { table ->
            assertThat(jdbc.sql("select count(*) from $table where tenant_id = ?").param(t).query(Int::class.java).single()).describedAs(table).isZero()
        }
        assertThat(jdbc.sql("select count(*) from scan_evidence where tenant_id = ? and endpoint like 'activities.list token%'").param(t).query(Int::class.java).single()).isZero()
    }
}
