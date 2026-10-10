package com.licencereclaim.billing

import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get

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
}
