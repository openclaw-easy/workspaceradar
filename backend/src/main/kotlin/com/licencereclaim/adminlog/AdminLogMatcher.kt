package com.licencereclaim.adminlog

import com.licencereclaim.google.AdminLogEvent
import com.licencereclaim.google.AdminLogEvents
import java.time.Instant
import java.util.UUID

/** A `RENAME_USER` in the window: [from] became [to] at [at] (spec §1.5; which is which is checked live). */
data class Rename(val from: String, val to: String, val at: Instant)

/**
 * Spec 2026-11-19 (admin log) §1.4, ruling 206: an address, lower-cased, against the tenant's seats (the current roster and
 * every account Radar still keeps), through the rename chain. Exactly one seat is a match; two seats (a deleted account and a
 * new one under its address) or none is unknown, never guessed. Pure.
 */
class AdminLogMatcher(seatEmails: Map<UUID, String>, private val renames: List<Rename>) {
    private val seatsByEmail: Map<String, List<UUID>> = seatEmails.entries.groupBy({ it.value.trim().lowercase() }, { it.key })

    /** Where [address], as logged at [at], lives now: each rename at or after [at] of the address it then had. */
    fun current(address: String, at: Instant): String {
        var a = address.trim().lowercase()
        var t = at
        repeat(MAX_HOPS) {
            val next = renames.filter { it.from == a && !it.at.isBefore(t) }.minByOrNull { it.at } ?: return a
            a = next.to
            t = next.at
        }
        return a
    }

    fun seatOf(address: String?, at: Instant): UUID? {
        val a = address?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        return seatsByEmail[current(a, at)]?.singleOrNull()
    }

    companion object {
        const val MAX_HOPS = 10

        fun renamesOf(events: List<AdminLogEvent>): List<Rename> =
            events.filter { it.name == AdminLogEvents.RENAME_USER }.mapNotNull { e ->
                val from = e.userEmail
                val to = e.renamedTo
                if (from != null && to != null && from != to) Rename(from, to, e.at) else null
            }
    }
}
