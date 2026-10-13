package com.licencereclaim.billing

import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Stripe as the billing code sees it, in memory (spec §8: "tests use a fake"). Every call is
 * recorded so a test can assert what was asked of Stripe, and [failing] makes every call throw,
 * the way an outage would.
 */
class FakeStripeGateway : StripeGateway {
    val prices = mutableMapOf<String, StripePrice>()
    val subscriptions = mutableMapOf<String, StripeSubscription>()
    val sessions = mutableMapOf<String, StripeCheckoutSession>()
    val customersCreated = mutableListOf<Pair<String, String>>()
    val checkoutRequests = mutableListOf<CheckoutRequest>()
    val cancelled = mutableListOf<String>()
    val priceSwitches = mutableListOf<Pair<String, String>>()
    val portalRequests = mutableListOf<String>()
    val subscriptionFetches = mutableListOf<String>()
    val expiredSessions = mutableListOf<String>()
    @Volatile var failing = false
    private var seq = 0

    init { reset() }

    fun reset() {
        listOf(prices, subscriptions, sessions).forEach { it.clear() }
        listOf(customersCreated, checkoutRequests, cancelled, priceSwitches, portalRequests, subscriptionFetches, expiredSessions).forEach { it.clear() }
        DEFAULT_PRICES.forEach { prices[it.lookupKey] = it }
        failing = false
    }

    private fun up() { if (failing) throw IllegalStateException("fake Stripe is unavailable") }

    override fun prices(lookupKeys: List<String>): List<StripePrice> { up(); return lookupKeys.mapNotNull(prices::get) }

    override fun createCustomer(googleCustomerId: String, primaryDomain: String): String {
        up(); customersCreated += googleCustomerId to primaryDomain; return "cus_fake_${++seq}"
    }

    override fun createCheckoutSession(request: CheckoutRequest): StripeCheckoutSession {
        up(); checkoutRequests += request
        val id = "cs_test_fake_${++seq}"
        val lookupKey = prices.values.single { it.id == request.priceId }.lookupKey
        return StripeCheckoutSession(id, "https://checkout.stripe.test/$id", request.googleCustomerId, request.customerId, null, lookupKey)
            .also { sessions[id] = it }
    }

    override fun checkoutSession(sessionId: String): StripeCheckoutSession? { up(); return sessions[sessionId] }

    override fun subscription(subscriptionId: String): StripeSubscription {
        up(); subscriptionFetches += subscriptionId
        return subscriptions[subscriptionId] ?: throw NoSuchElementException("no subscription $subscriptionId")
    }

    override fun liveSubscriptions(customerId: String): List<StripeSubscription> {
        up(); return subscriptions.values.filter { it.customerId == customerId && it.status in EntitlementRules.LIVE_STATUSES }.reversed()
    }

    override fun openCheckoutSession(customerId: String): StripeCheckoutSession? {
        up(); return sessions.values.lastOrNull { it.customerId == customerId && it.subscriptionId == null && it.id !in expiredSessions }
    }

    override fun expireCheckoutSession(sessionId: String) {
        up(); expiredSessions += sessionId
    }

    override fun cancelAtPeriodEnd(subscriptionId: String) {
        up(); cancelled += subscriptionId
        subscriptions[subscriptionId] = subscriptions.getValue(subscriptionId).copy(cancelAtPeriodEnd = true)
    }

    override fun switchPrice(subscriptionItemId: String, priceId: String) {
        up(); priceSwitches += subscriptionItemId to priceId
        val price = prices.values.single { it.id == priceId }
        subscriptions.replaceAll { _, s -> if (s.itemId == subscriptionItemId) s.copy(priceId = price.id, priceLookupKey = price.lookupKey) else s }
    }

    override fun portalSession(stripeCustomerId: String, returnUrl: String): String {
        up(); portalRequests += stripeCustomerId; return "https://billing.stripe.test/p/$stripeCustomerId"
    }

    /** A subscription as Stripe holds it once a checkout has completed. */
    fun putSubscription(
        customerId: String,
        googleCustomerId: String?,
        status: String = "active",
        lookupKey: String = "wr_small_month",
        // Whole seconds, as Stripe sends them (see BillingTestBase.subscribe).
        periodEnd: Instant = Instant.now().plus(Duration.ofDays(20)).truncatedTo(ChronoUnit.SECONDS),
        cancelAtPeriodEnd: Boolean = false,
    ): StripeSubscription {
        val n = ++seq
        val price = prices.getValue(lookupKey)
        return StripeSubscription("sub_fake_$n", customerId, status, "si_fake_$n", price.id, lookupKey, periodEnd, cancelAtPeriodEnd, googleCustomerId)
            .also { subscriptions[it.id] = it }
    }

    /** Stripe's state of an existing subscription changes (a later event will be about this). */
    fun setSubscription(subscription: StripeSubscription) { subscriptions[subscription.id] = subscription }

    fun completeCheckout(sessionId: String, subscription: StripeSubscription) {
        sessions[sessionId] = sessions.getValue(sessionId).copy(subscriptionId = subscription.id)
        subscriptions[subscription.id] = subscription
    }

    companion object {
        val DEFAULT_PRICES = listOf(
            StripePrice("price_small_month", "wr_small_month", 500, "eur", "month", 1, "inclusive"),
            StripePrice("price_small_year", "wr_small_year", 5000, "eur", "year", 1, "inclusive"),
            StripePrice("price_business_month", "wr_business_month", 1500, "eur", "month", 1, "inclusive"),
            StripePrice("price_business_year", "wr_business_year", 15000, "eur", "year", 1, "inclusive"),
        )
    }
}
