package com.licencereclaim.tokenlog

import com.licencereclaim.google.TokenEvent
import com.licencereclaim.google.TokenLogEvents
import com.licencereclaim.persistence.TokenAppRow

/** Token log spec §2.1-§2.2: the per-app rows of one read, and the events that named no app. */
data class TokenAggregate(val apps: List<TokenAppRow>, val unattributed: Int)

/**
 * Token log spec (2026-11-21) §2.1-§2.2: one read's events, per app. Pure: no clock, no I/O, no Spring.
 *
 * An app is its client ID, else its lower-cased name (ruling 808); its name shown is the latest event's. People are the read's
 * per-call ordinals, counted distinct and never kept (ruling 809); a removal has no people count (ruling 810). Rows are ordered by
 * requesters, then granters, then the latest date, then the name, so the cap of 200 (ruling 815) drops the least telling.
 */
object TokenLogAggregator {
    fun aggregate(events: List<TokenEvent>): TokenAggregate {
        var unattributed = 0
        val byKey = LinkedHashMap<String, MutableList<TokenEvent>>()
        events.distinctBy { it.key }.forEach { e ->
            val key = e.clientId?.let { "id:$it" } ?: e.appName?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { "name:$it" }
            if (key == null) unattributed++ else byKey.getOrPut(key) { mutableListOf() } += e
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
