package com.licencereclaim.billing

import com.licencereclaim.agent.AGENT_TEST_KEY
import com.licencereclaim.agent.RecordingMailConfig
import com.licencereclaim.agent.RoutineKind
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.persistence.AgentRoutineRepository
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.put
import java.time.Instant

/**
 * Routines with billing on: switching one on is paid, switching one off never is, so a domain whose
 * plan lapsed can always stop the emails (agent spec §2.4).
 */
@TestPropertySource(
    properties = [
        "agent.enabled=true", "agent.from=radar@app.test", "agent.app-base-url=https://app.test",
        "agent.link-key=$AGENT_TEST_KEY", "agent.name=Radar",
    ],
)
@Import(RecordingMailConfig::class)
class AgentRoutineBillingTest : BillingTestBase() {
    @Autowired lateinit var routines: AgentRoutineRepository

    private fun put(tenantId: java.util.UUID, enabled: Boolean) = mockMvc.put("/api/v1/agent/routines/WEEKLY_BRIEFING") {
        signedIn(tenantId)
        sessionAttr(OAuthController.ADMIN_EMAIL_ATTRIBUTE, "admin@lapsed.test")
        contentType = MediaType.APPLICATION_JSON
        content = """{"enabled":$enabled}"""
    }

    @Test
    fun `a free domain cannot switch a routine on, and can always switch one off`() {
        val (tenantId, _) = runFixtureScan("agent-lapsed")
        // On from when the plan was paid.
        routines.set(tenantId, RoutineKind.WEEKLY_BRIEFING, true, "admin@lapsed.test", "admin@lapsed.test", Instant.now())
        put(tenantId, true).andExpect {
            status { isPaymentRequired() }
            jsonPath("$.reason") { value(BillingReasons.PAID_FEATURE) }
        }
        put(tenantId, false).andExpect {
            status { isOk() }
            jsonPath("$.enabled") { value(false) }
        }
        assertThat(routines.find(tenantId, RoutineKind.WEEKLY_BRIEFING)!!.enabled).isFalse()
    }

    @Test
    fun `a paying domain switches it on`() {
        val (tenantId, _) = runFixtureScan("agent-paying")
        subscribe(tenants.find(tenantId)!!.googleCustomerId)
        put(tenantId, true).andExpect { status { isOk() }; jsonPath("$.enabled") { value(true) } }
    }
}
