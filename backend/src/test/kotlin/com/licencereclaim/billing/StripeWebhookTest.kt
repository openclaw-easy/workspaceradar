package com.licencereclaim.billing

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.licencereclaim.analytics.FunnelEvent
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.post
import java.time.Duration
import java.time.Instant
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class StripeWebhookTest : BillingTestBase() {

    private val secret = "whsec_test_secret"

    /** Stripe's scheme: HMAC-SHA256 of "<t>.<payload>" with the endpoint secret, as `t=…,v1=…`. */
    private fun signature(payload: String, at: Instant = Instant.now(), key: String = secret): String {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key.toByteArray(), "HmacSHA256")) }
        val hex = mac.doFinal("${at.epochSecond}.$payload".toByteArray()).joinToString("") { "%02x".format(it) }
        return "t=${at.epochSecond},v1=$hex"
    }

    private fun event(id: String, type: String, objectJson: String) =
        """{"id":"$id","object":"event","type":"$type","data":{"object":$objectJson}}"""

    private fun subscriptionEvent(id: String, type: String, subscriptionId: String, snapshotStatus: String = "incomplete") =
        event(id, type, """{"id":"$subscriptionId","object":"subscription","status":"$snapshotStatus"}""")

    private fun deliver(payload: String, signatureHeader: String? = signature(payload)): ResultActionsDsl =
        mockMvc.post("/stripe/webhook") {
            contentType = MediaType.APPLICATION_JSON
            content = payload
            signatureHeader?.let { header("Stripe-Signature", it) }
        }

    private fun recordedEvents(): Int = jdbc.sql("select count(*) from stripe_event").query(Int::class.java).single()

    @Test
    fun `a subscription event stores what Stripe says now, not the event's snapshot`() {
        val (tenant, _) = tenantWithScan("hook", licensedUsers = 3)
        accounts.createIfAbsent(tenant.googleCustomerId, "cus_hook", Instant.now().minusSeconds(60))
        val sub = stripe.putSubscription("cus_hook", tenant.googleCustomerId, status = "active")

        deliver(subscriptionEvent("evt_1", "customer.subscription.updated", sub.id, snapshotStatus = "incomplete"))
            .andExpect { status { isOk() } }

        assertThat(accounts.find(tenant.googleCustomerId)!!.status).isEqualTo("active")
        assertThat(analytics.events.map { it.event }).containsExactly(FunnelEvent.SUBSCRIPTION_STARTED)
    }

    @Test
    fun `checkout completed stores the subscription it created, even before any account row`() {
        val sub = stripe.putSubscription("cus_new", googleCustomerId = null, status = "active")
        val session = """{"id":"cs_test_9","object":"checkout.session","client_reference_id":"C-fresh","customer":"cus_new","subscription":"${sub.id}"}"""

        deliver(event("evt_2", "checkout.session.completed", session)).andExpect { status { isOk() } }

        val stored = accounts.find("C-fresh")!!
        assertThat(stored.stripeSubscriptionId).isEqualTo(sub.id)
        assertThat(stored.stripeCustomerId).isEqualTo("cus_new")
    }

    @Test
    fun `a bad, missing or stale signature is a 400 and nothing is recorded`() {
        val payload = subscriptionEvent("evt_bad", "customer.subscription.updated", "sub_x")
        deliver(payload, signature(payload, key = "whsec_wrong")).andExpect { status { isBadRequest() } }
        deliver(payload, null).andExpect { status { isBadRequest() } }
        deliver(payload, signature(payload, at = Instant.now().minus(Duration.ofMinutes(6)))).andExpect { status { isBadRequest() } }
        // A header nobody could have signed (Stripe's parser throws on the timestamp) is a bad
        // signature too, not a 500 that Stripe would retry and that would page the operator.
        deliver(payload, "t=abc,v1=00").andExpect { status { isBadRequest() } }
        deliver(payload, "t=,v1=00").andExpect { status { isBadRequest() } }
        assertThat(recordedEvents()).isZero()
        assertThat(stripe.subscriptionFetches).isEmpty()
    }

    @Test
    fun `a redelivered event is answered 200 and not processed twice`() {
        val sub = stripe.putSubscription("cus_dup", "C-dup", status = "active")
        val payload = subscriptionEvent("evt_dup", "customer.subscription.created", sub.id)
        deliver(payload).andExpect { status { isOk() } }
        deliver(payload).andExpect { status { isOk() } }
        assertThat(stripe.subscriptionFetches).containsExactly(sub.id)
        assertThat(recordedEvents()).isEqualTo(1)
    }

    @Test
    fun `Stripe down is a 500 with nothing recorded, so Stripe's retry is processed`() {
        val sub = stripe.putSubscription("cus_down", "C-down", status = "active")
        val payload = subscriptionEvent("evt_down", "customer.subscription.created", sub.id)

        stripe.failing = true
        deliver(payload).andExpect { status { isInternalServerError() } }
        assertThat(recordedEvents()).isZero()

        stripe.failing = false
        deliver(payload).andExpect { status { isOk() } }
        assertThat(accounts.find("C-down")!!.status).isEqualTo("active")
    }

    @Test
    fun `an old subscription's late news never replaces the domain's newer live one`() {
        val (tenant, _) = tenantWithScan("twosubs", licensedUsers = 3)
        val old = stripe.putSubscription("cus_C-twosubs", tenant.googleCustomerId, status = "canceled")
        val current = subscribe(tenant.googleCustomerId) // live, stored

        deliver(subscriptionEvent("evt_late", "customer.subscription.deleted", old.id)).andExpect { status { isOk() } }

        val stored = accounts.find(tenant.googleCustomerId)!!
        assertThat(stored.stripeSubscriptionId).isEqualTo(current.id)
        assertThat(stored.status).isEqualTo("active")
    }

    @Test
    fun `when the stored one of two live subscriptions ends, the survivor is stored and the domain stays paid`() {
        val (tenant, _) = tenantWithScan("survivor", licensedUsers = 3)
        val stored = subscribe(tenant.googleCustomerId)
        val survivor = stripe.putSubscription("cus_C-survivor", tenant.googleCustomerId)
        stripe.setSubscription(stored.copy(status = "canceled", currentPeriodEnd = Instant.now().minusSeconds(60)))

        deliver(subscriptionEvent("evt_stored_end", "customer.subscription.deleted", stored.id)).andExpect { status { isOk() } }

        val row = accounts.find(tenant.googleCustomerId)!!
        assertThat(row.stripeSubscriptionId).isEqualTo(survivor.id)
        assertThat(row.status).isEqualTo("active")
        assertThat(billing.isPaid(tenants.find(tenant.id)!!)).isTrue()
        assertThat(analytics.events.map { it.event }).doesNotContain(FunnelEvent.SUBSCRIPTION_ENDED)
    }

    @Test
    fun `if Stripe can't say whether another subscription survives, the end is not stored and Stripe's retry decides`() {
        val (tenant, _) = tenantWithScan("survivordown", licensedUsers = 3)
        val stored = subscribe(tenant.googleCustomerId)
        val survivor = stripe.putSubscription("cus_C-survivordown", tenant.googleCustomerId)
        stripe.setSubscription(stored.copy(status = "canceled", currentPeriodEnd = Instant.now().minusSeconds(60)))
        val failingOnList = java.util.concurrent.atomic.AtomicBoolean(true)
        stripe.failLiveSubscriptions = { failingOnList.get() }
        val payload = subscriptionEvent("evt_stored_down", "customer.subscription.deleted", stored.id)

        deliver(payload).andExpect { status { isInternalServerError() } }
        assertThat(accounts.find(tenant.googleCustomerId)!!.status).isEqualTo("active")

        failingOnList.set(false)
        deliver(payload).andExpect { status { isOk() } }
        assertThat(accounts.find(tenant.googleCustomerId)!!.stripeSubscriptionId).isEqualTo(survivor.id)
    }

    @Test
    fun `a survivor that isn't paying doesn't replace an ended one still paid to its period's end`() {
        val (tenant, _) = tenantWithScan("noreplace", licensedUsers = 3)
        val stored = subscribe(tenant.googleCustomerId)
        stripe.putSubscription("cus_C-noreplace", tenant.googleCustomerId, status = "incomplete")
        stripe.setSubscription(stored.copy(status = "canceled"))

        deliver(subscriptionEvent("evt_noreplace", "customer.subscription.deleted", stored.id)).andExpect { status { isOk() } }

        val row = accounts.find(tenant.googleCustomerId)!!
        assertThat(row.stripeSubscriptionId).isEqualTo(stored.id)
        assertThat(row.status).isEqualTo("canceled")
        assertThat(billing.isPaid(tenants.find(tenant.id)!!)).isTrue()
    }

    @Test
    fun `a new incomplete subscription's news never turns a paying domain free`() {
        val (tenant, _) = tenantWithScan("keepspaying", licensedUsers = 3)
        val paying = subscribe(tenant.googleCustomerId)
        val incomplete = stripe.putSubscription("cus_C-keepspaying", tenant.googleCustomerId, status = "incomplete")

        deliver(subscriptionEvent("evt_second", "customer.subscription.created", incomplete.id)).andExpect { status { isOk() } }

        assertThat(accounts.find(tenant.googleCustomerId)!!.stripeSubscriptionId).isEqualTo(paying.id)
        assertThat(billing.isPaid(tenants.find(tenant.id)!!)).isTrue()
    }

    @Test
    fun `a subscription that ends is counted as ended, once`() {
        val (tenant, _) = tenantWithScan("ending", licensedUsers = 3)
        val sub = subscribe(tenant.googleCustomerId)
        stripe.setSubscription(sub.copy(status = "canceled"))

        deliver(subscriptionEvent("evt_end", "customer.subscription.deleted", sub.id)).andExpect { status { isOk() } }
        deliver(subscriptionEvent("evt_end2", "customer.subscription.updated", sub.id)).andExpect { status { isOk() } }

        assertThat(analytics.events.map { it.event to it.reason }).containsExactly(FunnelEvent.SUBSCRIPTION_ENDED to "small_month")
    }

    @Test
    fun `an event type we don't act on is recorded and answered 200`() {
        deliver(event("evt_other", "invoice.paid", """{"id":"in_1","object":"invoice"}""")).andExpect { status { isOk() } }
        assertThat(recordedEvents()).isEqualTo(1)
        assertThat(stripe.subscriptionFetches).isEmpty()
    }

    @Test
    fun `a signed body that is not an event is a 400`() {
        deliver("""{"hello":"world"}""").andExpect { status { isBadRequest() } }
    }

    @Test
    fun `a failure is logged with the cause's class and message, never the body or the secret`() {
        val sub = stripe.putSubscription("cus_logged", "C-logged", status = "active")
        val payload = subscriptionEvent("evt_logged", "customer.subscription.created", sub.id)
        stripe.failing = true

        val logged = captureLogs { deliver(payload).andExpect { status { isInternalServerError() } } }

        val error = logged.single { it.level == Level.ERROR }.formattedMessage
        assertThat(error).contains("java.lang.IllegalStateException", "fake Stripe is unavailable")
        assertThat(logged.joinToString("\n") { it.formattedMessage }).doesNotContain("evt_logged", secret)
    }

    @Test
    fun `a signed body that is not a usable event is warned about, naming its type when it has one`() {
        val logged = captureLogs {
            deliver("""{"type":"customer.subscription.updated","data":{}}""").andExpect { status { isBadRequest() } }
            deliver("not json at all").andExpect { status { isBadRequest() } }
        }

        val warnings = logged.filter { it.level == Level.WARN }.map { it.formattedMessage }
        assertThat(warnings).hasSize(2)
        assertThat(warnings[0]).contains("customer.subscription.updated")
        assertThat(warnings[1]).contains("unreadable")
    }

    private fun captureLogs(block: () -> Unit): List<ILoggingEvent> {
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        val loggers = listOf(StripeWebhookController::class.java, StripeWebhookHandler::class.java)
            .map { LoggerFactory.getLogger(it) as Logger }
        loggers.forEach { it.addAppender(appender) }
        try {
            block()
        } finally {
            loggers.forEach { it.detachAppender(appender) }
        }
        return appender.list.toList()
    }
}
