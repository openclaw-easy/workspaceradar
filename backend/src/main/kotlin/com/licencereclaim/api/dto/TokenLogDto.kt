package com.licencereclaim.api.dto

import com.licencereclaim.google.TokenNameRead
import com.licencereclaim.tokenlog.TokenLogState
import java.time.LocalDate

/**
 * Token log spec §5: `GET /api/v1/scans/{jobId}/token-log`, what Security's "App requests and recent access changes" shows. No
 * field can carry a person: rows are per app, counts and days (ruling 809). [windowStart], [windowEnd]: the first and last day
 * the read covers (the last is the scan's), in the tenant's zone (ruling 833). [requestsRead], [grantsRead], [revokesRead]: each part's own name state (ruling 824), null unless READ or
 * PARTIAL. [requested]: apps with a request, the most asked-for first; [changed]: apps with access given or removed, the most
 * recent first. [moreApps]: apps past the 200 kept; [unattributed]: events that named no app (ruling 821), and per part
 * [unattributedRequests] and [unattributedChanges] (grants and removals, each only when its name was read): above zero, the part
 * never says "nobody" (ruling 830). [refusedReason]:
 * Google's status and reason code, never its message.
 */
data class TokenLogDto(
    val state: TokenLogState,
    val windowStart: LocalDate? = null,
    val windowEnd: LocalDate? = null,
    val requestsRead: TokenNameRead? = null,
    val grantsRead: TokenNameRead? = null,
    val revokesRead: TokenNameRead? = null,
    val requested: List<TokenRequestDto> = emptyList(),
    val changed: List<TokenChangeDto> = emptyList(),
    val moreApps: Int = 0,
    val unattributed: Int = 0,
    val unattributedRequests: Int = 0,
    val unattributedChanges: Int = 0,
    val refusedReason: String? = null,
)

/**
 * One app people asked for (spec §2.2). [people]: distinct people who asked; [requests]: how many requests; [lastOn]: the last day.
 * [peopleAtLeast]: some requests named nobody, so [people] is a floor (ruling 831).
 */
data class TokenRequestDto(
    val name: String?, val clientId: String?, val people: Int, val requests: Int, val lastOn: LocalDate, val peopleAtLeast: Boolean = false,
)

/**
 * One app whose access was given or removed (spec §2.2). [people]: distinct people who gave access, with [grants] events and
 * [lastGivenOn], [peopleAtLeast] when some grants named nobody (ruling 831); [removals] and [lastRemovedOn]: access removed, with
 * no people count (ruling 810).
 */
data class TokenChangeDto(
    val name: String?,
    val clientId: String?,
    val people: Int,
    val grants: Int,
    val lastGivenOn: LocalDate?,
    val removals: Int,
    val lastRemovedOn: LocalDate?,
    val peopleAtLeast: Boolean = false,
)
