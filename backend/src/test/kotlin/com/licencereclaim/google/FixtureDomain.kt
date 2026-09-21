package com.licencereclaim.google

import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.pricing.SkuPrice
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * A synthetic 312-seat domain with a known correct answer.
 *
 * There is no Workspace test domain available, so this fixture is the product's regression
 * suite. Composition, all relative to a snapshot of 2026-09-16 and a 90-day threshold:
 *
 *   Business Standard  (EUR 13.80)  200 seats = 151 active + 40 dormant + 5 suspended + 4 unknown
 *   Business Plus      (EUR 22.00)   80 seats =  70 active + 10 dormant
 *   Enterprise Standard(EUR 25.30)   30 seats =  24 active +  3 dormant + 3 created 10 days ago
 *   Frontline Starter  (no price)     2 seats =              2 dormant
 *
 *   dormant          = 40 + 10 + 3 + 2 + 5 = 60
 *   priced dormant   = 40*1380 + 10*2200 + 3*2530 + 5*1380 = 91_690 minor = EUR 916.90
 *   unpriced dormant = 2 (Frontline has no row in listPrices)
 *   unknown          = 4 (absent from every usage report)
 *   active           = 151 + 70 + 24 + 3 = 248
 */
object FixtureDomain {

    val SNAPSHOT_DATE: LocalDate = LocalDate.of(2026, 9, 16)
    val TODAY: LocalDate = LocalDate.of(2026, 9, 21)
    const val THRESHOLD_DAYS = 90

    const val EXPECTED_REALISABLE_MINOR = 91_690L
    const val EXPECTED_DORMANT_SEATS = 60
    const val EXPECTED_UNPRICED_DORMANT_SEATS = 2
    const val EXPECTED_UNKNOWN_SEATS = 4
    const val EXPECTED_ACTIVE_SEATS = 248
    const val EXPECTED_TOTAL_SEATS = 312

    private const val SKU_STANDARD = "1010020027"
    private const val SKU_PLUS = "1010020020"
    private const val SKU_ENTERPRISE = "1010020025"
    private const val SKU_FRONTLINE = "1010020030"

    val listPrices: List<SkuPrice> = listOf(
        SkuPrice(SKU_STANDARD, Money(1380, Currency.EUR), "fixture", LocalDate.of(2025, 1, 1)),
        SkuPrice(SKU_PLUS, Money(2200, Currency.EUR), "fixture", LocalDate.of(2025, 1, 1)),
        SkuPrice(SKU_ENTERPRISE, Money(2530, Currency.EUR), "fixture", LocalDate.of(2025, 1, 1)),
        // Frontline Starter deliberately has no price, to exercise UNPRICED.
    )

    val sampleDates: List<LocalDate> =
        listOf(SNAPSHOT_DATE, SNAPSHOT_DATE.minusDays(30), SNAPSHOT_DATE.minusDays(60), SNAPSHOT_DATE.minusDays(90))

    private fun at(daysBeforeSnapshot: Long): Instant =
        SNAPSHOT_DATE.minusDays(daysBeforeSnapshot).atStartOfDay(ZoneOffset.UTC).toInstant()

    private class Seat(
        val id: String,
        val sku: String,
        val suspended: Boolean = false,
        val createdDaysAgo: Long = 400,
        /** null = never active within the sampled window */
        val lastActiveDaysAgo: Long? = null,
        /** false = absent from every usage report */
        val inReports: Boolean = true,
    )

    private val seats: List<Seat> = buildList {
        repeat(151) { add(Seat("bs-active-$it", SKU_STANDARD, lastActiveDaysAgo = 2)) }
        repeat(40) { add(Seat("bs-dormant-$it", SKU_STANDARD, lastActiveDaysAgo = 200)) }
        repeat(5) { add(Seat("bs-suspended-$it", SKU_STANDARD, suspended = true)) }
        repeat(4) { add(Seat("bs-unknown-$it", SKU_STANDARD, inReports = false)) }
        repeat(70) { add(Seat("bp-active-$it", SKU_PLUS, lastActiveDaysAgo = 5)) }
        repeat(10) { add(Seat("bp-dormant-$it", SKU_PLUS)) }
        repeat(24) { add(Seat("ent-active-$it", SKU_ENTERPRISE, lastActiveDaysAgo = 1)) }
        repeat(3) { add(Seat("ent-dormant-$it", SKU_ENTERPRISE, lastActiveDaysAgo = 150)) }
        repeat(3) { add(Seat("ent-new-$it", SKU_ENTERPRISE, createdDaysAgo = 10, inReports = false)) }
        repeat(2) { add(Seat("fl-dormant-$it", SKU_FRONTLINE)) }
    }

    val client: FakeGoogleWorkspaceClient by lazy {
        val users = seats.map {
            GoogleUser(
                id = it.id,
                primaryEmail = "${it.id}@fixture.example",
                suspended = it.suspended,
                archived = false,
                orgUnitPath = "/",
                creationTime = at(it.createdDaysAgo),
                lastLoginTime = it.lastActiveDaysAgo?.let { d -> at(d) },
            )
        }
        val licences = seats.map { LicenceAssignment(it.id, "Google-Apps", it.sku, it.sku) }
        val usage = sampleDates.associateWith { date ->
            seats.filter { it.inReports }.map { seat ->
                val active = seat.lastActiveDaysAgo
                    ?.let { SNAPSHOT_DATE.minusDays(it) }
                    ?.takeIf { it == date }
                UsageReportRow(
                    seat.id,
                    mapOf(
                        "accounts:last_login_time" to seat.lastActiveDaysAgo?.let { at(it).toEpochMilli().toString() },
                        "gmail:timestamp_last_interaction" to active?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli()?.toString(),
                    ),
                )
            }
        }
        FakeGoogleWorkspaceClient(users, licences, usage)
    }
}
