package com.licencereclaim.config

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * "Today" for anything compared with a calendar date an admin typed, such as a renewal date
 * (audit B23). It was UTC's day, which between midnight and 02:00 in Central Europe is still
 * yesterday. The product sells to EU admins, so the default zone is Europe/Berlin
 * (`licencereclaim.business-zone` overrides it). Google's own report dates stay in UTC; this
 * is only for dates people choose.
 *
 * Every "today" in the app comes from here (audit 2026-10-10, finding 6), never from
 * `LocalDate.now()`, whose zone is whatever the JVM's default happens to be: [today] for the
 * admin's day, [reportDay] for the day a scan asks Google about.
 */
@Component
class BusinessCalendar(
    @Value("\${licencereclaim.business-zone:Europe/Berlin}") val zone: ZoneId = DEFAULT_ZONE,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun today(): LocalDate = LocalDate.now(clock.withZone(zone))

    /**
     * Today as a UTC date: the date a scan samples usage reports back from and bounds its
     * activity windows with. Google's usage-report days are Pacific-time days, which end later
     * than UTC ones, so a UTC date is never ahead of Google's calendar (a Berlin date would be,
     * between midnight and 02:00); the resolver then walks back to the freshest landed date.
     */
    fun reportDay(): LocalDate = LocalDate.now(clock.withZone(ZoneOffset.UTC))

    companion object {
        val DEFAULT_ZONE: ZoneId = ZoneId.of("Europe/Berlin")
    }
}
