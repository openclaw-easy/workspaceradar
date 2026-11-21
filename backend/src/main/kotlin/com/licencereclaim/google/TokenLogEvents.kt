package com.licencereclaim.google

import java.time.Duration
import java.time.Instant

/**
 * Token log spec (2026-11-21) §2 and §4: the one table of what is read from Google's `token` audit log. Nothing outside [NAMES]
 * is ever requested from that log, and no parameter outside [PARAMETERS] is ever read, kept or recorded. `activity` and `deny`
 * are not read (rulings 802, 803); `scope`, `scope_data` and `requester_email` never reach the evidence.
 */
object TokenLogEvents {
    const val REQUEST = "request"
    const val REVOKE = "revoke"
    const val AUTHORIZE = "authorize"

    /** Ruling 801: one request each, in this order, the smallest and most telling first. */
    val NAMES: List<String> = listOf(REQUEST, REVOKE, AUTHORIZE)

    const val APP_NAME = "app_name"
    const val CLIENT_ID = "client_id"
    const val CLIENT_TYPE = "client_type"
    const val APP_REQUEST_INFO = "app_request_info"
    const val REQUESTER_EMAIL = "requester_email"

    /** Spec §4: what the evidence keeps verbatim (cut to [TokenLogRead.MAX_TEXT]). `requester_email` is read in memory only. */
    val PARAMETERS: Set<String> = setOf(APP_NAME, CLIENT_ID, CLIENT_TYPE, APP_REQUEST_INFO)

    /** Ruling 808: a client ID Radar trusts as a key and stores. */
    val CLIENT_ID_SHAPE = Regex("[A-Za-z0-9._-]{1,200}")

    init {
        require(NAMES.size == 3 && NAMES.toSet().size == 3)
        require("scope" !in PARAMETERS && "scope_data" !in PARAMETERS && REQUESTER_EMAIL !in PARAMETERS)
    }
}

/** Spec §2: the caps and the time budget of one scan's token read. */
object TokenLogRead {
    val BUDGET: Duration = Duration.ofSeconds(60)
    const val MAX_PAGES_PER_NAME = 5
    const val MAX_PAGES = 12
    const val PAGE_SIZE = 1000
    const val WINDOW_DAYS = 30L
    const val MAX_TEXT = 200

    /** Spec §2, ruling 807: only `value`, so no `scope_data` message and no scope list ever arrives. */
    const val FIELDS = "nextPageToken,items(id(time,uniqueQualifier),actor(email,callerType),events(type,name,parameters(name,value)))"

    // Reason codes, the only text kept about a name that was not read.
    const val TIME_BUDGET = "TIME_BUDGET"
    const val PAGE_CAP = "PAGE_CAP"
    const val NAME_PAGE_CAP = "NAME_PAGE_CAP"
    const val PERMISSION_DENIED = "PERMISSION_DENIED"
    const val TRANSIENT_ERROR = "TRANSIENT_ERROR"
    const val UNREADABLE_RESPONSE = "UNREADABLE_RESPONSE"
    const val REFUSED = "REFUSED"
    const val NOT_SUPPORTED = "NOT_SUPPORTED"
}

/** Spec §3: how much of one name was read. Only READ lets an absence be said. */
enum class TokenNameRead { READ, PARTIAL, UNREAD, NOT_READABLE }

/**
 * One token-log event, as the stage sees it. [person] is a per-call ordinal (`p1`, …), never an address (ruling 809). [clientId]
 * is set only when it has [TokenLogEvents.CLIENT_ID_SHAPE]; [appName] trimmed and cut to [TokenLogRead.MAX_TEXT].
 */
data class TokenEvent(
    val key: String,
    val name: String,
    val at: Instant,
    val clientId: String?,
    val appName: String?,
    val person: String?,
)

/**
 * Spec §2: the whole read. [refused]: `HTTP_{status}[:{reason}]` when the first name's first page was refused (ruling 806);
 * then every name is UNREAD and [events] is empty.
 */
data class TokenLogListing(
    val events: List<TokenEvent>,
    val readByName: Map<String, TokenNameRead>,
    val reasonByName: Map<String, String>,
    val refused: String?,
    val pagesByName: Map<String, Int> = emptyMap(),
) {
    fun names(read: TokenNameRead): Set<String> = readByName.filterValues { it == read }.keys

    override fun toString(): String = "TokenLogListing(events=${events.size}, read=$readByName, reasons=$reasonByName, refused=$refused)"

    companion object {
        fun unavailable(reason: String) = TokenLogListing(
            emptyList(), TokenLogEvents.NAMES.associateWith { TokenNameRead.UNREAD }, TokenLogEvents.NAMES.associateWith { reason }, null,
        )
    }
}
