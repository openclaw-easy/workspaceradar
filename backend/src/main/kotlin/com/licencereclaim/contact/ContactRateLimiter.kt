package com.licencereclaim.contact

import org.springframework.stereotype.Component
import java.net.InetAddress
import java.net.UnknownHostException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.ArrayDeque

/**
 * Caps contact messages per source per hour and per day, and in total per day. In memory: the app
 * runs as one task, and a restart forgetting the counts only ever lets a few more through.
 *
 * The form is the legally required second contact channel, so one sender must not be able to
 * close it for everyone by using up the total:
 *  - **A source** is an IPv4 address, or an IPv6 /64 ([sourceOf]): a single customer is usually
 *    given a whole /64, and rotating through it must not count as new senders.
 *  - **Each source gets a share** of the day ([ContactProperties.perAddressPerDay]); the total
 *    ([ContactProperties.perDay]) stays as the last-resort guard of the SES quota.
 *
 * Only accepted messages are remembered, so at most [ContactProperties.perDay] sources are held,
 * however many are refused, and none longer than the day it counts for.
 */
@Component
class ContactRateLimiter(private val props: ContactProperties) {

    internal var clock: Clock = Clock.systemUTC()

    private val bySource = HashMap<String, ArrayDeque<Instant>>()
    private val all = ArrayDeque<Instant>()

    /** True, and counted, if a message from [address] may be sent now. */
    @Synchronized
    fun tryAcquire(address: String): Boolean {
        val now = clock.instant()
        val dayAgo = now.minus(DAY)
        prune(all, dayAgo)
        bySource.values.forEach { prune(it, dayAgo) }
        bySource.values.removeIf { it.isEmpty() }

        val source = sourceOf(address)
        val mine = bySource[source]
        val hourAgo = now.minus(HOUR)
        val lastHour = mine?.count { !it.isBefore(hourAgo) } ?: 0
        val today = mine?.size ?: 0
        if (lastHour >= props.perAddressPerHour || today >= props.perAddressPerDay || all.size >= props.perDay) return false

        bySource.getOrPut(source) { ArrayDeque() }.addLast(now)
        all.addLast(now)
        return true
    }

    /** How many sources are remembered, for the memory bound's test. */
    @Synchronized
    internal fun trackedSources(): Int = bySource.size

    private fun prune(times: ArrayDeque<Instant>, before: Instant) {
        while (times.isNotEmpty() && times.first().isBefore(before)) times.removeFirst()
    }

    companion object {
        private val HOUR: Duration = Duration.ofHours(1)
        private val DAY: Duration = Duration.ofDays(1)

        /** Only these characters reach [InetAddress], which then parses a literal and never asks DNS. */
        private val IP_LITERAL = Regex("^[0-9A-Fa-f:.]+$")

        /**
         * The source an address counts against: an IPv6 address's /64 (`2001:db8:1:2::/64`), an
         * IPv4 address as itself (an IPv4-mapped IPv6 address included). Anything that is not an
         * IP literal is its own source.
         */
        fun sourceOf(address: String): String {
            val literal = address.removeSurrounding("[", "]").substringBefore('%')
            if (':' !in literal || !IP_LITERAL.matches(literal)) return address
            val bytes = try {
                InetAddress.getByName(literal).address
            } catch (e: UnknownHostException) {
                return address
            }
            if (bytes.size == 4) return InetAddress.getByAddress(bytes).hostAddress
            val prefix = (0 until 4).joinToString(":") { i ->
                Integer.toHexString(((bytes[2 * i].toInt() and 0xff) shl 8) or (bytes[2 * i + 1].toInt() and 0xff))
            }
            return "$prefix::/64"
        }
    }
}
