package com.licencereclaim.billing

import org.springframework.stereotype.Component

/**
 * The four prices, resolved by lookup key once at startup (spec §3, §6). When billing is needed and
 * a key does not resolve, or resolves to anything but a EUR price on its own interval, startup
 * fails, as ContactProperties.requireComplete does for the contact form. While billing is dark,
 * Stripe is not asked at all.
 */
@Component
class PriceCatalog(props: BillingProperties, gateway: StripeGateway) {

    private val byKey: Map<String, StripePrice> = if (props.needsStripe) load(gateway) else emptyMap()

    /** In [LookupKeys.ALL] order; empty while billing is dark. */
    val all: List<StripePrice> get() = LookupKeys.ALL.mapNotNull(byKey::get)

    fun price(lookupKey: String): StripePrice = byKey[lookupKey] ?: error("no Stripe price is loaded for $lookupKey")

    private fun load(gateway: StripeGateway): Map<String, StripePrice> {
        val found = gateway.prices(LookupKeys.ALL).filter { it.lookupKey in LookupKeys.ALL }.associateBy { it.lookupKey }
        val missing = LookupKeys.ALL - found.keys
        require(missing.isEmpty()) { "billing needs an active Stripe price for each lookup key; missing: $missing" }
        found.values.forEach { price ->
            require(price.currency.equals("eur", ignoreCase = true)) {
                "Stripe price ${price.lookupKey} is in ${price.currency}; billing charges EUR only"
            }
            val interval = LookupKeys.intervalOf(price.lookupKey)!!.name.lowercase()
            require(price.interval == interval) { "Stripe price ${price.lookupKey} bills per ${price.interval}, not per $interval" }
        }
        return found
    }
}
