package com.licencereclaim.billing

import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

/**
 * Billing switched off again after domains had paid, with the Stripe key still set. Everyone is
 * paid, as while dark, but a domain whose subscription Stripe still holds keeps seeing it and can
 * still reach the portal to cancel it: switching billing off never stops Stripe charging.
 */
@TestPropertySource(properties = ["billing.enabled=false"])
class BillingSwitchedOffApiTest : BillingTestBase() {

    @Test
    fun `a domain that subscribed still sees its subscription and can manage it`() {
        val (tenant, _) = tenantWithScan("stillsubscribed", licensedUsers = 3)
        subscribe(tenant.googleCustomerId, lookupKey = "wr_small_year")

        val body = objectMapper.readTree(
            mockMvc.get("/api/v1/billing") { signedIn(tenant.id) }.andExpect { status { isOk() } }.andReturn().response.contentAsString,
        )
        assertThat(body["enabled"].asBoolean()).isFalse()
        assertThat(body["paid"].asBoolean()).isTrue()
        assertThat(body["status"].asText()).isEqualTo("active")
        assertThat(body["interval"].asText()).isEqualTo("YEAR")
        assertThat(body["prices"]).isEmpty()

        val manage = mockMvc.post("/api/v1/billing/manage") { signedIn(tenant.id) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString
        assertThat(objectMapper.readTree(manage)["url"].asText()).isEqualTo("https://billing.stripe.test/p/cus_C-stillsubscribed")
    }

    @Test
    fun `a domain that never subscribed sees billing exactly as while dark`() {
        val tenant = tenants.create("C-neversubscribed", "neversubscribed.test")
        val body = objectMapper.readTree(
            mockMvc.get("/api/v1/billing") { signedIn(tenant.id) }.andExpect { status { isOk() } }.andReturn().response.contentAsString,
        )
        assertThat(body["status"].isNull).isTrue()
        mockMvc.post("/api/v1/billing/manage") { signedIn(tenant.id) }.andExpect { status { isNotFound() } }
        assertThat(stripe.portalRequests).isEmpty()
    }
}
