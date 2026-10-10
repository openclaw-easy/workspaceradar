package com.licencereclaim.billing

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * The Stripe gateway: the SDK one when a key is set, [StripeGateway.UNCONFIGURED] otherwise. When
 * billing is needed (on, or previewed) an incomplete configuration fails startup here, and
 * [PriceCatalog] then checks the four lookup keys (spec §6).
 */
@Configuration
class BillingConfig {
    @Bean
    fun stripeGateway(props: BillingProperties): StripeGateway {
        if (props.needsStripe) props.requireComplete()
        return if (props.stripeConfigured) StripeSdkGateway(props.stripeSecretKey, props.stripeApiBase) else StripeGateway.UNCONFIGURED
    }
}
