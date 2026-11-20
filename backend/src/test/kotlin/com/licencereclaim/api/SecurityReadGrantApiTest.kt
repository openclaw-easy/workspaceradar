package com.licencereclaim.api

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.PostgresTestBase
import com.licencereclaim.auth.GoogleOAuthService
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockHttpServletRequestDsl
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.web.util.UriComponentsBuilder
import java.util.UUID

/**
 * Settings audit spec §5, rulings 389 and 509, through the real controller and gates: the security-read grant exists only for
 * a tenant the gate is on for (here the preview list), an unknown feature is 404, and a link without a feature is still the
 * write grant it always was.
 */
@AutoConfigureMockMvc
@TestPropertySource(
    properties = [
        "agent.enabled=true", "agent.actions-enabled=true", "agent.suspensions-enabled=true", "agent.from=radar@app.test",
        "agent.app-base-url=https://app.test", "agent.link-key=${com.licencereclaim.agent.AGENT_TEST_KEY}", "agent.name=Radar",
        "licencereclaim.security-reads.preview-customer-ids=C-sec-preview, C-sec-other-preview",
    ],
)
@org.springframework.context.annotation.Import(com.licencereclaim.agent.RecordingMailConfig::class)
class SecurityReadGrantApiTest : PostgresTestBase() {
    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var tenants: TenantRepository
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var provisioner: com.licencereclaim.auth.TenantProvisioner

    private fun tenant(customerId: String): UUID {
        val t = tenants.create(customerId, "$customerId.test")
        credentials.save(t.id, "admin@$customerId.test", "refresh", OAuthScopes.SENSITIVE)
        return t.id
    }

    private fun MockHttpServletRequestDsl.admin(tenantId: UUID) {
        signedIn(tenantId)
        sessionAttr(OAuthController.ADMIN_EMAIL_ATTRIBUTE, "admin@x.test")
    }

    private fun scopesOf(location: String): List<String> =
        UriComponentsBuilder.fromUriString(location).build(true).queryParams.getFirst("scope")!!
            .let { java.net.URLDecoder.decode(it, "UTF-8") }.split(" ")

    @Test
    fun `a previewed tenant is offered the read grant, which asks Google for exactly the read scopes`() {
        val t = tenant("C-sec-preview")
        val session = objectMapper.readTree(mockMvc.get("/api/v1/session") { admin(t) }.andReturn().response.contentAsString)
        assertThat(session["securityReadsEnabled"].asBoolean()).isTrue()

        val location = mockMvc.get("/oauth2/grant?feature=SECURITY_READ&return=%2Fsecurity%23settings-audit") { admin(t) }
            .andExpect { status { is3xxRedirection() } }.andReturn().response.redirectedUrl!!
        assertThat(location).startsWith("https://accounts.google.com/o/oauth2/v2/auth?")
        assertThat(scopesOf(location)).containsExactlyElementsOf(GoogleOAuthService.SCOPES + OAuthScopes.SECURITY_READ)
        assertThat(location).contains("include_granted_scopes=true").contains("login_hint=")
    }

    @Test
    fun `a tenant outside the preview gets no read grant and is told nothing is on`() {
        val t = tenant("C-sec-not-listed")
        val session = objectMapper.readTree(mockMvc.get("/api/v1/session") { admin(t) }.andReturn().response.contentAsString)
        assertThat(session["securityReadsEnabled"].asBoolean()).isFalse()
        mockMvc.get("/oauth2/grant?feature=SECURITY_READ&return=%2Fsecurity") { admin(t) }.andExpect { status { isNotFound() } }
    }

    @Test
    fun `an unknown feature is 404, and an old link without one still asks for the write scope alone`() {
        val t = tenant("C-sec-other-preview")
        mockMvc.get("/oauth2/grant?feature=ARCHIVE&return=%2Fhome") { admin(t) }.andExpect { status { isNotFound() } }
        val location = mockMvc.get("/oauth2/grant?return=%2Fhome%3Fproposal%3Dp1") { admin(t) }
            .andExpect { status { is3xxRedirection() } }.andReturn().response.redirectedUrl!!
        assertThat(scopesOf(location)).containsExactlyElementsOf(OAuthScopes.WITH_ACTIONS)
        assertThat(scopesOf(location)).doesNotContainAnyElementsOf(OAuthScopes.SECURITY_READ)
    }

    @Test
    fun `the provisioner Spring builds starts real scans after a read grant`() {
        val field = com.licencereclaim.auth.TenantProvisioner::class.java.getDeclaredField("scans").apply { isAccessible = true }
        assertThat(field.get(provisioner)).isInstanceOf(com.licencereclaim.scan.ScanStarter::class.java)
    }
}
