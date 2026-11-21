package com.licencereclaim.api

import com.licencereclaim.agent.FindingKind
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.MobileDeviceRepository
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.get

/**
 * Mobile devices spec §7, ruling 1001: with `MOBILE_DEVICES_ENABLED` off (the default), even with the scope held, a scan asks
 * nothing and stores nothing, the endpoint says OFF and nothing else, the grant is 404, People has no count, the session says so,
 * and the device kinds are hidden. The full-scan parity is `MobileDeviceStageTest`'s.
 */
class MobileDevicesOffTest : ApiTestBase() {
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var gates: FeatureGates

    @Test
    fun `everything about phones and tablets is absent with the flag off`() {
        val (t, j) = runFixtureScan("md-off")
        credentials.save(t, "admin@x.test", "rt", OAuthScopes.SENSITIVE + OAuthScopes.DEVICES_READ)
        val dto = objectMapper.readTree(mockMvc.get("/api/v1/scans/$j/mobile-devices") { signedIn(t) }.andExpect { status { isOk() } }.andReturn().response.contentAsString)
        assertThat(dto["state"].asText()).isEqualTo("OFF")
        assertThat(dto["devices"]).isEmpty()
        assertThat(dto["counts"].isNull).isTrue()
        assertThat(dto["grantUrl"].isNull).isTrue()
        val session = objectMapper.readTree(mockMvc.get("/api/v1/session") { signedIn(t) }.andReturn().response.contentAsString)
        assertThat(session["mobileDevicesEnabled"].asBoolean()).isFalse()
        mockMvc.get("/oauth2/grant?feature=DEVICES_READ&return=%2Fsecurity") {
            signedIn(t); sessionAttr(OAuthController.ADMIN_EMAIL_ATTRIBUTE, "admin@x.test")
        }.andExpect { status { isNotFound() } }
        val page = objectMapper.readTree(mockMvc.get("/api/v1/scans/$j/seats") { signedIn(t) }.andReturn().response.contentAsString)
        // Review M-5: no new key on the seat page with the flag off.
        assertThat(page.has("devices")).isFalse()
        assertThat(page.has("devicesRead")).isFalse()
        MobileDeviceRepository.TABLES.forEach { table ->
            assertThat(jdbc.sql("select count(*) from $table where tenant_id = ?").param(t).query(Int::class.java).single()).describedAs(table).isZero()
        }
        assertThat(jdbc.sql("select count(*) from scan_evidence where tenant_id = ? and endpoint = 'mobiledevices.list'").param(t).query(Int::class.java).single()).isZero()
        assertThat(gates.hiddenKinds(tenants.find(t)!!)).containsAll(FindingKind.DEVICE_KINDS)
    }
}
