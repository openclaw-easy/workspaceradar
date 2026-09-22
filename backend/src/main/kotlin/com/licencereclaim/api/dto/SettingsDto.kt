package com.licencereclaim.api.dto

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
