package com.licencereclaim.adminlog

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

/**
 * Admin-log poll spec (2026-11-21), ruling 850: `ADMIN_LOG_POLL_ENABLED` (`licencereclaim.admin-log-poll.enabled`, default
 * false). Off, the daily read never runs, the same-day alert is neither offered nor sent, and no answer of the API changes.
 */
@Component
class AdminLogPollProperties(
    @Value("\${licencereclaim.admin-log-poll.enabled:false}") val enabled: Boolean = false,
    /** Ruling 853: at most this many tenants are read per sweep; the rest wait 15 minutes. */
    @Value("\${licencereclaim.admin-log-poll.max-per-sweep:20}") val maxPerSweep: Int = 20,
) {
    init {
        require(maxPerSweep > 0) { "licencereclaim.admin-log-poll.max-per-sweep must be positive" }
    }
}
