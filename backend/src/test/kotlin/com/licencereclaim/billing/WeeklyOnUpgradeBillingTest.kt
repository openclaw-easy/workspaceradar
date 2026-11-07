package com.licencereclaim.billing

import com.licencereclaim.agent.AGENT_TEST_KEY
import com.licencereclaim.agent.RecordingMailConfig
import com.licencereclaim.agent.RoutineKind
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.persistence.AgentRoutineRepository
import com.licencereclaim.agent.RoutineVia
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

/** The weekly briefing comes on at the checkout sync and at Home, with real billing and the Stripe double. */
@TestPropertySource(
    properties = [
        "agent.enabled=true", "agent.from=radar@app.test", "agent.app-base-url=https://app.test",
        "agent.link-key=$AGENT_TEST_KEY", "agent.name=Radar",
    ],
)
@Import(RecordingMailConfig::class)
class WeeklyOnUpgradeBillingTest : BillingTestBase() {
    @Autowired lateinit var routines: AgentRoutineRepository

    @Test
    fun `the checkout sync switches it on`() {
        val (tenant, _) = tenantWithScan("upgrade-sync", licensedUsers = 3)
        mockMvc.post("/api/v1/billing/checkout") {
            signedIn(tenant.id)
            contentType = org.springframework.http.MediaType.APPLICATION_JSON
            content = """{"interval":"MONTH"}"""
        }.andExpect { status { isOk() } }
        val session = stripe.sessions.values.single()
        stripe.completeCheckout(session.id, stripe.putSubscription(session.customerId!!, tenant.googleCustomerId))

        mockMvc.post("/api/v1/billing/checkout/${session.id}/sync") {
            signedIn(tenant.id)
            sessionAttr(OAuthController.ADMIN_EMAIL_ATTRIBUTE, "Payer@upgrade.test")
        }.andExpect { status { isOk() } }

        val row = routines.find(tenant.id, RoutineKind.WEEKLY_BRIEFING)!!
        assertThat(row.enabled).isTrue()
        assertThat(row.via).isEqualTo(RoutineVia.UPGRADE)
        assertThat(row.recipient).isEqualTo("payer@upgrade.test")
    }

    @Test
    fun `Home catches a lost return`() {
        val (tenantId, _) = runFixtureScan("upgrade-home")
        subscribe(tenants.find(tenantId)!!.googleCustomerId)
        assertThat(routines.find(tenantId, RoutineKind.WEEKLY_BRIEFING)).isNull()

        mockMvc.get("/api/v1/agent/home") {
            signedIn(tenantId)
            sessionAttr(OAuthController.ADMIN_EMAIL_ATTRIBUTE, "admin@home.test")
        }.andExpect {
            status { isOk() }
            jsonPath("$.routines[?(@.kind=='WEEKLY_BRIEFING')].enabledVia") { value("UPGRADE") }
        }

        val row = routines.find(tenantId, RoutineKind.WEEKLY_BRIEFING)!!
        assertThat(row.enabled).isTrue()
        assertThat(row.via).isEqualTo(RoutineVia.UPGRADE)
        mockMvc.get("/api/v1/agent/routines") { signedIn(tenantId) }.andExpect {
            status { isOk() }
            jsonPath("$[?(@.kind=='WEEKLY_BRIEFING')].enabledVia") { value("UPGRADE") }
        }
    }

    @Test
    fun `a complimentary tenant is not switched on`() {
        val tenant = tenants.create("C-comp-1", "comp.test")
        seedFinishedScan(jdbc, tenant.id, 3)

        mockMvc.get("/api/v1/agent/home") {
            signedIn(tenant.id)
            sessionAttr(OAuthController.ADMIN_EMAIL_ATTRIBUTE, "admin@comp.test")
        }.andExpect { status { isOk() } }

        assertThat(routines.find(tenant.id, RoutineKind.WEEKLY_BRIEFING)).isNull()
    }

    @Test
    fun `a canceled subscription still in its period is not a new upgrade`() {
        val (tenantId, _) = runFixtureScan("upgrade-canceled")
        subscribe(tenants.find(tenantId)!!.googleCustomerId, status = "canceled")

        mockMvc.get("/api/v1/agent/home") {
            signedIn(tenantId)
            sessionAttr(OAuthController.ADMIN_EMAIL_ATTRIBUTE, "admin@canceled.test")
        }.andExpect { status { isOk() } }

        assertThat(routines.find(tenantId, RoutineKind.WEEKLY_BRIEFING)).isNull()
    }
}
