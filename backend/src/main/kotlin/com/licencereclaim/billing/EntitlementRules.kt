package com.licencereclaim.billing

import java.time.Duration
import java.time.Instant

/**
 * Who is paid, and when a free domain's next scan is (spec §2, §4.2). Pure: [now] is passed in.
 * When in doubt it errs towards the customer: `past_due` stays paid while Stripe retries the card,
 * and a canceled subscription stays paid until the period already paid for ends. Stripe keeps a
 * period end on a canceled subscription whether or not that period was paid, so the unpaid ones are
 * given their real end before they are stored (StripeSdkGateway, BillingService.store).
 */
object EntitlementRules {
    val PAID_STATUSES: Set<String> = setOf("active", "trialing", "past_due")

    /** A subscription that may still charge: anything not finally ended. */
    val LIVE_STATUSES: Set<String> = PAID_STATUSES + setOf("unpaid", "incomplete", "paused")

    /** Stripe holds an open invoice for these; left live, it may still collect it. */
    val OVERDUE_STATUSES: Set<String> = setOf("past_due", "unpaid")

    /** Live, but the current period has not been paid for: one of these ending leaves nothing paid to run on. */
    val PERIOD_UNPAID_STATUSES: Set<String> = OVERDUE_STATUSES + setOf("incomplete", "paused")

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
