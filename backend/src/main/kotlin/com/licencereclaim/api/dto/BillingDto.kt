package com.licencereclaim.api.dto

import com.licencereclaim.billing.BillingInterval
import com.licencereclaim.billing.BillingStatus
import com.licencereclaim.billing.LookupKeys
import com.licencereclaim.billing.Tier
import com.licencereclaim.money.Currency
import java.time.Instant
import java.time.LocalDate

/** One of the four prices, as the Plan section shows it. Always EUR (PriceCatalog refuses others). */
data class BillingPriceDto(val lookupKey: String, val tier: Tier, val interval: BillingInterval, val amount: MoneyDto)

/**
 * `GET /api/v1/billing` (spec §4.4). Every subscription field is the Stripe object's state as last
 * fetched (`billing_account`), so what the app shows is traceable to Stripe (the billing Rule 9).
 */
data class BillingDto(
    /** Billing applies to this domain now; false while dark. */
    val enabled: Boolean,
    val paid: Boolean,
    val complimentary: Boolean,
    /** The tier the latest finished scan puts the domain in. */
    val tier: Tier?,
    val licensedUsers: Int?,
    /** The tier the subscription bills now. */
    val subscribedTier: Tier?,
    /** Stripe's subscription status, verbatim. */
    val status: String?,
    val interval: BillingInterval?,
    val currentPeriodEnd: Instant?,
    val cancelAtPeriodEnd: Boolean,
    val nextFreeScanAt: Instant?,
    /** Only while the 30 days' notice runs: the day charges start. */
    val chargesFrom: LocalDate?,
    val prices: List<BillingPriceDto>,
)

fun BillingStatus.toDto() = BillingDto(
    enabled = active,
    paid = paid,
    complimentary = complimentary,
    tier = tier,
    licensedUsers = licensedUsers,
    subscribedTier = LookupKeys.tierOf(account?.priceLookupKey),
    status = account?.status,
    interval = LookupKeys.intervalOf(account?.priceLookupKey),
    currentPeriodEnd = account?.currentPeriodEnd,
    cancelAtPeriodEnd = account?.cancelAtPeriodEnd ?: false,
    nextFreeScanAt = nextFreeScanAt,
    chargesFrom = chargesFrom,
    prices = prices.map {
        BillingPriceDto(it.lookupKey, LookupKeys.tierOf(it.lookupKey)!!, LookupKeys.intervalOf(it.lookupKey)!!, MoneyDto(it.unitAmountMinor, Currency.EUR))
    },
)

/** `POST /api/v1/billing/checkout`. */
data class CheckoutRequestDto(val interval: BillingInterval)

/** Where the browser goes next: Stripe Checkout or the customer portal. */
data class RedirectDto(val url: String)

/** A refusal billing explains: [com.licencereclaim.billing.BillingReasons]. */
data class BillingReasonDto(val reason: String)

/** 402 from `POST /api/v1/scans` (spec §4.3): when the next free scan is, and the scan to show meanwhile. */
data class FreeScanUsedDto(val reason: String, val nextFreeScanAt: Instant, val latestJobId: java.util.UUID?)
