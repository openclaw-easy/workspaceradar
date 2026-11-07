package com.licencereclaim.billing

import com.licencereclaim.persistence.Tenant
import java.util.UUID

/*
 * How the rest of the app reaches billing. Each has a no-op default, so the scan, monitoring and
 * disconnect classes keep their existing constructions (and tests) unchanged; Spring injects
 * BillingService, which implements all three.
 */

/** The one question every gate asks (spec §4.2). */
fun interface Entitlement {
    fun isPaid(tenant: Tenant): Boolean

    /**
     * Paid for by a live Stripe subscription of its own: not billing off, not complimentary. The one
     * question behind switching the weekly briefing on at the first paid subscription.
     */
    fun paidBySubscription(tenant: Tenant): Boolean = false

    companion object {
        /** Billing absent: everyone is paid, today's behaviour. */
        val EVERYONE = Entitlement { true }
    }
}

/** Told when a scan finished with results, so a paid domain's tier can follow its size (spec §3). */
fun interface ScanBillingListener {
    fun scanFinished(tenantId: UUID)

    companion object {
        val NONE = ScanBillingListener { }
    }
}

/** Told after a domain was disconnected, so its subscription ends with the period paid (spec §4.7). */
fun interface DisconnectBilling {
    fun tenantDisconnected(googleCustomerId: String)

    companion object {
        val NONE = DisconnectBilling { }
    }
}
