package com.licencereclaim.billing

import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/*
 * Pure billing vocabulary (docs/superpowers/specs/2026-10-10-billing-design.md §3, §4.1). No Spring,
 * no Stripe SDK, no clock: ArchitectureTest keeps it that way, so the decisions built on it can be
 * tested as plain tables.
 */

/** Two size tiers with the same features (spec §3). */
enum class Tier {
    SMALL,
    BUSINESS,
    ;

    companion object {
        /** Small is up to and including this many licensed users. */
        const val SMALL_MAX_LICENSED_USERS = 25

        /** The server picks the tier; when in doubt, the cheaper one (an empty domain is Small). */
        fun forLicensedUsers(licensedUsers: Int): Tier =
            if (licensedUsers <= SMALL_MAX_LICENSED_USERS) SMALL else BUSINESS
    }
}

enum class BillingInterval { MONTH, YEAR }

/** The four Stripe prices are found by lookup key, never by a price id in config (spec §3). */
object LookupKeys {
    fun of(tier: Tier, interval: BillingInterval): String =
        "wr_${tier.name.lowercase()}_${interval.name.lowercase()}"

    /** `wr_small_month`, `wr_small_year`, `wr_business_month`, `wr_business_year`. */
    val ALL: List<String> = Tier.entries.flatMap { tier -> BillingInterval.entries.map { of(tier, it) } }

    fun tierOf(lookupKey: String?): Tier? =
        Tier.entries.firstOrNull { tier -> BillingInterval.entries.any { of(tier, it) == lookupKey } }

    fun intervalOf(lookupKey: String?): BillingInterval? =
        BillingInterval.entries.firstOrNull { interval -> Tier.entries.any { of(it, interval) == lookupKey } }

    /** The GA4 `reason` of a billing funnel event: tier and interval only, e.g. `small_month`. */
    fun analyticsLabel(lookupKey: String): String = lookupKey.removePrefix("wr_")
}

/** A Stripe price as this app needs it. [currency], [interval] and [taxBehavior] are Stripe's lower-case codes. */
data class StripePrice(
    val id: String,
    val lookupKey: String,
    val unitAmountMinor: Long,
    val currency: String,
    val interval: String,
    val intervalCount: Long,
    val taxBehavior: String?,
)

/**
 * A subscription as fetched from Stripe. One item per subscription (one price). Since Stripe API
 * version 2025-03-31.basil the period end lives on the item, so [currentPeriodEnd] is the item's.
 */
data class StripeSubscription(
    val id: String,
    val customerId: String,
    val status: String,
    val itemId: String?,
    val priceId: String?,
    val priceLookupKey: String?,
    val currentPeriodEnd: Instant?,
    val cancelAtPeriodEnd: Boolean,
    /** From the subscription's metadata, set at checkout. */
    val googleCustomerId: String?,
)

data class StripeCheckoutSession(
    val id: String,
    val url: String?,
    val clientReferenceId: String?,
    val customerId: String?,
    val subscriptionId: String?,
    /** The lookup key of the session's one price; read only when listing open sessions. */
    val priceLookupKey: String? = null,
)

data class CheckoutRequest(
    val customerId: String,
    val priceId: String,
    val googleCustomerId: String,
    val successUrl: String,
    val cancelUrl: String,
)

/** One `billing_account` row (V21): the Stripe objects of one Google customer, as last fetched. */
data class BillingAccount(
    val googleCustomerId: String,
    val stripeCustomerId: String,
    val stripeSubscriptionId: String?,
    /** Stripe's subscription status, verbatim; null before the first subscription. */
    val status: String?,
    val priceLookupKey: String?,
    val currentPeriodEnd: Instant?,
    val cancelAtPeriodEnd: Boolean,
    val stripeSyncedAt: Instant,
    /**
     * The price the current period was billed at. [priceLookupKey] is what Stripe holds now, which
     * BillingService.syncTier switches straight after a scan, so it is the next period's price. Null
     * on a row not stored since V33.
     */
    val periodPriceLookupKey: String? = null,
)

/** Why a free tenant's manual scan is refused, and which scan to show instead. */
data class FreeScanBlock(val nextFreeScanAt: Instant, val latestJobId: UUID?)

/** What `GET /api/v1/billing` reports, before it is shaped into the DTO. */
data class BillingStatus(
    /** Billing applies to this tenant now (switched on and past the charges date, or previewing). */
    val active: Boolean,
    val paid: Boolean,
    val complimentary: Boolean,
    /** The tier the latest finished scan puts the domain in; null before one exists. */
    val tier: Tier?,
    val licensedUsers: Int?,
    val account: BillingAccount?,
    val nextFreeScanAt: Instant?,
    /** Only while the 30 days' notice runs: the day charges start. */
    val chargesFrom: LocalDate?,
    val prices: List<StripePrice>,
)

/** The `reason` a 402 or 409 from billing carries, for the frontend to tell apart. */
object BillingReasons {
    const val PAID_FEATURE = "PAID_FEATURE"
    const val FREE_SCAN_USED = "FREE_SCAN_USED"
    const val ALREADY_PAID = "ALREADY_PAID"
    const val NO_SCAN_YET = "NO_SCAN_YET"

    /** A subscription exists but isn't paid (unpaid, incomplete, paused): fix it in the portal, don't buy again. */
    const val SUBSCRIPTION_NEEDS_ATTENTION = "SUBSCRIPTION_NEEDS_ATTENTION"
}
