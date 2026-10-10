package com.licencereclaim.billing

import java.time.Duration
import java.time.Instant

/**
 * Who is paid, and when a free domain's next scan is (spec §2, §4.2). Pure: [now] is passed in.
 * When in doubt it errs towards the customer: `past_due` stays paid while Stripe retries the card,
 * and a canceled subscription stays paid until the period already paid for ends.
 */
object EntitlementRules {
    val PAID_STATUSES: Set<String> = setOf("active", "trialing", "past_due")

    /** A subscription that may still charge: anything not finally ended. */
    val LIVE_STATUSES: Set<String> = PAID_STATUSES + setOf("unpaid", "incomplete", "paused")

    val FREE_SCAN_PERIOD: Duration = Duration.ofDays(30)

    fun isPaid(active: Boolean, complimentary: Boolean, account: BillingAccount?, now: Instant): Boolean {
        if (!active || complimentary) return true
        val status = account?.status ?: return false
        if (status in PAID_STATUSES) return true
        return status == "canceled" && account.currentPeriodEnd?.isAfter(now) == true
    }

    /** Null when a free scan is available now. */
    fun nextFreeScanAt(lastCompletedManualScanStart: Instant?, now: Instant): Instant? =
        lastCompletedManualScanStart?.plus(FREE_SCAN_PERIOD)?.takeIf { it.isAfter(now) }
}
