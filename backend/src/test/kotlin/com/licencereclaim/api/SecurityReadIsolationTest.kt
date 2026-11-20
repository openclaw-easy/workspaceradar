package com.licencereclaim.api

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.PostgresTestBase
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.ask.AskQuestion
import com.licencereclaim.ask.AskService
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.SecurityReadRepository
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.scan.ScanOrchestrator
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.mock.mockito.SpyBean
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import java.util.UUID

/**
 * Review fix 5, as the admin log (ruling 271): the stored security reads are optional to the agent's hook, the hygiene view and
 * Ask. A failure reading them is "not read", never a failed hook, page or answer.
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
class SecurityReadIsolationTest : PostgresTestBase() {
    @SpyBean lateinit var securityReads: SecurityReadRepository
    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var objectMapper: ObjectMapper
    @Autowired lateinit var tenants: TenantRepository
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var orchestrator: ScanOrchestrator
    @Autowired lateinit var jobs: ScanJobRepository
    @Autowired lateinit var findings: FindingRepository
    @Autowired lateinit var ask: AskService

    @Test
    fun `a failure reading the stored security reads fails no hook, page or answer`() {
        val t = tenants.create("C-sec-preview", "${UUID.randomUUID()}.test").id
        credentials.save(t, "admin@sec.test", "refresh", OAuthScopes.SENSITIVE + OAuthScopes.SECURITY_READ)
        doAnswer { if (it.arguments[0] == t) throw IllegalStateException("simulated read failure") else it.callRealMethod() }.whenever(securityReads).forScan(any(), any())
        doAnswer { if (it.arguments[0] == t) throw IllegalStateException("simulated read failure") else it.callRealMethod() }.whenever(securityReads).roles(any(), any())

        val job = orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.clientWithSecurityReads(), FixtureDomain.TODAY).id
        val open = findings.open(t)
        assertThat(open).describedAs("the hook ran").isNotEmpty()
        assertThat(open.map { it.kind }).noneMatch { it in FindingKind.SETTINGS_KINDS }

        val hygiene = objectMapper.readTree(mockMvc.get("/api/v1/scans/$job/hygiene") { signedIn(t) }.andExpect { status { isOk() } }.andReturn().response.contentAsString)
        assertThat(hygiene["seats"]).isNotEmpty().allSatisfy { assertThat(it["roleNames"].isNull).isTrue() }

        val who = ask.answer(tenants.find(t)!!, jobs.find(t, job)!!, AskQuestion.WHO_ADMINS)
        assertThat(who.sentence).isNotBlank()
        assertThat(who.notes).noneMatch { "group" in it }
    }
}
