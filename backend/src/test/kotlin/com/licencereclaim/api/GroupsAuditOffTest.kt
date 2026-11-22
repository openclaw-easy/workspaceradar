package com.licencereclaim.api

import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get

/** Groups audit spec §5, ruling 950: with `GROUPS_AUDIT_ENABLED` off the section, its grant and its flag do not exist. */
class GroupsAuditOffTest : ApiTestBase() {
    @Test
    fun `off, the section is 404, the grant is 404 and the session says false`() {
        val (t, _) = runFixtureScan("groups-off")
        assertThat(mockMvc.get("/api/v1/security/groups") { signedIn(t) }.andReturn().response.status).isEqualTo(404)
        assertThat(mockMvc.get("/oauth2/grant?feature=GROUPS_READ") { signedIn(t) }.andReturn().response.status).isEqualTo(404)
        val session = objectMapper.readTree(mockMvc.get("/api/v1/session") { signedIn(t) }.andReturn().response.contentAsString)
        assertThat(session["groupsAuditEnabled"].asBoolean()).isFalse()
        assertThat(jdbc.sql("select count(*) from groups_audit_scan where tenant_id = ?").param(t).query(Int::class.java).single()).isZero()
    }
}
