package com.licencereclaim.contact

import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.ArrayDeque

/**
 * Caps contact messages per client address per hour and in total per day. In memory: the app
 * runs as one task, and a restart forgetting the counts only ever lets a few more through.
 * Client addresses are kept no longer than the hour they count for.
 */
@Component
class ContactRateLimiter(private val props: ContactProperties) {

    internal var clock: Clock = Clock.systemUTC()

    private val perAddress = HashMap<String, ArrayDeque<Instant>>()
    private val all = ArrayDeque<Instant>()

    /** True, and counted, if a message from [address] may be sent now. */
    @Synchronized
    fun tryAcquire(address: String): Boolean {
        val now = clock.instant()
        prune(all, now.minus(DAY))
        perAddress.values.forEach { prune(it, now.minus(HOUR)) }
        perAddress.values.removeIf { it.isEmpty() }

        val mine = perAddress.getOrPut(address) { ArrayDeque() }
        if (mine.size >= props.perAddressPerHour || all.size >= props.perDay) {
            if (mine.isEmpty()) perAddress.remove(address)
            return false
        }
        mine.addLast(now)
        all.addLast(now)
        return true
    }

    private fun prune(times: ArrayDeque<Instant>, before: Instant) {
        while (times.isNotEmpty() && times.first().isBefore(before)) times.removeFirst()
    }

    private companion object {
        val HOUR: Duration = Duration.ofHours(1)
        val DAY: Duration = Duration.ofDays(1)
    }
}
