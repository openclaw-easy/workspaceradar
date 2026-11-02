package com.licencereclaim.billing

import com.stripe.StripeClient
import com.stripe.exception.InvalidRequestException
import com.stripe.model.Price
import com.stripe.model.Subscription
import com.stripe.model.checkout.Session
import com.stripe.param.CustomerCreateParams
import com.stripe.param.PriceListParams
import com.stripe.param.SubscriptionItemUpdateParams
import com.stripe.param.SubscriptionListParams
import com.stripe.param.SubscriptionUpdateParams
import com.stripe.param.checkout.SessionCreateParams
import com.stripe.param.checkout.SessionListParams
import java.time.Instant
import com.stripe.param.billingportal.SessionCreateParams as PortalSessionCreateParams

/**
 * [StripeGateway] on Stripe's official Java SDK. The only class that calls Stripe. [apiBase] is
 * Stripe's API host in production and a local server in [StripeSdkGatewayTest]. Timeouts and
 * retries are this class's defaults (see the companion); BillingConfig passes none.
 *
 * Managed Payments (spec §1, §4.4) is sent as an extra parameter, `managed_payments[enabled]=true`:
 * the SDK's typed builder may not carry it, and the wire form is what Stripe documents.
 */
class StripeSdkGateway(
    secretKey: String,
    apiBase: String,
    maxNetworkRetries: Int = MAX_NETWORK_RETRIES,
    connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
    readTimeoutMs: Int = READ_TIMEOUT_MS,
) : StripeGateway {

    private val client: StripeClient = StripeClient.builder()
        .setApiKey(secretKey)
        .setApiBase(apiBase)
        .setMaxNetworkRetries(maxNetworkRetries)
        .setConnectTimeout(connectTimeoutMs)
        .setReadTimeout(readTimeoutMs)
        .build()

    companion object {
        /*
         * Well under the SDK's defaults (30 s connect, 80 s read): the webhook's fetch runs inside a
         * database transaction and the tier sync on the scan thread, so a slow Stripe must fail fast.
         * One retry covers a dropped connection; Stripe's idempotency keys make it safe for POSTs.
         */
        const val CONNECT_TIMEOUT_MS = 5_000
        const val READ_TIMEOUT_MS = 15_000
        const val MAX_NETWORK_RETRIES = 1
    }

    override fun prices(lookupKeys: List<String>): List<StripePrice> =
        client.v1().prices().list(
            PriceListParams.builder().addAllLookupKey(lookupKeys).setActive(true).setLimit(lookupKeys.size.toLong()).build(),
        ).data.map { it.toStripePrice() }

    override fun createCustomer(googleCustomerId: String, primaryDomain: String): String =
        client.v1().customers().create(
            CustomerCreateParams.builder()
                .setName(primaryDomain)
                .putMetadata(StripeGateway.METADATA_KEY, googleCustomerId)
                .build(),
        ).id

    override fun createCheckoutSession(request: CheckoutRequest): StripeCheckoutSession =
        client.v1().checkout().sessions().create(
            SessionCreateParams.builder()
                .setMode(SessionCreateParams.Mode.SUBSCRIPTION)
                .setCustomer(request.customerId)
                .setClientReferenceId(request.googleCustomerId)
                .addLineItem(SessionCreateParams.LineItem.builder().setPrice(request.priceId).setQuantity(1L).build())
                .setSuccessUrl(request.successUrl)
                .setCancelUrl(request.cancelUrl)
                .putMetadata(StripeGateway.METADATA_KEY, request.googleCustomerId)
                .setSubscriptionData(
                    SessionCreateParams.SubscriptionData.builder()
                        .putMetadata(StripeGateway.METADATA_KEY, request.googleCustomerId)
                        .build(),
                )
                .putExtraParam("managed_payments", mapOf("enabled" to true))
                .build(),
        ).toStripeCheckoutSession()

    override fun checkoutSession(sessionId: String): StripeCheckoutSession? =
        try {
            client.v1().checkout().sessions().retrieve(sessionId).toStripeCheckoutSession()
        } catch (e: InvalidRequestException) {
            if (e.statusCode == 404) null else throw e
        }

    override fun subscription(subscriptionId: String): StripeSubscription =
        client.v1().subscriptions().retrieve(subscriptionId).toStripeSubscription()

    override fun liveSubscriptions(customerId: String): List<StripeSubscription> =
        client.v1().subscriptions().list(
            SubscriptionListParams.builder().setCustomer(customerId).setStatus(SubscriptionListParams.Status.ALL).setLimit(100L).build(),
        ).data.filter { it.status in EntitlementRules.LIVE_STATUSES }.map { it.toStripeSubscription() }

    /** Line items are not on a listed session unless expanded; the price inside carries the lookup key. */
    override fun openCheckoutSession(customerId: String): StripeCheckoutSession? =
        client.v1().checkout().sessions().list(
            SessionListParams.builder()
                .setCustomer(customerId)
                .setStatus(SessionListParams.Status.OPEN)
                .setLimit(1L)
                .addExpand("data.line_items")
                .build(),
        ).data.firstOrNull()?.let { session ->
            session.toStripeCheckoutSession().copy(priceLookupKey = session.lineItems?.data?.singleOrNull()?.price?.lookupKey)
        }

    override fun expireCheckoutSession(sessionId: String) {
        client.v1().checkout().sessions().expire(sessionId)
    }

    override fun cancelAtPeriodEnd(subscriptionId: String) {
        client.v1().subscriptions().update(subscriptionId, SubscriptionUpdateParams.builder().setCancelAtPeriodEnd(true).build())
    }

    override fun cancelNow(subscriptionId: String) {
        client.v1().subscriptions().cancel(subscriptionId)
    }

    override fun switchPrice(subscriptionItemId: String, priceId: String) {
        client.v1().subscriptionItems().update(
            subscriptionItemId,
            SubscriptionItemUpdateParams.builder()
                .setPrice(priceId)
                .setProrationBehavior(SubscriptionItemUpdateParams.ProrationBehavior.NONE)
                .build(),
        )
    }

    override fun portalSession(stripeCustomerId: String, returnUrl: String): String =
        client.v1().billingPortal().sessions().create(
            PortalSessionCreateParams.builder().setCustomer(stripeCustomerId).setReturnUrl(returnUrl).build(),
        ).url
}

private fun Price.toStripePrice() = StripePrice(
    id = id,
    lookupKey = lookupKey ?: "",
    unitAmountMinor = unitAmount ?: 0L,
    currency = currency,
    interval = recurring?.interval ?: "",
    intervalCount = recurring?.intervalCount ?: 0L,
    taxBehavior = taxBehavior,
)

/**
 * Stripe's reasons for ending a subscription over money. A failed renewal already moved the item's
 * current_period_end a whole period on, and nothing was paid for that period.
 * https://docs.stripe.com/api/subscriptions/object?query=cancellation_details
 */
private val UNPAID_END_REASONS = setOf("payment_failed", "payment_disputed")

private fun Subscription.toStripeSubscription(): StripeSubscription {
    val item = items?.data?.singleOrNull()
    val endedUnpaid = status == "canceled" && cancellationDetails?.reason in UNPAID_END_REASONS
    return StripeSubscription(
        id = id,
        customerId = customer,
        status = status,
        itemId = item?.id,
        priceId = item?.price?.id,
        priceLookupKey = item?.price?.lookupKey,
        currentPeriodEnd = ((if (endedUnpaid) endedAt ?: canceledAt else null) ?: item?.currentPeriodEnd)?.let(Instant::ofEpochSecond),
        // Stripe's customer portal ends a subscription by setting cancel_at to the period end and leaves
        // cancel_at_period_end false (live, 2026-11-02). A later cancel_at still bills once more: not ending.
        cancelAtPeriodEnd = cancelAtPeriodEnd == true ||
            cancelAt?.let { at -> item?.currentPeriodEnd?.let { end -> at <= end } } == true,
        googleCustomerId = metadata?.get(StripeGateway.METADATA_KEY),
    )
}

private fun Session.toStripeCheckoutSession() =
    StripeCheckoutSession(id = id, url = url, clientReferenceId = clientReferenceId, customerId = customer, subscriptionId = subscription)
