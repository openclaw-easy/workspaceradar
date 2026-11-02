package com.licencereclaim.billing

import com.stripe.exception.StripeException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * The four prices, resolved by lookup key (spec §3, §6). While billing is dark, Stripe is not asked
 * at all.
 *
 * When billing is needed, they are resolved at startup. A configuration Stripe *answered* and that
 * is wrong (a key missing, another currency or interval, an amount that isn't the published one,
 * VAT not included) fails startup, naming the key, as ContactProperties.requireComplete does for the
 * contact form. A call that failed does not stop the app, whatever the reason: it is logged, the app
 * starts, and the prices are resolved on first use, asking Stripe again at most once per
 * [RETRY_AFTER] so a Stripe outage can't slow every page. The two are told apart by whether the call
 * returned, never by Stripe's exception classes.
 *
 * That includes a key Stripe refuses (401, 403): the rest of the app keeps serving and paying
 * domains keep their plan, but nobody can check out until it is fixed, so anything Stripe answered
 * with a status is logged at ERROR with that status. Only no answer at all is a warning.
 */
@Component
class PriceCatalog(props: BillingProperties, private val gateway: StripeGateway) {

    private val log = LoggerFactory.getLogger(PriceCatalog::class.java)

    internal var clock: Clock = Clock.systemUTC()

    @Volatile private var byKey: Map<String, StripePrice>? = if (props.needsStripe) null else emptyMap()
    private var lastAttempt: Instant? = null

    init {
        if (props.needsStripe) resolve()
    }

    /** In [LookupKeys.ALL] order; empty while billing is dark or Stripe hasn't answered yet. */
    val all: List<StripePrice> get() = loaded()?.let { prices -> LookupKeys.ALL.mapNotNull(prices::get) } ?: emptyList()

    fun price(lookupKey: String): StripePrice = loaded()?.get(lookupKey) ?: error("no Stripe price is loaded for $lookupKey")

    private fun loaded(): Map<String, StripePrice>? = byKey ?: resolve()

    @Synchronized
    private fun resolve(): Map<String, StripePrice>? {
        byKey?.let { return it }
        val now = clock.instant()
        if (lastAttempt?.let { now.isBefore(it.plus(RETRY_AFTER)) } == true) return null
        lastAttempt = now
        val fetched = try {
            gateway.prices(LookupKeys.ALL)
        } catch (e: Exception) {
            val status = (e as? StripeException)?.statusCode
            if (status != null) {
                log.error("Stripe answered {} ({}) to the request for the billing prices; nobody can check out until this is fixed", status, e.javaClass.simpleName)
            } else {
                log.warn("could not reach Stripe for the billing prices; retrying on first use: {}", e.javaClass.name)
            }
            return null
        }
        return verified(fetched).also { byKey = it }
    }

    private fun verified(fetched: List<StripePrice>): Map<String, StripePrice> {
        val found = fetched.filter { it.lookupKey in LookupKeys.ALL }.associateBy { it.lookupKey }
        val missing = LookupKeys.ALL - found.keys
        require(missing.isEmpty()) { "billing needs an active Stripe price for each lookup key; missing: $missing" }
        found.values.forEach { price ->
            val key = price.lookupKey
            require(price.currency.equals("eur", ignoreCase = true)) { "Stripe price $key is in ${price.currency}; billing charges EUR only" }
            val interval = LookupKeys.intervalOf(key)!!.name.lowercase()
            require(price.interval == interval && price.intervalCount == 1L) {
                "Stripe price $key bills every ${price.intervalCount} ${price.interval}, not every 1 $interval"
            }
            val expected = EXPECTED_MINOR_UNITS.getValue(key)
            require(price.unitAmountMinor == expected) {
                "Stripe price $key is ${price.unitAmountMinor} EUR minor units; the published price is $expected"
            }
            require(price.taxBehavior == "inclusive") {
                "Stripe price $key has tax_behavior ${price.taxBehavior}; the published prices are inclusive of VAT"
            }
        }
        return found
    }

    companion object {
        /** How long an unanswered Stripe is left alone before the prices are asked for again. */
        val RETRY_AFTER: Duration = Duration.ofMinutes(1)

        /** The published prices, in EUR minor units (terms §4, spec §3). */
        val EXPECTED_MINOR_UNITS: Map<String, Long> = mapOf(
            "wr_small_month" to 500L,
            "wr_small_year" to 5000L,
            "wr_business_month" to 1500L,
            "wr_business_year" to 15000L,
        )
    }
}
