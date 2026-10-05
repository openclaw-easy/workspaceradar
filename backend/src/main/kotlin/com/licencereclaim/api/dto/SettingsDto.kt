package com.licencereclaim.api.dto

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty
import com.licencereclaim.money.Currency
import com.licencereclaim.savings.PlanType
import java.time.LocalDate

/** `PUT /api/v1/tenant/plan` request body -- the admin's declared plan, since no Google API
 *  exposes it (spec section 2.3). */
data class PlanUpdateRequestDto(val planType: PlanType, val renewalDate: LocalDate?)

/** `PUT /api/v1/tenant/prices/{skuId}` request body -- a rate the admin told us they actually
 *  pay. Money on the wire is always integer minor units plus an explicit currency, same shape
 *  as [MoneyDto], never a decimal. */
data class PriceOverrideRequestDto(val monthlyPriceMinor: Long, val currency: Currency)

/** `PUT /api/v1/tenant/currency` request body -- the currency the admin's Google invoice is in. */
data class CurrencyUpdateRequestDto @JsonCreator(mode = JsonCreator.Mode.PROPERTIES) constructor(
    @param:JsonProperty("currency") val currency: Currency,
)

/**
 * `GET /api/v1/tenant/prices`: every SKU the domain holds, with the price each is costed at.
 * [TenantSkuPriceDto.declaredPrice] wins over [TenantSkuPriceDto.listPrice] (spec §2.3); both
 * null means the SKU is unpriced, and is shown as such, never as zero.
 */
data class TenantPricesDto(
    val currency: com.licencereclaim.money.Currency,
    val skus: List<TenantSkuPriceDto>,
)

data class TenantSkuPriceDto(
    val skuId: String,
    /** Google's own product name. */
    val skuName: String,
    val seatCount: Int,
    /** Google's published price in the tenant's currency; null when we hold none. */
    val listPrice: MoneyDto?,
    /** The rate the admin declared; null when they haven't. */
    val declaredPrice: MoneyDto?,
)
