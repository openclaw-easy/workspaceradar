package com.licencereclaim.analytics

import java.security.SecureRandom

/**
 * Pure. The Measurement Protocol body for one funnel event, built from an allow-list: the event
 * name, the [TrafficSource] bucket and a short error code, nothing else. No IP address, user agent,
 * email, tenant, scan or Google id can reach it, because none is ever passed in.
 *
 * Every event gets a fresh random `client_id`, so Google Analytics cannot link two events, two
 * visits or a visit to a person. That is what makes these anonymous statistics that need no consent,
 * unlike the browser GA behind the start page's banner: the price is that these events give
 * counts, not users or sessions.
 */
object Ga4Payload {

    /** The only parameter names an event can carry. */
    val ALLOWED_PARAMS = setOf("source", "reason", "engagement_time_msec")

    private val random = SecureRandom()
    private val REASON = Regex("[A-Za-z_]{1,40}")

    fun build(event: FunnelEvent, source: TrafficSource?, reason: String?, clientId: String = newClientId()): Map<String, Any> {
        val params = linkedMapOf<String, Any>("engagement_time_msec" to 1)
        source?.let { params["source"] = it.code }
        // Error codes are ours (ConnectError, a scan's errorCode); anything else becomes "other".
        reason?.let { params["reason"] = if (REASON.matches(it)) it.lowercase() else "other" }
        check(params.keys.all { it in ALLOWED_PARAMS })
        return mapOf(
            "client_id" to clientId,
            "non_personalized_ads" to true,
            "events" to listOf(mapOf("name" to event.eventName, "params" to params)),
        )
    }

    /** The `<random>.<random>` shape GA4 expects, with no timestamp or anything derived from a visitor. */
    fun newClientId(): String = "${random.nextInt(Int.MAX_VALUE)}.${random.nextInt(Int.MAX_VALUE)}"
}
