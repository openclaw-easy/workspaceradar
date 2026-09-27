package com.licencereclaim.config

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

/**
 * "Today" for anything compared with a calendar date an admin typed, such as a renewal date
 * (audit B23). It was UTC's day, which between midnight and 02:00 in Central Europe is still
 * yesterday. The product sells to EU admins, so the default zone is Europe/Berlin
 * (`licencereclaim.business-zone` overrides it). Google's own report dates stay in UTC; this
 * is only for dates people choose.
 */
@Component
class BusinessCalendar(
    @Value("\${licencereclaim.business-zone:Europe/Berlin}") val zone: ZoneId = ZoneId.of("Europe/Berlin"),
    private val clock: Clock = Clock.systemUTC(),
) {
    fun today(): LocalDate = LocalDate.now(clock.withZone(zone))
}
