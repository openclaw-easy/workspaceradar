package com.licencereclaim.billing

import com.licencereclaim.analytics.FunnelEvent
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.post
import java.util.UUID

class BillingCheckoutApiTest : BillingTestBase() {

    private fun checkout(tenantId: UUID, interval: String) =
        mockMvc.post("/api/v1/billing/checkout") {
            signedIn(tenantId)
            contentType = MediaType.APPLICATION_JSON
            content = """{"interval":"$interval"}"""
        }

    @Test
    fun `a free Small domain gets a yearly checkout at the Small yearly price, for its own customer`() {
        val (tenant, _) = tenantWithScan("buyer", licensedUsers = 18)

        val body = checkout(tenant.id, "YEAR").andExpect { status { isOk() } }.andReturn().response.contentAsString

        val request = stripe.checkoutRequests.single()
        assertThat(objectMapper.readTree(body)["url"].asText()).startsWith("https://checkout.stripe.test/cs_test_fake_")
        assertThat(request.priceId).isEqualTo("price_small_year")
        assertThat(request.googleCustomerId).isEqualTo("C-buyer")
        assertThat(request.successUrl).isEqualTo("https://app.test/?view=settings&checkout=success&session_id={CHECKOUT_SESSION_ID}")
        assertThat(request.cancelUrl).isEqualTo("https://app.test/?view=settings&checkout=cancelled")
        assertThat(stripe.customersCreated).containsExactly("C-buyer" to "buyer.test")
        assertThat(accounts.find("C-buyer")!!.stripeCustomerId).isEqualTo(request.customerId)
        assertThat(analytics.events.map { it.event to it.reason }).containsExactly(FunnelEvent.CHECKOUT_STARTED to "small_year")
    }

    @Test
    fun `a second checkout reuses the Stripe customer`() {
        val (tenant, _) = tenantWithScan("again", licensedUsers = 2)
        checkout(tenant.id, "MONTH").andExpect { status { isOk() } }
        checkout(tenant.id, "MONTH").andExpect { status { isOk() } }
        assertThat(stripe.customersCreated).hasSize(1)
        assertThat(stripe.checkoutRequests.map { it.customerId }.distinct()).hasSize(1)
    }

    @Test
    fun `a domain of 26 checks out at the Business price`() {
        val (tenant, _) = tenantWithScan("big", licensedUsers = 26)
        checkout(tenant.id, "MONTH").andExpect { status { isOk() } }
        assertThat(stripe.checkoutRequests.single().priceId).isEqualTo("price_business_month")
    }

    @Test
    fun `no checkout before a scan has told us the tier`() {
        val tenant = tenants.create("C-early", "early.test")
        checkout(tenant.id, "MONTH").andExpect {
            status { isConflict() }
            jsonPath("$.reason") { value(BillingReasons.NO_SCAN_YET) }
        }
        assertThat(stripe.checkoutRequests).isEmpty()
        assertThat(stripe.customersCreated).isEmpty()
    }

    @Test
    fun `a paying or complimentary domain is not sold a second plan`() {
        val (payer, _) = tenantWithScan("paying", licensedUsers = 3)
        subscribe(payer.googleCustomerId)
        checkout(payer.id, "MONTH").andExpect { status { isConflict() }; jsonPath("$.reason") { value(BillingReasons.ALREADY_PAID) } }
        val comp = tenants.create("C-comp-1", "comp.test")
        checkout(comp.id, "MONTH").andExpect { status { isConflict() } }
        assertThat(stripe.checkoutRequests).isEmpty()
    }

    @Test
    fun `a payer whose webhook was lost is found paid at Stripe and not sold twice`() {
        val (tenant, _) = tenantWithScan("lostwebhook", licensedUsers = 3)
        val sub = subscribe(tenant.googleCustomerId, status = "incomplete")
        stripe.setSubscription(sub.copy(status = "active")) // paid at Stripe; the event never arrived

        checkout(tenant.id, "MONTH").andExpect { status { isConflict() }; jsonPath("$.reason") { value(BillingReasons.ALREADY_PAID) } }

        assertThat(accounts.find(tenant.googleCustomerId)!!.status).isEqualTo("active")
        assertThat(stripe.checkoutRequests).isEmpty()
    }

    @Test
    fun `a bad interval is a 400`() {
        val (tenant, _) = tenantWithScan("badinterval", licensedUsers = 3)
        checkout(tenant.id, "WEEK").andExpect { status { isBadRequest() } }
    }

    @Test
    fun `the portal opens for a domain with a Stripe customer, and not for one without`() {
        val (payer, _) = tenantWithScan("portal", licensedUsers = 3)
        subscribe(payer.googleCustomerId)
        val body = mockMvc.post("/api/v1/billing/manage") { signedIn(payer.id) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString
        assertThat(objectMapper.readTree(body)["url"].asText()).isEqualTo("https://billing.stripe.test/p/cus_C-portal")
        assertThat(stripe.portalRequests).containsExactly("cus_C-portal")

        val stranger = tenants.create("C-nocustomer", "nocustomer.test")
        mockMvc.post("/api/v1/billing/manage") { signedIn(stranger.id) }.andExpect { status { isNotFound() } }
    }

    @Test
    fun `returning from checkout syncs the caller's own session and counts the subscription once`() {
        val (tenant, _) = tenantWithScan("returning", licensedUsers = 3)
        checkout(tenant.id, "MONTH").andExpect { status { isOk() } }
        val session = stripe.sessions.values.single()
        stripe.completeCheckout(session.id, stripe.putSubscription(session.customerId!!, tenant.googleCustomerId))

        val body = mockMvc.post("/api/v1/billing/checkout/${session.id}/sync") { signedIn(tenant.id) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString
        mockMvc.post("/api/v1/billing/checkout/${session.id}/sync") { signedIn(tenant.id) }.andExpect { status { isOk() } }

        assertThat(objectMapper.readTree(body)["paid"].asBoolean()).isTrue()
        assertThat(analytics.events.map { it.event to it.reason }).containsExactly(
            FunnelEvent.CHECKOUT_STARTED to "small_month",
            FunnelEvent.SUBSCRIPTION_STARTED to "small_month",
        )
    }

    @Test
    fun `another domain's checkout session, an unknown one and a malformed id are all 404`() {
        val (owner, _) = tenantWithScan("sessionowner", licensedUsers = 3)
        checkout(owner.id, "MONTH").andExpect { status { isOk() } }
        val session = stripe.sessions.values.single()
        stripe.completeCheckout(session.id, stripe.putSubscription(session.customerId!!, owner.googleCustomerId))
        val other = tenants.create("C-snooper", "snooper.test")

        mockMvc.post("/api/v1/billing/checkout/${session.id}/sync") { signedIn(other.id) }.andExpect { status { isNotFound() } }
        mockMvc.post("/api/v1/billing/checkout/cs_test_unknown/sync") { signedIn(other.id) }.andExpect { status { isNotFound() } }
        mockMvc.post("/api/v1/billing/checkout/not-a-session/sync") { signedIn(other.id) }.andExpect { status { isNotFound() } }
        assertThat(accounts.find("C-snooper")).isNull()
        assertThat(stripe.subscriptionFetches).isEmpty()
    }
}
