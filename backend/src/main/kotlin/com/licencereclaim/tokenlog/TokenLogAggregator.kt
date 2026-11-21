package com.licencereclaim.tokenlog

import com.licencereclaim.google.TokenEvent
import com.licencereclaim.google.TokenLogEvents
import com.licencereclaim.persistence.TokenAppRow

/** Token log spec §2.1-§2.2: the per-app rows of one read, and per event name the events that named no app (ruling 830). */
data class TokenAggregate(val apps: List<TokenAppRow>, val unattributedByName: Map<String, Int>) {
    val unattributed: Int get() = unattributedByName.values.sum()
}

/**
 * Token log spec (2026-11-21) §2.1-§2.2: one read's events, per app. Pure: no clock, no I/O, no Spring.
 *
 * An app is its client ID, else its lower-cased name (ruling 808); its name shown is the latest event's. People are the read's
 * per-call ordinals, counted distinct and never kept (ruling 809); a removal has no people count (ruling 810). Rows are ordered by
 * requesters, then granters, then the latest date, then the name, so the cap of 200 (ruling 815) drops the least telling.
 */
object TokenLogAggregator {
    fun aggregate(events: List<TokenEvent>): TokenAggregate {
        val unattributed = LinkedHashMap<String, Int>()
        val byKey = LinkedHashMap<String, MutableList<TokenEvent>>()
        events.distinctBy { it.key }.forEach { e ->
            val key = e.clientId?.let { "id:$it" } ?: e.appName?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { "name:$it" }
            if (key == null) unattributed.merge(e.name, 1, Int::plus) else byKey.getOrPut(key) { mutableListOf() } += e
        }
        val rows = byKey.values.map { group ->
            val requests = group.filter { it.name == TokenLogEvents.REQUEST }
            val grants = group.filter { it.name == TokenLogEvents.AUTHORIZE }
            val revokes = group.filter { it.name == TokenLogEvents.REVOKE }
            TokenAppRow(
                clientId = group.firstNotNullOfOrNull { it.clientId },
                appName = group.filter { !it.appName.isNullOrBlank() }.maxWithOrNull(compareBy<TokenEvent> { it.at }.thenBy { it.key })?.appName?.trim(),
                requests = requests.size,
                requesters = requests.mapNotNull { it.person }.distinct().size,
                lastRequestedAt = requests.maxOfOrNull { it.at },
                grants = grants.size,
                granters = grants.mapNotNull { it.person }.distinct().size,
                lastGrantedAt = grants.maxOfOrNull { it.at },
                revokes = revokes.size,
                lastRevokedAt = revokes.maxOfOrNull { it.at },
                unidentifiedRequests = requests.count { it.person == null },
                unidentifiedGrants = grants.count { it.person == null },
            )
        }
        return TokenAggregate(rows.sortedWith(ORDER), unattributed)
    }

    /** Ruling 815: the most asked-for first, then the most granted, then the latest change, then the name. */
    val ORDER: Comparator<TokenAppRow> = compareByDescending<TokenAppRow> { it.requesters }
        .thenByDescending { it.requests }
        .thenByDescending { it.granters }
        .thenByDescending { it.grants }
        .thenByDescending { it.latestAt }
        .thenBy { it.appName?.lowercase() ?: "￿" }
        .thenBy { it.clientId ?: "" }
}
