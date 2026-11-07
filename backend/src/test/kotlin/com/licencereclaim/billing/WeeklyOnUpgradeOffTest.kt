package com.licencereclaim.billing

import com.licencereclaim.auth.OAuthController
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.post

/** With the agent off, a paid checkout sync leaves `agent_routine` empty. */
class WeeklyOnUpgradeOffTest : BillingTestBase() {
    @Test
    fun `with the agent off nothing happens`() {
        val (tenant, _) = tenantWithScan("upgrade-agent-off", licensedUsers = 3)
        mockMvc.post("/api/v1/billing/checkout") {
            signedIn(tenant.id)
            contentType = MediaType.APPLICATION_JSON
            content = """{"interval":"MONTH"}"""
        }.andExpect { status { isOk() } }
        val session = stripe.sessions.values.single()
        stripe.completeCheckout(session.id, stripe.putSubscription(session.customerId!!, tenant.googleCustomerId))

        mockMvc.post("/api/v1/billing/checkout/${session.id}/sync") {
            signedIn(tenant.id)
            sessionAttr(OAuthController.ADMIN_EMAIL_ATTRIBUTE, "payer@off.test")
        }.andExpect { status { isOk() } }

        assertThat(jdbc.sql("select count(*) from agent_routine where tenant_id = ?").param(tenant.id).query(Long::class.java).single()).isZero()
    }
}
