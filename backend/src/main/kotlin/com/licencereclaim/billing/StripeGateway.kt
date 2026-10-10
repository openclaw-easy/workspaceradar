package com.licencereclaim.billing

/**
 * Every Stripe call this app makes (spec §8). One interface so tests use [FakeStripeGateway] and
 * one class, [StripeSdkGateway], holds all of the SDK. Implementations throw on any failure.
 */
interface StripeGateway {
    fun prices(lookupKeys: List<String>): List<StripePrice>
    fun createCustomer(googleCustomerId: String, primaryDomain: String): String
    fun createCheckoutSession(request: CheckoutRequest): StripeCheckoutSession

    /** Null when Stripe has no such session. */
    fun checkoutSession(sessionId: String): StripeCheckoutSession?
    fun subscription(subscriptionId: String): StripeSubscription
    fun cancelAtPeriodEnd(subscriptionId: String)

    /** Switches the item's price with `proration_behavior=none` (spec §3). */
    fun switchPrice(subscriptionItemId: String, priceId: String)

    /** A customer portal session's URL (spec §4.6), with Stripe's default portal configuration. */
    fun portalSession(stripeCustomerId: String, returnUrl: String): String

    companion object {
        /** The metadata key, on the customer, checkout session and subscription, that names the domain. */
        const val METADATA_KEY = "google_customer_id"

        /** No STRIPE_SECRET_KEY: billing is dark and nothing may reach Stripe. */
        val UNCONFIGURED: StripeGateway = UnconfiguredStripeGateway
    }
}

private object UnconfiguredStripeGateway : StripeGateway {
    private fun no(): Nothing = throw IllegalStateException("Stripe is not configured (STRIPE_SECRET_KEY is empty)")
    override fun prices(lookupKeys: List<String>): List<StripePrice> = no()
    override fun createCustomer(googleCustomerId: String, primaryDomain: String): String = no()
    override fun createCheckoutSession(request: CheckoutRequest): StripeCheckoutSession = no()
    override fun checkoutSession(sessionId: String): StripeCheckoutSession? = no()
    override fun subscription(subscriptionId: String): StripeSubscription = no()
    override fun cancelAtPeriodEnd(subscriptionId: String): Unit = no()
    override fun switchPrice(subscriptionItemId: String, priceId: String): Unit = no()
    override fun portalSession(stripeCustomerId: String, returnUrl: String): String = no()
}
