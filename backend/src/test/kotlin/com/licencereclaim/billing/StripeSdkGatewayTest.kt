package com.licencereclaim.billing

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import com.stripe.exception.StripeException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * The real gateway's requests, against a local server (spec §8): the parameters Stripe must see --
 * `managed_payments`, `proration_behavior=none`, the lookup keys -- are asserted on the wire, not
 * on the SDK's builders.
 */
class StripeSdkGatewayTest {

    private val server = MockWebServer()
    private lateinit var gateway: StripeSdkGateway

    @BeforeEach
    fun start() {
        server.start()
        gateway = StripeSdkGateway("sk_test_123", server.url("/").toString().trimEnd('/'), maxNetworkRetries = 0)
    }

    @AfterEach
    fun stop() = server.shutdown()

    private fun json(body: String, code: Int = 200) =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    private fun decoded(s: String): String = URLDecoder.decode(s, StandardCharsets.UTF_8)

    private fun priceJson(id: String, key: String, amount: Long, interval: String) =
        """{"id":"$id","object":"price","active":true,"currency":"eur","lookup_key":"$key","unit_amount":$amount,"type":"recurring","recurring":{"interval":"$interval","interval_count":1},"tax_behavior":"inclusive"}"""

    private fun subscriptionJson(
        status: String = "active",
        cancel: Boolean = false,
        cancelAt: Long? = null,
        endedAt: Long? = null,
        canceledAt: Long? = null,
        reason: String? = null,
    ) =
        """{"id":"sub_1","object":"subscription","customer":"cus_1","status":"$status","cancel_at_period_end":$cancel,"cancel_at":$cancelAt,
            "canceled_at":$canceledAt,"ended_at":$endedAt,
            "cancellation_details":{"comment":null,"feedback":null,"reason":${reason?.let { "\"$it\"" }}},
            "metadata":{"google_customer_id":"C0abc"},
            "items":{"object":"list","has_more":false,"url":"/v1/subscription_items?subscription=sub_1",
              "data":[{"id":"si_1","object":"subscription_item","current_period_end":1794182400,
                       "price":${priceJson("price_sm", "wr_small_month", 500, "month")}}]}}"""

    @Test
    fun `prices are looked up by the four lookup keys, active ones only`() {
        server.enqueue(json("""{"object":"list","url":"/v1/prices","has_more":false,"data":[${priceJson("price_sm", "wr_small_month", 500, "month")}]}"""))

        assertThat(gateway.prices(LookupKeys.ALL)).containsExactly(StripePrice("price_sm", "wr_small_month", 500, "eur", "month", 1, "inclusive"))

        val request = server.takeRequest()
        assertThat(request.method).isEqualTo("GET")
        val path = decoded(request.path!!)
        assertThat(path).startsWith("/v1/prices?").contains("active=true")
        LookupKeys.ALL.forEachIndexed { i, key -> assertThat(path).contains("lookup_keys[$i]=$key") }
        assertThat(request.getHeader("Authorization")).isEqualTo("Bearer sk_test_123")
    }

    @Test
    fun `a customer is named after the domain and tagged with the Google customer id`() {
        server.enqueue(json("""{"id":"cus_9","object":"customer","name":"example.com"}"""))

        assertThat(gateway.createCustomer("C0abc", "example.com")).isEqualTo("cus_9")

        val request = server.takeRequest()
        assertThat(request.path).isEqualTo("/v1/customers")
        assertThat(decoded(request.body.readUtf8())).contains("name=example.com", "metadata[google_customer_id]=C0abc")
    }

    @Test
    fun `a checkout is a Managed Payments subscription for the caller's own customer`() {
        server.enqueue(json("""{"id":"cs_test_1","object":"checkout.session","url":"https://checkout.stripe.com/c/pay/cs_test_1","client_reference_id":"C0abc","customer":"cus_1","subscription":null,"mode":"subscription"}"""))
        val success = "https://app.test/?view=settings&checkout=success&session_id={CHECKOUT_SESSION_ID}"

        val session = gateway.createCheckoutSession(CheckoutRequest("cus_1", "price_sm", "C0abc", success, "https://app.test/?view=settings&checkout=cancelled"))

        assertThat(session).isEqualTo(StripeCheckoutSession("cs_test_1", "https://checkout.stripe.com/c/pay/cs_test_1", "C0abc", "cus_1", null))
        val request = server.takeRequest()
        assertThat(request.method).isEqualTo("POST")
        assertThat(request.path).isEqualTo("/v1/checkout/sessions")
        assertThat(decoded(request.body.readUtf8())).contains(
            "mode=subscription",
            "customer=cus_1",
            "client_reference_id=C0abc",
            "line_items[0][price]=price_sm",
            "line_items[0][quantity]=1",
            "managed_payments[enabled]=true",
            "metadata[google_customer_id]=C0abc",
            "subscription_data[metadata][google_customer_id]=C0abc",
            "success_url=$success",
            "cancel_url=https://app.test/?view=settings&checkout=cancelled",
        )
    }

    @Test
    fun `a checkout session Stripe does not know reads as none`() {
        server.enqueue(json("""{"error":{"type":"invalid_request_error","code":"resource_missing","message":"No such checkout.session: 'cs_x'"}}""", 404))
        assertThat(gateway.checkoutSession("cs_x")).isNull()
        assertThat(server.takeRequest().path).isEqualTo("/v1/checkout/sessions/cs_x")
    }

    @Test
    fun `a subscription is read with its item's price, lookup key and period end`() {
        server.enqueue(json(subscriptionJson()))

        assertThat(gateway.subscription("sub_1")).isEqualTo(
            StripeSubscription("sub_1", "cus_1", "active", "si_1", "price_sm", "wr_small_month", Instant.parse("2026-11-09T00:00:00Z"), false, "C0abc"),
        )
        assertThat(server.takeRequest().path).isEqualTo("/v1/subscriptions/sub_1")
    }

    /** Seen live on 2026-11-02: Stripe's customer portal sets cancel_at and leaves cancel_at_period_end false. */
    @Test
    fun `a subscription the customer portal set to end with its period reads as ending`() {
        server.enqueue(json(subscriptionJson(cancel = false, cancelAt = 1794182400)))

        assertThat(gateway.subscription("sub_1")!!.cancelAtPeriodEnd).isTrue()
    }

    @Test
    fun `a subscription set to end after this period still bills once more, so it does not read as ending`() {
        server.enqueue(json(subscriptionJson(cancel = false, cancelAt = 1794182400 + 30 * 86_400)))

        assertThat(gateway.subscription("sub_1")!!.cancelAtPeriodEnd).isFalse()
    }

    /**
     * A failed renewal: Stripe had already moved current_period_end a whole period on, and nothing
     * was paid for it. Keeping that date would be up to a free year (review, 2026-11-02).
     */
    @Test
    fun `a subscription Stripe ended over a failed or disputed payment ended when Stripe says, not at the unpaid period's end`() {
        val endedAt = 1794182400L - 300 * 86_400
        for (reason in listOf("payment_failed", "payment_disputed")) {
            server.enqueue(json(subscriptionJson("canceled", endedAt = endedAt, canceledAt = endedAt, reason = reason)))
            assertThat(gateway.subscription("sub_1").currentPeriodEnd).describedAs(reason).isEqualTo(Instant.ofEpochSecond(endedAt))
        }
    }

    @Test
    fun `a subscription cancelled on request keeps the period end Stripe holds`() {
        val endedAt = 1794182400L - 10 * 86_400
        server.enqueue(json(subscriptionJson("canceled", endedAt = endedAt, canceledAt = endedAt, reason = "cancellation_requested")))
        assertThat(gateway.subscription("sub_1").currentPeriodEnd).isEqualTo(Instant.parse("2026-11-09T00:00:00Z"))
    }

    @Test
    fun `cancelling now is a DELETE of the subscription, with no prorating or final invoice asked for`() {
        server.enqueue(json(subscriptionJson("canceled", endedAt = 1794182300, canceledAt = 1794182300, reason = "cancellation_requested")))
        gateway.cancelNow("sub_1")
        val request = server.takeRequest()
        assertThat(request.method).isEqualTo("DELETE")
        assertThat(request.path).isEqualTo("/v1/subscriptions/sub_1")
        assertThat(request.body.readUtf8()).isEmpty()
    }

    @Test
    fun `live subscriptions are asked for at Stripe's page maximum, so a customer's tenth is not missed`() {
        server.enqueue(json("""{"object":"list","url":"/v1/subscriptions","has_more":false,"data":[]}"""))
        gateway.liveSubscriptions("cus_1")
        assertThat(decoded(server.takeRequest().path!!)).contains("limit=100")
    }

    @Test
    fun `live subscriptions are listed for the customer across all statuses and filtered to live ones`() {
        val canceled = subscriptionJson("canceled").replace("sub_1", "sub_old")
        server.enqueue(json("""{"object":"list","url":"/v1/subscriptions","has_more":false,"data":[${subscriptionJson("active")},$canceled]}"""))

        assertThat(gateway.liveSubscriptions("cus_1").map { it.id }).containsExactly("sub_1")

        val request = server.takeRequest()
        assertThat(request.method).isEqualTo("GET")
        assertThat(decoded(request.path!!)).startsWith("/v1/subscriptions?").contains("customer=cus_1", "status=all")
    }

    @Test
    fun `the open checkout session is the customer's newest open one, with its price's lookup key, or none`() {
        server.enqueue(
            json(
                """{"object":"list","url":"/v1/checkout/sessions","has_more":false,"data":[{"id":"cs_1","object":"checkout.session",
                   "url":"https://checkout.stripe.com/c/pay/cs_1","client_reference_id":"C0abc","customer":"cus_1","subscription":null,
                   "line_items":{"object":"list","has_more":false,"url":"/v1/checkout/sessions/cs_1/line_items",
                     "data":[{"id":"li_1","object":"item","quantity":1,"price":${priceJson("price_sy", "wr_small_year", 5000, "year")}}]}}]}""",
            ),
        )
        server.enqueue(json("""{"object":"list","url":"/v1/checkout/sessions","has_more":false,"data":[]}"""))

        assertThat(gateway.openCheckoutSession("cus_1")).isEqualTo(
            StripeCheckoutSession("cs_1", "https://checkout.stripe.com/c/pay/cs_1", "C0abc", "cus_1", null, "wr_small_year"),
        )
        assertThat(gateway.openCheckoutSession("cus_2")).isNull()

        val request = server.takeRequest()
        assertThat(request.method).isEqualTo("GET")
        assertThat(decoded(request.path!!)).startsWith("/v1/checkout/sessions?")
            .contains("customer=cus_1", "status=open", "limit=1", "expand[0]=data.line_items")
    }

    @Test
    fun `an open session is expired by id`() {
        server.enqueue(json("""{"id":"cs_1","object":"checkout.session","status":"expired","url":null}"""))
        gateway.expireCheckoutSession("cs_1")
        val request = server.takeRequest()
        assertThat(request.method).isEqualTo("POST")
        assertThat(request.path).isEqualTo("/v1/checkout/sessions/cs_1/expire")
    }

    @Test
    fun `cancelling sets cancel_at_period_end and nothing else`() {
        server.enqueue(json(subscriptionJson(cancel = true)))
        gateway.cancelAtPeriodEnd("sub_1")
        val request = server.takeRequest()
        assertThat(request.path).isEqualTo("/v1/subscriptions/sub_1")
        assertThat(decoded(request.body.readUtf8())).isEqualTo("cancel_at_period_end=true")
    }

    @Test
    fun `a tier change switches the item's price with no proration`() {
        server.enqueue(json("""{"id":"si_1","object":"subscription_item","price":${priceJson("price_bm", "wr_business_month", 1500, "month")}}"""))
        gateway.switchPrice("si_1", "price_bm")
        val request = server.takeRequest()
        assertThat(request.path).isEqualTo("/v1/subscription_items/si_1")
        assertThat(decoded(request.body.readUtf8())).contains("price=price_bm", "proration_behavior=none")
    }

    @Test
    fun `the portal session is for the customer and returns to Settings`() {
        server.enqueue(json("""{"id":"bps_1","object":"billing_portal.session","url":"https://billing.stripe.com/p/session/test_1"}"""))
        assertThat(gateway.portalSession("cus_1", "https://app.test/?view=settings")).isEqualTo("https://billing.stripe.com/p/session/test_1")
        val request = server.takeRequest()
        assertThat(request.path).isEqualTo("/v1/billing_portal/sessions")
        assertThat(decoded(request.body.readUtf8())).contains("customer=cus_1", "return_url=https://app.test/?view=settings")
    }

    @Test
    fun `by default a failed call is retried once, not more`() {
        val retrying = StripeSdkGateway("sk_test_123", server.url("/").toString().trimEnd('/'))
        repeat(3) {
            server.enqueue(json("""{"error":{"type":"api_error","message":"down"}}""", 500).setHeader("Stripe-Should-Retry", "true"))
        }

        assertThatThrownBy { retrying.subscription("sub_1") }.isInstanceOf(StripeException::class.java)

        assertThat(server.requestCount).isEqualTo(2)
    }

    @Test
    fun `a Stripe that stops answering fails the call at the read timeout instead of holding the thread`() {
        val impatient = StripeSdkGateway("sk_test_123", server.url("/").toString().trimEnd('/'), maxNetworkRetries = 0, readTimeoutMs = 200)
        server.enqueue(json(subscriptionJson()).setHeadersDelay(3, TimeUnit.SECONDS))

        val started = System.nanoTime()
        assertThatThrownBy { impatient.subscription("sub_1") }.isInstanceOf(StripeException::class.java)
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2))
    }

    @Test
    fun `the production timeouts are short enough for a webhook transaction and the scan thread`() {
        assertThat(StripeSdkGateway.CONNECT_TIMEOUT_MS).isEqualTo(5_000)
        assertThat(StripeSdkGateway.READ_TIMEOUT_MS).isEqualTo(15_000)
        assertThat(StripeSdkGateway.MAX_NETWORK_RETRIES).isEqualTo(1)
    }
}
