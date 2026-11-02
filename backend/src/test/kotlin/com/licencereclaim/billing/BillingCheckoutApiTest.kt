package com.licencereclaim.billing

import com.licencereclaim.analytics.FunnelEvent
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.post
import java.time.Instant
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
    fun `a second checkout reuses the Stripe customer and the still-open session`() {
        val (tenant, _) = tenantWithScan("again", licensedUsers = 2)
        val first = objectMapper.readTree(checkout(tenant.id, "MONTH").andExpect { status { isOk() } }.andReturn().response.contentAsString)["url"].asText()
        val second = objectMapper.readTree(checkout(tenant.id, "MONTH").andExpect { status { isOk() } }.andReturn().response.contentAsString)["url"].asText()
        assertThat(second).isEqualTo(first)
        assertThat(stripe.checkoutRequests).hasSize(1)
        assertThat(stripe.customersCreated).hasSize(1)
    }

    @Test
    fun `a customer already paid at Stripe whose webhooks were lost is found and not sold again`() {
        val (tenant, _) = tenantWithScan("nostoredsub", licensedUsers = 3)
        accounts.createIfAbsent(tenant.googleCustomerId, "cus_nostored", Instant.now().minusSeconds(60))
        val sub = stripe.putSubscription("cus_nostored", tenant.googleCustomerId)

        checkout(tenant.id, "MONTH").andExpect { status { isConflict() }; jsonPath("$.reason") { value(BillingReasons.ALREADY_PAID) } }

        assertThat(stripe.checkoutRequests).isEmpty()
        assertThat(accounts.find(tenant.googleCustomerId)!!.stripeSubscriptionId).isEqualTo(sub.id)
        assertThat(billing.isPaid(tenants.find(tenant.id)!!)).isTrue()
    }

    @Test
    fun `an open checkout session of the customer is returned instead of a second one`() {
        val (tenant, _) = tenantWithScan("opensession", licensedUsers = 3)
        accounts.createIfAbsent(tenant.googleCustomerId, "cus_open", Instant.now().minusSeconds(60))
        stripe.sessions["cs_test_open"] = StripeCheckoutSession(
            "cs_test_open", "https://checkout.stripe.test/cs_test_open", tenant.googleCustomerId, "cus_open", null, "wr_small_year",
        )

        val body = checkout(tenant.id, "YEAR").andExpect { status { isOk() } }.andReturn().response.contentAsString

        assertThat(objectMapper.readTree(body)["url"].asText()).isEqualTo("https://checkout.stripe.test/cs_test_open")
        assertThat(stripe.checkoutRequests).isEmpty()
        assertThat(stripe.expiredSessions).isEmpty()
    }

    @Test
    fun `choosing yearly after a monthly session was opened expires that session and opens a yearly one`() {
        val (tenant, _) = tenantWithScan("changedmind", licensedUsers = 3)
        val monthly = objectMapper.readTree(checkout(tenant.id, "MONTH").andExpect { status { isOk() } }.andReturn().response.contentAsString)["url"].asText()

        val yearly = objectMapper.readTree(checkout(tenant.id, "YEAR").andExpect { status { isOk() } }.andReturn().response.contentAsString)["url"].asText()

        assertThat(yearly).isNotEqualTo(monthly)
        assertThat(stripe.checkoutRequests.map { it.priceId }).containsExactly("price_small_month", "price_small_year")
        assertThat(stripe.expiredSessions).containsExactly(monthly.substringAfterLast('/'))
        assertThat(stripe.customersCreated).hasSize(1)
    }

    @Test
    fun `a session opened before the domain grew past 25 is expired, and the Business price is sold`() {
        val (tenant, _) = tenantWithScan("grew", licensedUsers = 3)
        accounts.createIfAbsent(tenant.googleCustomerId, "cus_grew", Instant.now().minusSeconds(60))
        stripe.sessions["cs_test_small"] = StripeCheckoutSession(
            "cs_test_small", "https://checkout.stripe.test/cs_test_small", tenant.googleCustomerId, "cus_grew", null, "wr_small_month",
        )
        seedFinishedScan(jdbc, tenant.id, licensedUsers = 30)

        checkout(tenant.id, "MONTH").andExpect { status { isOk() } }

        assertThat(stripe.expiredSessions).containsExactly("cs_test_small")
        assertThat(stripe.checkoutRequests.single().priceId).isEqualTo("price_business_month")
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
    fun `a stored subscription that is live but unpaid sends the admin to fix it, not to buy a second one`() {
        val (tenant, _) = tenantWithScan("unpaid", licensedUsers = 3)
        subscribe(tenant.googleCustomerId, status = "unpaid")

        checkout(tenant.id, "MONTH").andExpect {
            status { isConflict() }
            jsonPath("$.reason") { value(BillingReasons.SUBSCRIPTION_NEEDS_ATTENTION) }
        }

        assertThat(stripe.checkoutRequests).isEmpty()
    }

    @Test
    fun `an incomplete subscription only Stripe knows about is stored, and also needs attention`() {
        val (tenant, _) = tenantWithScan("incompleteonly", licensedUsers = 3)
        accounts.createIfAbsent(tenant.googleCustomerId, "cus_incompleteonly", Instant.now().minusSeconds(60))
        val sub = stripe.putSubscription("cus_incompleteonly", tenant.googleCustomerId, status = "incomplete")

        checkout(tenant.id, "YEAR").andExpect {
            status { isConflict() }
            jsonPath("$.reason") { value(BillingReasons.SUBSCRIPTION_NEEDS_ATTENTION) }
        }

        assertThat(stripe.checkoutRequests).isEmpty()
        assertThat(accounts.find(tenant.googleCustomerId)!!.stripeSubscriptionId).isEqualTo(sub.id)
    }

    @Test
    fun `a declined card goes back to the same open session, so the admin can pay and no second subscription starts`() {
        val (tenant, _) = tenantWithScan("declined", licensedUsers = 3)
        val first = objectMapper.readTree(checkout(tenant.id, "MONTH").andExpect { status { isOk() } }.andReturn().response.contentAsString)["url"].asText()
        val incomplete = stripe.declineCheckout(stripe.sessions.values.single().id)

        val again = objectMapper.readTree(checkout(tenant.id, "MONTH").andExpect { status { isOk() } }.andReturn().response.contentAsString)["url"].asText()

        assertThat(again).isEqualTo(first)
        assertThat(stripe.checkoutRequests).hasSize(1)
        assertThat(stripe.expiredSessions).isEmpty()
        assertThat(accounts.find(tenant.googleCustomerId)!!.stripeSubscriptionId).isEqualTo(incomplete.id)
        assertThat(billing.isPaid(tenants.find(tenant.id)!!)).isFalse()
    }

    @Test
    fun `after a declined card, choosing yearly expires the session, which ends its incomplete subscription, before selling yearly`() {
        val (tenant, _) = tenantWithScan("declinedyearly", licensedUsers = 3)
        checkout(tenant.id, "MONTH").andExpect { status { isOk() } }
        val session = stripe.sessions.values.single()
        val incomplete = stripe.declineCheckout(session.id)

        checkout(tenant.id, "YEAR").andExpect { status { isOk() } }

        assertThat(stripe.expiredSessions).containsExactly(session.id)
        assertThat(stripe.checkoutRequests.map { it.priceId }).containsExactly("price_small_month", "price_small_year")
        assertThat(stripe.liveSubscriptions(session.customerId!!).map { it.id }).doesNotContain(incomplete.id)
    }

    @Test
    fun `if the incomplete subscription outlives its expired session, nothing more is sold until it has gone`() {
        val (tenant, _) = tenantWithScan("slowexpiry", licensedUsers = 3)
        checkout(tenant.id, "MONTH").andExpect { status { isOk() } }
        stripe.declineCheckout(stripe.sessions.values.single().id)
        stripe.expiryLeavesSubscription = true

        checkout(tenant.id, "YEAR").andExpect {
            status { isConflict() }
            jsonPath("$.reason") { value(BillingReasons.SUBSCRIPTION_NEEDS_ATTENTION) }
        }

        assertThat(stripe.checkoutRequests).hasSize(1)
    }

    /**
     * Stripe keeps the item's current_period_end on a cancelled subscription (its example answer to
     * DELETE shows one in the future). Nobody paid for that period, so it must not read as paid.
     */
    @Test
    fun `the incomplete subscription an expired session ended never makes the domain paid, however often Stripe tells us`() {
        val (tenant, _) = tenantWithScan("nofreemonth", licensedUsers = 3)
        checkout(tenant.id, "MONTH").andExpect { status { isOk() } }
        val session = stripe.sessions.values.single()
        val incomplete = stripe.declineCheckout(session.id)
        checkout(tenant.id, "MONTH").andExpect { status { isOk() } } // stores the incomplete subscription
        stripe.expireCheckoutSession(session.id)
        assertThat(stripe.subscriptions.getValue(incomplete.id).currentPeriodEnd).isAfter(Instant.now())

        billing.syncSubscription(incomplete.id, tenant.googleCustomerId)
        billing.syncSubscription(incomplete.id, tenant.googleCustomerId)

        assertThat(accounts.find(tenant.googleCustomerId)!!.status).isEqualTo("canceled")
        assertThat(billing.isPaid(tenants.find(tenant.id)!!)).isFalse()
    }

    @Test
    fun `an unpaid subscription needs the portal even with a checkout session open`() {
        val (tenant, _) = tenantWithScan("unpaidopen", licensedUsers = 3)
        subscribe(tenant.googleCustomerId, status = "unpaid")
        stripe.sessions["cs_test_open"] = StripeCheckoutSession(
            "cs_test_open", "https://checkout.stripe.test/cs_test_open", tenant.googleCustomerId, "cus_C-unpaidopen", null, "wr_small_month",
        )

        checkout(tenant.id, "MONTH").andExpect { jsonPath("$.reason") { value(BillingReasons.SUBSCRIPTION_NEEDS_ATTENTION) } }

        assertThat(stripe.expiredSessions).isEmpty()
        assertThat(stripe.checkoutRequests).isEmpty()
    }

    @Test
    fun `a past-due payer is still paid, so already paid`() {
        val (tenant, _) = tenantWithScan("pastdue", licensedUsers = 3)
        subscribe(tenant.googleCustomerId, status = "past_due")
        checkout(tenant.id, "MONTH").andExpect { status { isConflict() }; jsonPath("$.reason") { value(BillingReasons.ALREADY_PAID) } }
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
