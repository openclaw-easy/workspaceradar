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
class AdminLogMatcher(
    seatEmails: Map<UUID, String>,
    renames: List<Rename>,
    /**
     * Admin-log poll spec (2026-11-21), ruling 860 as narrowed by ruling 882: addresses never matched, as logged or where the
     * rename chain leads. The daily read passes each address a rename, deletion or undeletion in its window touched.
     */
    unsafe: Set<String> = emptySet(),
) {
    private val unsafe: Set<String> = unsafe.map(::normal).toSet()

    private val seatsByEmail: Map<String, List<UUID>> = seatEmails.entries.groupBy({ normal(it.value) }, { it.key })

    /** Lower-cased here, whoever built them, so the walk compares like with like. */
    private val renames: List<Rename> = renames.map { Rename(normal(it.from), normal(it.to), it.at) }.filter { it.from != it.to }

    /** Where [address], as logged at [at], lives now: each rename at or after [at] of the address it then had. */
    fun current(address: String, at: Instant): String {
        var a = normal(address)
        var t = at
        repeat(MAX_HOPS) {
            val next = renames.filter { it.from == a && !it.at.isBefore(t) }.minByOrNull { it.at } ?: return a
            a = next.to
            t = next.at
        }
        return a
    }

    fun seatOf(address: String?, at: Instant): UUID? {
        val a = address?.let(::normal)?.takeIf { it.isNotEmpty() } ?: return null
        if (a in unsafe) return null
        val now = current(a, at)
        if (now in unsafe) return null
        return seatsByEmail[now]?.singleOrNull()
    }

    companion object {
        const val MAX_HOPS = 10

        fun normal(address: String) = address.trim().lowercase()

        fun renamesOf(events: List<AdminLogEvent>): List<Rename> =
            events.filter { it.name == AdminLogEvents.RENAME_USER }.mapNotNull { e ->
                val from = e.userEmail?.let(::normal)?.takeIf { it.isNotEmpty() }
                val to = e.renamedTo?.let(::normal)?.takeIf { it.isNotEmpty() }
                if (from != null && to != null && from != to) Rename(from, to, e.at) else null
            }
    }
}
