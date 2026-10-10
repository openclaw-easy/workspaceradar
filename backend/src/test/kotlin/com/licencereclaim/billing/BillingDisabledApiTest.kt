package com.licencereclaim.billing

import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

/** Billing dark, the default and every deploy until it is switched on: everyone is paid. */
class BillingDisabledApiTest : ApiTestBase() {

    @Test
    fun `everyone is paid, no price is offered, and no notice runs`() {
        val tenant = tenants.create("C-dark", "dark.test")
        val body = objectMapper.readTree(
            mockMvc.get("/api/v1/billing") { signedIn(tenant.id) }
                .andExpect { status { isOk() } }.andReturn().response.contentAsString,
        )
        assertThat(body["enabled"].asBoolean()).isFalse()
        assertThat(body["paid"].asBoolean()).isTrue()
        assertThat(body["prices"]).isEmpty()
        assertThat(body["chargesFrom"].isNull).isTrue()
    }

    @Test
    fun `while dark there is no checkout, portal or sync`() {
        val tenant = tenants.create("C-dark-post", "dark-post.test")
        mockMvc.post("/api/v1/billing/checkout") {
            signedIn(tenant.id)
            contentType = MediaType.APPLICATION_JSON
            content = """{"interval":"MONTH"}"""
        }.andExpect { status { isNotFound() } }
        mockMvc.post("/api/v1/billing/manage") { signedIn(tenant.id) }.andExpect { status { isNotFound() } }
        mockMvc.post("/api/v1/billing/checkout/cs_test_1/sync") { signedIn(tenant.id) }.andExpect { status { isNotFound() } }
    }

    @Test
    fun `with no webhook secret configured the endpoint does not exist`() {
        mockMvc.post("/stripe/webhook") {
            contentType = MediaType.APPLICATION_JSON
            content = """{"id":"evt_1"}"""
            header("Stripe-Signature", "t=1,v1=00")
        }.andExpect { status { isNotFound() } }
    }
}
