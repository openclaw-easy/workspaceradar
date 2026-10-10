package com.licencereclaim.contact

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

/**
 * `contact.*` settings for the public contact form (§ 5 DDG's second contact channel). Off by
 * default: the page still renders, but a message is refused as unavailable rather than dropped,
 * even when the change digest has created an SES client.
 */
@Component
class ContactProperties(
    @Value("\${contact.enabled:false}") val enabled: Boolean,
    /** The verified SES sender, e.g. `contact@<product domain>`. */
    @Value("\${contact.from:}") val from: String,
    /** The operator's mailbox the messages go to. A deploy setting, never in the repo or on a page. */
    @Value("\${contact.forward-to:}") val forwardTo: String,
    /** Messages accepted from one client address per hour. */
    @Value("\${contact.per-address-per-hour:5}") val perAddressPerHour: Int,
    /** Messages accepted from one client address per day: a tenth of [perDay], so closing the
     *  form for everyone takes ten separate networks, not one patient sender. */
    @Value("\${contact.per-address-per-day:5}") val perAddressPerDay: Int,
    /** Messages accepted in total per day, so a flood can't exhaust the SES quota (200/day in the sandbox). */
    @Value("\${contact.per-day:50}") val perDay: Int,
) {
    /** Refuses to run enabled with anything missing, so a misconfigured deploy fails at startup. */
    fun requireComplete() {
        require(from.contains('@')) { "contact.enabled=true requires contact.from" }
        require(forwardTo.contains('@')) { "contact.enabled=true requires contact.forward-to" }
    }
}
