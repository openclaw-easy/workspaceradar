package com.licencereclaim.contact

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/**
 * The contact form's caps. The form is the legally required second contact channel, so one
 * sender must not be able to close it for everyone: an IPv6 client is one source per /64 (what a
 * single customer is usually given), and no source may use more than its share of the day.
 */
class ContactRateLimiterTest {

    private var now = Instant.parse("2026-10-10T08:00:00Z")
    private val limiter = ContactRateLimiter(
        ContactProperties(enabled = true, from = "c@app.test", forwardTo = "o@app.test", perAddressPerHour = 5, perDay = 50, perAddressPerDay = 5),
    ).also { it.clock = object : Clock() {
        override fun instant() = now
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: java.time.ZoneId?) = this
    } }

    private fun later(d: Duration) { now = now.plus(d) }

    @Test
    fun `addresses rotated within one IPv6 64 are one source`() {
        repeat(5) { i -> assertThat(limiter.tryAcquire("2001:db8:1:2::${i + 1}")).isTrue() }

        assertThat(limiter.tryAcquire("2001:db8:1:2:ffff:ffff:ffff:ffff")).isFalse()
        assertThat(limiter.tryAcquire("2001:0db8:0001:0002:0:0:0:abcd%eth0")).isFalse()
        // The next /64 is someone else.
        assertThat(limiter.tryAcquire("2001:db8:1:3::1")).isTrue()
    }

    @Test
    fun `IPv4 clients are one source each, and an IPv4-mapped IPv6 address is its IPv4 address`() {
        repeat(5) { assertThat(limiter.tryAcquire("198.51.100.1")).isTrue() }
        assertThat(limiter.tryAcquire("198.51.100.1")).isFalse()
        assertThat(limiter.tryAcquire("::ffff:198.51.100.1")).isFalse()
        assertThat(limiter.tryAcquire("198.51.100.2")).isTrue()
    }

    @Test
    fun `a source waits out its hour, but never takes more than its share of the day`() {
        repeat(5) { assertThat(limiter.tryAcquire("2001:db8::1")).isTrue() }
        later(Duration.ofMinutes(61))

        // Its hourly allowance is back, but the day's share (5 of 50) is used up.
        assertThat(limiter.tryAcquire("2001:db8::1")).isFalse()
        later(Duration.ofHours(23))
        assertThat(limiter.tryAcquire("2001:db8::1")).isTrue()
    }

    @Test
    fun `the day's total cap still holds as a last resort against many sources`() {
        repeat(10) { s -> repeat(5) { assertThat(limiter.tryAcquire("203.0.113.$s")).isTrue() } }

        assertThat(limiter.tryAcquire("203.0.113.200")).isFalse()
        assertThat(limiter.tryAcquire("2001:db8:ffff::1")).isFalse()
    }

    @Test
    fun `memory stays bounded by the day's cap, however many sources are refused`() {
        repeat(10) { s -> repeat(5) { limiter.tryAcquire("203.0.113.$s") } }
        repeat(10_000) { i -> limiter.tryAcquire("2001:db8:${i.toString(16)}::1") }

        assertThat(limiter.trackedSources()).isLessThanOrEqualTo(50)
        later(Duration.ofDays(1).plusSeconds(1))
        limiter.tryAcquire("198.51.100.9")
        assertThat(limiter.trackedSources()).isEqualTo(1)
    }

    @Test
    fun `an address that is not an IP literal is its own source and is never looked up`() {
        assertThat(ContactRateLimiter.sourceOf("unknown")).isEqualTo("unknown")
        assertThat(ContactRateLimiter.sourceOf("zz:not-an-address")).isEqualTo("zz:not-an-address")
        assertThat(ContactRateLimiter.sourceOf("2001:db8:1:2:3:4:5:6")).isEqualTo(ContactRateLimiter.sourceOf("2001:db8:1:2::9"))
    }
}
