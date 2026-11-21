package com.licencereclaim.tokenlog

import com.licencereclaim.google.TokenLogEvents
import com.licencereclaim.google.TokenLogRead
import com.licencereclaim.google.TokenNameRead
import com.licencereclaim.persistence.TokenLogScanRecord

/** Token log spec §3: what Security's section shows for one scan. OFF: the gate is off; WAITING: the scan is not finished. */
enum class TokenLogState { READ, PARTIAL, REFUSED, UNREAD, OFF, WAITING }

/**
 * Token log spec (2026-11-21) §3: the one reading of a stored token read. Pure: no clock, no I/O, no Spring. A part's state comes
 * from its own name (ruling 824); only a name read in full lets its part say "nobody".
 */
object TokenLogView {
    /**
     * The scan's state. A finished scan with no token row (it ran before the gate was on, or the stage could not record) is UNREAD:
     * nothing was read, and nothing is claimed. Not fetched with a `REFUSED:` reason is REFUSED, else UNREAD; fetched with every
     * name read in full is READ, else PARTIAL.
     */
    fun state(scan: TokenLogScanRecord?, finished: Boolean, enabled: Boolean): TokenLogState = when {
        !enabled -> TokenLogState.OFF
        !finished -> TokenLogState.WAITING
        scan == null -> TokenLogState.UNREAD
        !scan.fetched -> if (scan.unavailableReason?.startsWith("${TokenLogRead.REFUSED}:") == true) TokenLogState.REFUSED else TokenLogState.UNREAD
        scan.read.containsAll(TokenLogEvents.NAMES) -> TokenLogState.READ
        else -> TokenLogState.PARTIAL
    }

    /** One name's state on a fetched scan; a name in none of the sets was never asked, so UNREAD. */
    fun nameState(scan: TokenLogScanRecord?, name: String): TokenNameRead = when {
        scan == null || !scan.fetched -> TokenNameRead.UNREAD
        name in scan.read -> TokenNameRead.READ
        name in scan.partial -> TokenNameRead.PARTIAL
        name in scan.notReadable -> TokenNameRead.NOT_READABLE
        else -> TokenNameRead.UNREAD
    }

    /** Google's status and reason code for a refused read, "403 forbidden" from `REFUSED:HTTP_403:forbidden`; null otherwise. */
    fun refusedReason(scan: TokenLogScanRecord?): String? {
        if (scan == null || scan.fetched) return null
        val code = scan.unavailableReason?.takeIf { it.startsWith("${TokenLogRead.REFUSED}:") }?.removePrefix("${TokenLogRead.REFUSED}:") ?: return null
        val status = code.substringBefore(':').removePrefix("HTTP_")
        val reason = code.substringAfter(':', "").takeIf { it.isNotBlank() }
        return listOfNotNull(status.takeIf { it.isNotBlank() }, reason).joinToString(" ").ifBlank { null }
    }
}
