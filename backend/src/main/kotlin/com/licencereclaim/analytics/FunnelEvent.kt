package com.licencereclaim.analytics

/**
 * The steps from a visit to a savings number, as the event names Google Analytics shows.
 * Only new connections count: an admin who is already signed in and reconnects, and scheduled
 * rescans, are not part of the funnel.
 */
enum class FunnelEvent(val eventName: String) {
    /** The landing page was served to a signed-out browser. */
    LANDING_VIEW("landing_view"),
    /** Connect was clicked: the redirect to Google's consent screen started. */
    CONNECT_CLICK("connect_click"),
    CONSENT_OK("consent_ok"),
    /** `reason` is the [com.licencereclaim.auth.OAuthController.ConnectError] code. */
    CONSENT_FAILED("consent_failed"),
    /** A domain's first scan finished, so its admin saw a savings number. */
    FIRST_SCAN_OK("first_scan_ok"),
    /** `reason` is the scan's error code, e.g. NO_USAGE_DATA. */
    FIRST_SCAN_FAILED("first_scan_failed"),
    /** An Upgrade click reached Stripe Checkout. `reason` is tier and interval, e.g. `small_month`. */
    CHECKOUT_STARTED("checkout_started"),
    /** A subscription became active. `reason` as above. */
    SUBSCRIPTION_STARTED("subscription_started"),
    /** A paying subscription ended (canceled, unpaid or expired). `reason` as above. */
    SUBSCRIPTION_ENDED("subscription_ended"),
}

/**
 * Records a funnel step. Implementations must never throw and never block the caller: a page or
 * a scan must behave exactly the same whether analytics works, fails or is switched off.
 */
fun interface FunnelAnalytics {
    fun record(event: FunnelEvent, source: TrafficSource?, reason: String?)

    companion object {
        val NONE = FunnelAnalytics { _, _, _ -> }
    }
}
