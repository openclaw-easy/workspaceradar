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
    /** Seats the admin says they pay for (from their invoice); null when not declared. */
    val committedSeats: Int? = null,
    /** False for an add-on SKU: the commitments PUT refuses it, so Settings offers no seat count (ruling 184, amended). */
    val seatsDeclarable: Boolean = true,
    /** Ruling 228: an Archived User SKU offered for pricing only, listed under its own heading. */
    val archivedUserOption: Boolean = false,
    /** Ruling 274: false for a SKU listed only for its declared price or an open add-on finding; Settings shows "—" for its seats. */
    val seenOnLatestScan: Boolean = true,
    val notSeen: com.licencereclaim.scan.NotSeenReason? = null,
    /** Ruling 292: the add-on product's name, for "Google's list of {product name} licences could not be read." */
    val productName: String? = null,
)

/** `PUT /api/v1/tenant/commitments/{skuId}`: how many seats of a SKU the invoice says are paid for. */
data class CommitmentRequestDto(val seats: Int)

/**
 * `GET /api/v1/tenant/unassigned-seats`: licences paid for but assigned to no one
 * (savings/UnassignedSeatsCalculator.kt). [monthlyValue] is null whenever no money can honestly be
 * claimed: nothing priced, nothing unassigned, or a Flexible plan (Google bills per user there).
 */
data class UnassignedSeatsDto(
    val realisation: com.licencereclaim.savings.UnassignedRealisation,
    val renewalDate: java.time.LocalDate?,
    val unassignedSeats: Int,
    val monthlyValue: MoneyDto?,
    val unpricedSkuCount: Int,
    val byProvenance: Map<com.licencereclaim.pricing.PriceProvenance, MoneyDto>,
    val lines: List<UnassignedLineDto>,
)

data class UnassignedLineDto(
    val skuId: String,
    val skuName: String,
    val committed: Int,
    val assigned: Int,
    val unassigned: Int,
    val monthlyValue: MoneyDto?,
    val provenance: com.licencereclaim.pricing.PriceProvenance,
    val moreAssignedThanDeclared: Boolean,
)
