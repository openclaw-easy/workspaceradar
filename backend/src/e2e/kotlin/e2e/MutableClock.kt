package e2e

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicReference

/**
 * Registered as the `Clock` bean, so it reaches every component whose constructor takes one (`BusinessCalendar`, the briefing
 * composer, the routine sender, the action executor and others) in place of their `Clock.systemUTC()` default. Runs from the real
 * time until `POST /__e2e/clock` moves it. It moves only what reads a `Clock`: `Instant.now()` in the app and Postgres's
 * `now()`, which stamps a scan's start, stay on the real time.
 */
class MutableClock private constructor(private val zone: ZoneId, private val offset: AtomicReference<Duration>) : Clock() {
    constructor() : this(ZoneOffset.UTC, AtomicReference(Duration.ZERO))

    override fun getZone(): ZoneId = zone
    override fun withZone(zone: ZoneId): Clock = MutableClock(zone, offset)
    override fun instant(): Instant = Instant.now().plus(offset.get())

    fun moveTo(at: Instant) = offset.set(Duration.between(Instant.now(), at))
    fun reset() = offset.set(Duration.ZERO)
}
