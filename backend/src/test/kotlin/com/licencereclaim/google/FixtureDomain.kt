package com.licencereclaim.google

import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.pricing.SkuPrice
import com.licencereclaim.scan.ReclamationCalculator
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * A synthetic 316-seat domain with a known correct answer.
 *
 * There is no Workspace test domain available, so this fixture is the product's regression
 * suite. Composition, all relative to a snapshot of 2026-09-16 and a 90-day threshold:
 *
 *   Business Standard  (EUR 13.80)  204 seats = 151 active + 40 dormant + 5 suspended + 4 unknown
 *                                              +  3 gmail-only active + 1 emails-sent-only active
 *   Business Plus      (EUR 22.00)   80 seats =  70 active + 10 dormant
 *   Enterprise Standard(EUR 25.30)   30 seats =  24 active +  3 dormant + 3 created 10 days ago
 *   Frontline Starter  (no price)     2 seats =              2 dormant
 *
 *   dormant          = 40 + 10 + 3 + 2 + 5 = 60
 *   priced dormant   = 40*1380 + 10*2200 + 3*2530 + 5*1380 = 91_690 minor = EUR 916.90
 *   unpriced dormant = 2 (Frontline has no row in listPrices)
 *   unknown          = 4 (absent from every usage report)
 *   active           = 151 + 70 + 24 + 3 + 3 + 1 = 252
 *
 * The "gmail-only" (3 seats) and "emails-sent-only" (1 seat) Business Standard cohorts carry
 * NO accounts:last_login_time at all -- their entire evidence of use is a single non-accounts
 * signal landing exactly on one sample date (a persistent Gmail session with no fresh login).
 * They exist to prove the product's central differentiator: dormancy is decided from Reports
 * API activity generally, not from last-login alone. The gmail-only cohort exercises
 * TimestampSignal via gmail:timestamp_last_interaction; the single emails-sent-only seat
 * exercises CountSignal via gmail:num_emails_sent -- the first end-to-end use of a count-based
 * signal anywhere in the suite. All 4 are ACTIVE, so they add to the active and total seat
 * counts but -- like every active seat -- contribute nothing to the savings figure.
 */
object FixtureDomain {

    val SNAPSHOT_DATE: LocalDate = LocalDate.of(2026, 9, 16)
    val TODAY: LocalDate = LocalDate.of(2026, 9, 21)
    const val THRESHOLD_DAYS = 90

    const val EXPECTED_REALISABLE_MINOR = 91_690L
    const val EXPECTED_DORMANT_SEATS = 60
    const val EXPECTED_UNPRICED_DORMANT_SEATS = 2
    const val EXPECTED_UNKNOWN_SEATS = 4
    const val EXPECTED_ACTIVE_SEATS = 252
    const val EXPECTED_TOTAL_SEATS = 316

    /** What every seat holds in the fixture's reports: 2 GB. */
    const val LEAVER_USED_MB = 2048L

    const val SKU_STANDARD = "1010020027"
    const val SKU_PLUS = "1010020020"
    const val SKU_ENTERPRISE = "1010020025"
    const val SKU_FRONTLINE = "1010020030"

    val listPrices: List<SkuPrice> = listOf(
        SkuPrice(SKU_STANDARD, Money(1380, Currency.EUR), "fixture", LocalDate.of(2025, 1, 1)),
        SkuPrice(SKU_PLUS, Money(2200, Currency.EUR), "fixture", LocalDate.of(2025, 1, 1)),
        SkuPrice(SKU_ENTERPRISE, Money(2530, Currency.EUR), "fixture", LocalDate.of(2025, 1, 1)),
        // Frontline Starter deliberately has no price, to exercise UNPRICED.
    )

    /** The dates a real scan at this threshold samples, so the fixture's reports land where the
     *  product looks (one per [ReclamationCalculator.SAMPLE_STEP_DAYS], four for 90 days). */
    val sampleDates: List<LocalDate> = ReclamationCalculator.sampleDates(SNAPSHOT_DATE, THRESHOLD_DAYS)

    /** One sampling step, so a signal meant to land on the oldest sampled date keeps doing so. */
    private const val STEP = ReclamationCalculator.SAMPLE_STEP_DAYS.toLong()

    private fun at(daysBeforeSnapshot: Long): Instant =
        SNAPSHOT_DATE.minusDays(daysBeforeSnapshot).atStartOfDay(ZoneOffset.UTC).toInstant()

    /**
     * A non-accounts activity signal that is a seat's *only* evidence of use: it lands
     * exactly on one sample date, and the seat carries no accounts:last_login_time value
     * at all.
     */
    private class NonAccountsSignal(val daysAgo: Long, val isCount: Boolean = false)

    private data class Seat(
        val id: String,
        val sku: String,
        val suspended: Boolean = false,
        val createdDaysAgo: Long = 400,
        /** null = never active within the sampled window, via accounts:last_login_time */
        val lastActiveDaysAgo: Long? = null,
        /** false = absent from every usage report */
        val inReports: Boolean = true,
        /** When present, this is the seat's only activity evidence -- lastActiveDaysAgo
         *  above must be null for such a seat, or the fixture would no longer isolate the
         *  non-accounts signal. */
        val nonAccountsSignal: NonAccountsSignal? = null,
    )

    private val seats: List<Seat> = buildList {
        repeat(151) { add(Seat("bs-active-$it", SKU_STANDARD, lastActiveDaysAgo = 2)) }
        repeat(40) { add(Seat("bs-dormant-$it", SKU_STANDARD, lastActiveDaysAgo = 200)) }
        repeat(5) { add(Seat("bs-suspended-$it", SKU_STANDARD, suspended = true)) }
        repeat(4) { add(Seat("bs-unknown-$it", SKU_STANDARD, inReports = false)) }
        repeat(3) {
            add(Seat("bs-gmail-active-$it", SKU_STANDARD, nonAccountsSignal = NonAccountsSignal(daysAgo = STEP * it)))
        }
        repeat(1) {
            add(Seat("bs-count-active-$it", SKU_STANDARD, nonAccountsSignal = NonAccountsSignal(daysAgo = STEP * 3, isCount = true)))
        }
        repeat(70) { add(Seat("bp-active-$it", SKU_PLUS, lastActiveDaysAgo = 5)) }
        repeat(10) { add(Seat("bp-dormant-$it", SKU_PLUS)) }
        repeat(24) { add(Seat("ent-active-$it", SKU_ENTERPRISE, lastActiveDaysAgo = 1)) }
        repeat(3) { add(Seat("ent-dormant-$it", SKU_ENTERPRISE, lastActiveDaysAgo = 150)) }
        repeat(3) { add(Seat("ent-new-$it", SKU_ENTERPRISE, createdDaysAgo = 10, inReports = false)) }
        repeat(2) { add(Seat("fl-dormant-$it", SKU_FRONTLINE)) }
    }

    val client: FakeGoogleWorkspaceClient by lazy { build(seats, emptySet()) }

    /** The same domain with one seat gone from the directory, the licences and the reports. */
    fun clientWithout(seatId: String): FakeGoogleWorkspaceClient {
        require(seats.any { it.id == seatId }) { "no fixture seat $seatId" }
        return build(seats.filter { it.id != seatId }, emptySet())
    }

    /**
     * The same domain with licences changed but every user kept, dormant or active as before: each of
     * [extraSkus] (fixture seat id to a SKU id) is assigned as well, and each of [withoutLicence] (fixture
     * seat id to SKU id) is no longer assigned. Each of [renamedInLicensing] (fixture seat ids) is renamed in the
     * Directory only: Licensing still names it by its old address, as it does for a while after a rename, so its
     * licences match no Directory user. [partialDates] as for [clientWithPartialDates].
     */
    fun clientWithLicences(
        extraSkus: Map<String, String> = emptyMap(), withoutLicence: Set<Pair<String, String>> = emptySet(), partialDates: Set<LocalDate> = emptySet(),
        renamedInLicensing: Set<String> = emptySet(),
    ): FakeGoogleWorkspaceClient {
        require((extraSkus.keys + withoutLicence.map { it.first } + renamedInLicensing).all { id -> seats.any { it.id == id } }) { "not fixture seats" }
        return build(seats, partialDates, extraSkus = extraSkus, withoutLicence = withoutLicence, renamedInLicensing = renamedInLicensing)
    }

    /** The same domain with these fixture seat ids suspended in the Directory. */
    fun clientWithSuspended(ids: Set<String>): FakeGoogleWorkspaceClient {
        require(ids.all { id -> seats.any { it.id == id } }) { "not fixture seats: $ids" }
        return build(seats.map { if (it.id in ids) it.copy(suspended = true) else it }, emptySet())
    }

    /** The same domain, with these report dates flagged as only partly landed. */
    fun clientWithPartialDates(dates: Set<LocalDate>): FakeGoogleWorkspaceClient = build(seats, dates)

    /**
     * The same domain with [admins] (fixture seat ids) holding an admin role in the Directory, and
     * [forwarding] (fixture seat id to outside domain) turned on in the login audit log within the
     * scan's window. [forwardingReadable] false makes that log unreadable, as a missing grant would.
     */
    fun clientWith(
        admins: Set<String> = emptySet(), forwarding: Map<String, String> = emptyMap(), forwardingReadable: Boolean = true,
        hygieneReadable: Boolean = true,
    ): FakeGoogleWorkspaceClient {
        require((admins + forwarding.keys).all { id -> seats.any { it.id == id } }) { "not fixture seats: ${admins + forwarding.keys}" }
        val events = forwarding.map { (id, domain) -> ForwardingEvent("$id@fixture.example", domain, at(0)) }
        return build(seats, emptySet(), admins, events.takeIf { forwardingReadable }, hygieneReadable)
    }

    /** Settings audit spec §1.2: the fixture's two units (every fixture user sits at the root). */
    val SECURITY_ORG_UNITS = OrgUnitListing(true, listOf(OrgUnit("root", "/", null), OrgUnit("sales", "/Sales", "root")))

    /** Forwarding to any address at the root, limited to internal addresses in /Sales; 2SV enforced since 2026-01-01. */
    val SECURITY_POLICIES: List<SettingPolicy> = listOf(
        SettingPolicy("policies/f1", PolicySettings.AUTO_FORWARDING, "ADMIN", "root", null, null, java.math.BigDecimal("101"),
            mapOf("enable_auto_forwarding" to true, "allowed_forwarding_destination" to "ANY_ADDRESS")),
        SettingPolicy("policies/f2", PolicySettings.AUTO_FORWARDING, "ADMIN", "sales", null, null, java.math.BigDecimal("201"),
            mapOf("allowed_forwarding_destination" to "INTERNAL_ADDRESSES")),
        SettingPolicy("policies/t1", PolicySettings.TWO_SV_ENFORCEMENT, "ADMIN", "root", null, null, java.math.BigDecimal("101"),
            mapOf("enforced_from" to "2026-01-01T00:00:00Z")),
    )

    /** The first fixture seat holds Super Admin; a group holds User Management; one assignment names nobody Radar knows. */
    val securityRoles: RoleListing by lazy {
        RoleListing(
            true,
            listOf(AdminRole("1", "_SEED_ADMIN_ROLE", true, true), AdminRole("3", "_USER_MANAGEMENT_ADMIN_ROLE", true, false)),
            listOf(
                AdminRoleAssignment("a1", "1", seats.first().id, "USER", "CUSTOMER", null, false, null),
                AdminRoleAssignment("a2", "3", "group-1", "GROUP", "ORG_UNIT", "sales", false, null),
                AdminRoleAssignment("a3", "3", "u-unknown", "USER", "CUSTOMER", null, false, null),
            ),
        )
    }

    /** The fixture domain with the security reads answering: [orgUnits], [policies] (null: every type unread) and [roles]. */
    fun clientWithSecurityReads(
        orgUnits: OrgUnitListing = SECURITY_ORG_UNITS,
        policies: List<SettingPolicy>? = SECURITY_POLICIES,
        roles: RoleListing = securityRoles,
        forwarding: Map<String, String> = emptyMap(),
    ): FakeGoogleWorkspaceClient {
        val events = forwarding.map { (id, domain) -> ForwardingEvent("$id@fixture.example", domain, at(0)) }
        return build(seats, emptySet(), forwardingEvents = events, security = Triple(orgUnits, policies, roles))
    }

    private fun build(
        domainSeats: List<Seat>, partialDates: Set<LocalDate>,
        admins: Set<String> = emptySet(), forwardingEvents: List<ForwardingEvent>? = emptyList(), hygieneReadable: Boolean = true,
        extraSkus: Map<String, String> = emptyMap(), withoutLicence: Set<Pair<String, String>> = emptySet(),
        renamedInLicensing: Set<String> = emptySet(),
        security: Triple<OrgUnitListing, List<SettingPolicy>?, RoleListing>? = null,
    ): FakeGoogleWorkspaceClient {
        val users = domainSeats.map {
            GoogleUser(
                id = it.id,
                primaryEmail = if (it.id in renamedInLicensing) "${it.id}-renamed@fixture.example" else "${it.id}@fixture.example",
                suspended = it.suspended,
                archived = false,
                orgUnitPath = "/",
                creationTime = at(it.createdDaysAgo),
                lastLoginTime = it.lastActiveDaysAgo?.let { d -> at(d) },
                isAdmin = if (it.id in admins) true else null,
            )
        }
        // Named by email in a different case from the Directory's, as Google's Licensing API
        // does -- see GoogleClientContractTest.
        val licences = (domainSeats.map { it.id to it.sku } + domainSeats.mapNotNull { seat -> extraSkus[seat.id]?.let { seat.id to it } })
            .filter { it !in withoutLicence }
            .map { (id, sku) -> LicenceAssignment("$id@FIXTURE.example", "Google-Apps", sku, sku) }
        val usage = sampleDates.associateWith { date ->
            domainSeats.filter { it.inReports }.map { seat ->
                val gmailInteractionDate = seat.lastActiveDaysAgo
                    ?.let { SNAPSHOT_DATE.minusDays(it) }
                    ?.takeIf { it == date }
                val nonAccounts = seat.nonAccountsSignal
                val nonAccountsOnDate = nonAccounts != null && SNAPSHOT_DATE.minusDays(nonAccounts.daysAgo) == date

                val params = mutableMapOf(
                    // Every seat, so a stage that asked about anyone but the suspended would show in the rows it stored.
                    "accounts:used_quota_in_mb" to LEAVER_USED_MB.toString(),
                    "accounts:last_login_time" to seat.lastActiveDaysAgo?.let { at(it).toEpochMilli().toString() },
                    "gmail:timestamp_last_interaction" to gmailInteractionDate
                        ?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli()?.toString(),
                )
                if (nonAccounts != null && nonAccountsOnDate) {
                    if (nonAccounts.isCount) {
                        params["gmail:num_emails_sent"] = "4"
                    } else {
                        params["gmail:timestamp_last_interaction"] = at(nonAccounts.daysAgo).toEpochMilli().toString()
                    }
                }
                UsageReportRow(seat.id, params)
            }
        }
        if (security != null) {
            return FakeGoogleWorkspaceClient(
                users, licences, usage, forwardingEvents = forwardingEvents, partialDates = partialDates, hygieneAvailable = hygieneReadable,
                orgUnits = security.first, policies = security.second, roles = security.third,
            )
        }
        return FakeGoogleWorkspaceClient(users, licences, usage, forwardingEvents = forwardingEvents, partialDates = partialDates, hygieneAvailable = hygieneReadable)
    }
}
