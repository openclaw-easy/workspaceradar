package com.licencereclaim.agent

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.dormancy.DormancyVerdict
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.pricing.PricedLicence
import com.licencereclaim.persistence.SignInFact
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

class FindingProducersTest {
    private val a = UUID.randomUUID()
    private val b = UUID.randomUUID()
    private val c = UUID.randomUUID()
    private val t0 = Instant.parse("2026-06-01T00:00:00Z")

    private fun verdict(seat: UUID, state: DormancyState, suspended: Boolean = false, confidence: Confidence = Confidence.HIGH, days: Int? = 120) =
        DormancyVerdict(seat, state, t0, days, 90, "accounts:last_login_time", confidence, suspended)

    private fun inputs(
        verdicts: List<DormancyVerdict>,
        lines: List<PricedLicence> = emptyList(),
        previousSeatIds: Set<UUID>? = null,
    ) = FindingInputs(
        currency = Currency.EUR,
        verdicts = verdicts,
        savingsLines = lines,
        activePricedLines = emptyList(),
        neverUsedSeatSkus = emptyMap(),
        atRiskBeforeRenewalSeatIds = emptySet(),
        unusedAiAddons = emptyList(),
        hygiene = emptyList(),
        hygieneFetched = false,
        forwardingBySeat = emptyMap(),
        sharedMailboxSeats = emptyList(),
        editionOversized = null,
        unassigned = null,
        currentSeatIds = verdicts.map { it.seatId }.toSet(),
        previousSeatIds = previousSeatIds,
        releasedLicenceValueBySeat = emptyMap(),
        previousAdminSeatIds = null,
        previousForwardingSeatIds = null,
        unavailableKinds = emptySet(),
    )

    @Test
    fun `a dormant enabled seat is one DORMANT_SEAT finding with its priced licences summed`() {
        val lines = listOf(
            PricedLicence(a, "sku1", Money(1380, Currency.EUR), PriceProvenance.LIST_PRICE_ESTIMATE),
            PricedLicence(a, "sku2", Money(500, Currency.EUR), PriceProvenance.ADMIN_DECLARED),
        )
        val found = FindingProducers.produce(inputs(listOf(verdict(a, DormancyState.DORMANT)), lines))
        val f = found.single { it.kind == FindingKind.DORMANT_SEAT }
        assertThat(f.subjectId).isEqualTo(a)
        assertThat(f.skuId).isNull()
        assertThat(f.monthlyMinor).isEqualTo(1880L)
        assertThat(f.provenance).isEqualTo(PriceProvenance.LIST_PRICE_ESTIMATE)
        assertThat(f.details["daysInactive"]).isEqualTo(120)
        assertThat(f.details["skuIds"]).isEqualTo(listOf("sku1", "sku2"))
        assertThat(f.details["lines"]).isEqualTo(listOf(
            mapOf("skuId" to "sku1", "monthlyMinor" to 1380L, "provenance" to "LIST_PRICE_ESTIMATE"),
            mapOf("skuId" to "sku2", "monthlyMinor" to 500L, "provenance" to "ADMIN_DECLARED"),
        ))
        assertThat(f.key).isEqualTo("DORMANT_SEAT|$a|")
    }

    @Test
    fun `a suspended dormant seat with a licence is SUSPENDED_STILL_LICENSED, never DORMANT_SEAT`() {
        val lines = listOf(PricedLicence(a, "sku1", Money(1380, Currency.EUR), PriceProvenance.LIST_PRICE_ESTIMATE))
        val found = FindingProducers.produce(inputs(listOf(verdict(a, DormancyState.DORMANT, suspended = true)), lines))
        assertThat(found.map { it.kind }).containsExactly(FindingKind.SUSPENDED_STILL_LICENSED)
    }

    @Test
    fun `a suspended seat without a licence produces nothing`() {
        val found = FindingProducers.produce(inputs(listOf(verdict(a, DormancyState.DORMANT, suspended = true))))
        assertThat(found).isEmpty()
    }

    @Test
    fun `an unpriced dormant seat is kept with no figure`() {
        val lines = listOf(PricedLicence(a, "fl", null, PriceProvenance.UNPRICED))
        val f = FindingProducers.produce(inputs(listOf(verdict(a, DormancyState.DORMANT)), lines)).single()
        assertThat(f.monthlyMinor).isNull()
        assertThat(f.currency).isNull()
        assertThat(f.details["unpricedSkuCount"]).isEqualTo(1)
    }

    @Test
    fun `UNKNOWN and ACTIVE verdicts produce no money finding`() {
        val found = FindingProducers.produce(inputs(listOf(verdict(a, DormancyState.UNKNOWN, days = null), verdict(b, DormancyState.ACTIVE, days = 3))))
        assertThat(found.filter { it.kind.carriesFigure }).isEmpty()
    }

    @Test
    fun `a degraded dormant verdict carries DEGRADED confidence`() {
        val lines = listOf(PricedLicence(a, "sku1", Money(1380, Currency.EUR), PriceProvenance.LIST_PRICE_ESTIMATE))
        val f = FindingProducers.produce(inputs(listOf(verdict(a, DormancyState.DORMANT, confidence = Confidence.DEGRADED)), lines)).single()
        assertThat(f.confidence).isEqualTo(Confidence.DEGRADED)
    }

    @Test
    fun `NEW_USER and USER_GONE come from the seat sets, and never on a first scan`() {
        val first = FindingProducers.produce(inputs(listOf(verdict(a, DormancyState.ACTIVE, days = 1)), previousSeatIds = null))
        assertThat(first.map { it.kind }).doesNotContain(FindingKind.NEW_USER, FindingKind.USER_GONE)

        val second = FindingProducers.produce(
            inputs(listOf(verdict(a, DormancyState.ACTIVE, days = 1), verdict(b, DormancyState.ACTIVE, days = 1)), previousSeatIds = setOf(a, c))
                .copy(releasedLicenceValueBySeat = mapOf(c to SeatCost(1380, PriceProvenance.LIST_PRICE_ESTIMATE))),
        )
        val newUser = second.single { it.kind == FindingKind.NEW_USER }
        assertThat(newUser.subjectId).isEqualTo(b)
        val gone = second.single { it.kind == FindingKind.USER_GONE }
        assertThat(gone.subjectId).isEqualTo(c)
        assertThat(gone.monthlyMinor).isEqualTo(1380L)
        assertThat(gone.provenance).isEqualTo(PriceProvenance.LIST_PRICE_ESTIMATE)
    }

    // ---- Leaver check ----

    private val licensed = listOf(PricedLicence(a, "sku1", Money(1380, Currency.EUR), PriceProvenance.LIST_PRICE_ESTIMATE))

    @Test
    fun `a suspended licensed seat's finding carries its storage when known, a known zero included`() {
        val known = FindingProducers.produce(inputs(listOf(verdict(a, DormancyState.DORMANT, suspended = true)), licensed).copy(leaverStorageMb = mapOf(a to 2048L)))
        assertThat(known.single().details["usedMb"]).isEqualTo(2048L)
        val zero = FindingProducers.produce(inputs(listOf(verdict(a, DormancyState.DORMANT, suspended = true)), licensed).copy(leaverStorageMb = mapOf(a to 0L)))
        assertThat(zero.single().details["usedMb"]).isEqualTo(0L)
    }

    @Test
    fun `unknown storage leaves the key out, so it can never read as zero`() {
        val found = FindingProducers.produce(inputs(listOf(verdict(a, DormancyState.DORMANT, suspended = true)), licensed).copy(leaverStorageMb = mapOf(b to 2048L)))
        assertThat(found.single().kind).isEqualTo(FindingKind.SUSPENDED_STILL_LICENSED)
        assertThat(found.single().details).doesNotContainKey("usedMb")
    }

    @Test
    fun `only the suspended finding carries storage, whatever the map holds`() {
        val found = FindingProducers.produce(inputs(listOf(verdict(a, DormancyState.DORMANT)), licensed).copy(leaverStorageMb = mapOf(a to 2048L)))
        assertThat(found.single().kind).isEqualTo(FindingKind.DORMANT_SEAT)
        assertThat(found.single().details).doesNotContainKey("usedMb")
    }

    @Test
    fun `storage alone is never a finding, on a suspended seat with no licence or on an archived seat`() {
        val unlicensed = inputs(listOf(verdict(a, DormancyState.DORMANT, suspended = true))).copy(leaverStorageMb = mapOf(a to 2048L))
        assertThat(FindingProducers.produce(unlicensed)).isEmpty()

        // An archived seat has no verdict, and it is not gone either.
        val archived = inputs(listOf(verdict(a, DormancyState.ACTIVE, days = 1)), previousSeatIds = setOf(a, c))
            .copy(leaverStorageMb = mapOf(c to 2048L), archivedSeatIds = setOf(c))
        assertThat(FindingProducers.produce(archived).filter { it.subjectId == c }).isEmpty()
    }

    @Test
    fun `USER_GONE says when the previous finished scan started, and says nothing without one`() {
        val on = java.time.LocalDate.of(2026, 10, 21)
        val dated = FindingProducers.produce(inputs(listOf(verdict(a, DormancyState.ACTIVE, days = 1)), previousSeatIds = setOf(a, c)).copy(previousScanStartedOn = on))
        assertThat(dated.single { it.kind == FindingKind.USER_GONE }.details["goneAfter"]).isEqualTo("2026-10-21")

        val undated = FindingProducers.produce(inputs(listOf(verdict(a, DormancyState.ACTIVE, days = 1)), previousSeatIds = setOf(a, c)))
        assertThat(undated.single { it.kind == FindingKind.USER_GONE }.details).doesNotContainKey("goneAfter")
    }

    @Test
    fun `USER_GONE with no previous figure has no figure, currency or provenance`() {
        val found = FindingProducers.produce(
            inputs(listOf(verdict(a, DormancyState.ACTIVE, days = 1)), previousSeatIds = setOf(a, c))
                .copy(releasedLicenceValueBySeat = mapOf(c to SeatCost(null, null))),
        )
        val gone = found.single { it.kind == FindingKind.USER_GONE }
        assertThat(gone.monthlyMinor).isNull()
        assertThat(gone.currency).isNull()
        assertThat(gone.provenance).isNull()
    }

    @Test
    fun `hygiene facts become NO_2SV, ADMIN_ROLE and THIRD_PARTY_APP only when the report was fetched`() {
        val archivedSeat = UUID.randomUUID()
        val notInReportSeat = UUID.randomUUID()
        val hygiene = listOf(
            com.licencereclaim.hygiene.SeatHygiene(a, true, twoSvEnrolled = false, twoSvEnforced = false, adminRoles = 0, authorizedApps = 2, passwordStrength = null, passwordStrengthRaw = null, passwordLengthCompliant = null, passwordLengthComplianceRaw = null, lessSecureAppsAllowed = null, admin = true),
            com.licencereclaim.hygiene.SeatHygiene(b, true, twoSvEnrolled = false, twoSvEnforced = false, adminRoles = 1, authorizedApps = 1, passwordStrength = null, passwordStrengthRaw = null, passwordLengthCompliant = null, passwordLengthComplianceRaw = null, lessSecureAppsAllowed = null, suspended = true, admin = true),
            com.licencereclaim.hygiene.SeatHygiene(archivedSeat, true, twoSvEnrolled = false, twoSvEnforced = false, adminRoles = 1, authorizedApps = 1, passwordStrength = null, passwordStrengthRaw = null, passwordLengthCompliant = null, passwordLengthComplianceRaw = null, lessSecureAppsAllowed = null, archived = true, admin = true),
            com.licencereclaim.hygiene.SeatHygiene(notInReportSeat, false, twoSvEnrolled = false, twoSvEnforced = false, adminRoles = 1, authorizedApps = 1, passwordStrength = null, passwordStrengthRaw = null, passwordLengthCompliant = null, passwordLengthComplianceRaw = null, lessSecureAppsAllowed = null, admin = true),
        )
        val base = inputs(listOf(verdict(a, DormancyState.ACTIVE, days = 1), verdict(b, DormancyState.ACTIVE, days = 1)))
        assertThat(FindingProducers.produce(base.copy(hygiene = hygiene, hygieneFetched = false)).filter { it.kind in setOf(FindingKind.NO_2SV, FindingKind.ADMIN_ROLE, FindingKind.THIRD_PARTY_APP) }).isEmpty()
        val found = FindingProducers.produce(base.copy(hygiene = hygiene, hygieneFetched = true))
        assertThat(found.filter { it.kind == FindingKind.NO_2SV }.map { it.subjectId }).containsExactly(a)
        assertThat(found.filter { it.kind == FindingKind.ADMIN_ROLE }.map { it.subjectId }).containsExactly(a)
        assertThat(found.single { it.kind == FindingKind.THIRD_PARTY_APP }.details["authorizedApps"]).isEqualTo(2)
        // Suspended, archived and not-in-report seats would otherwise be findings; they are never tallied.
        assertThat(found.filter { it.subjectId in setOf(b, archivedSeat, notInReportSeat) }).isEmpty()
    }

    private fun adminHygiene(seat: UUID) = com.licencereclaim.hygiene.SeatHygiene(seat, true, twoSvEnrolled = true, twoSvEnforced = true, adminRoles = 1, authorizedApps = 0, passwordStrength = null, passwordStrengthRaw = null, passwordLengthCompliant = null, passwordLengthComplianceRaw = null, lessSecureAppsAllowed = null, admin = true)

    @Test
    fun `an admin role is new only against a previous scan that saw the roles and did not see this one`() {
        val base = inputs(listOf(verdict(a, DormancyState.ACTIVE, days = 1), verdict(b, DormancyState.ACTIVE, days = 1)))
            .copy(hygiene = listOf(adminHygiene(a), adminHygiene(b)), hygieneFetched = true)
        fun newSince(i: FindingInputs) = FindingProducers.produce(i).filter { it.kind == FindingKind.ADMIN_ROLE }.associate { it.subjectId to it.details["newSinceLastScan"] }

        assertThat(newSince(base.copy(previousAdminSeatIds = setOf(a)))).isEqualTo(mapOf(a to false, b to true))
        // No previous scan, or one that could not read the hygiene report: nothing is claimed as new.
        assertThat(newSince(base.copy(previousAdminSeatIds = null))).isEqualTo(mapOf(a to false, b to false))
    }

    @Test
    fun `outside forwarding is new only against a previous scan that read the log and did not see it`() {
        val base = inputs(listOf(verdict(a, DormancyState.ACTIVE, days = 1), verdict(b, DormancyState.ACTIVE, days = 1)))
            .copy(forwardingBySeat = mapOf(a to "gmail.com", b to "outside.example"))
        fun newSince(i: FindingInputs) = FindingProducers.produce(i).filter { it.kind == FindingKind.MAIL_FORWARDED_OUTSIDE }.associate { it.subjectId to it.details["newSinceLastScan"] }

        assertThat(newSince(base.copy(previousForwardingSeatIds = setOf(a)))).isEqualTo(mapOf(a to false, b to true))
        assertThat(newSince(base.copy(previousForwardingSeatIds = emptySet()))).isEqualTo(mapOf(a to true, b to true))
        assertThat(newSince(base.copy(previousForwardingSeatIds = null))).isEqualTo(mapOf(a to false, b to false))
    }

    @Test
    fun `domain-level findings have no subject and a stable key`() {
        val base = inputs(listOf(verdict(a, DormancyState.ACTIVE, days = 1)))
        val found = FindingProducers.produce(
            base.copy(
                editionOversized = EditionOversized(current = "BUSINESS_PLUS", target = "BUSINESS_STANDARD", seats = 10, monthlyMinor = 7400, provenance = PriceProvenance.LIST_PRICE_ESTIMATE),
                unassigned = UnassignedSummary(seats = 3, monthlyMinor = 4140, provenance = PriceProvenance.LIST_PRICE_ESTIMATE),
            ),
        )
        val edition = found.single { it.kind == FindingKind.EDITION_OVERSIZED }
        assertThat(edition.subjectType).isEqualTo(SubjectType.DOMAIN)
        assertThat(edition.key).isEqualTo("EDITION_OVERSIZED|domain|")
        assertThat(edition.monthlyMinor).isEqualTo(7400L)
        assertThat(found.single { it.kind == FindingKind.UNASSIGNED_SEAT }.details["seats"]).isEqualTo(3)
    }

    @Test
    fun `every candidate key is unique`() {
        val lines = listOf(PricedLicence(a, "sku1", Money(1380, Currency.EUR), PriceProvenance.LIST_PRICE_ESTIMATE))
        val found = FindingProducers.produce(
            inputs(listOf(verdict(a, DormancyState.DORMANT)), lines).copy(
                neverUsedSeatSkus = mapOf(a to setOf("sku1")),
                atRiskBeforeRenewalSeatIds = setOf(a),
                forwardingBySeat = mapOf(a to "gmail.com"),
                sharedMailboxSeats = listOf(SharedMailboxSeat(a, 1380, PriceProvenance.LIST_PRICE_ESTIMATE)),
            ),
        )
        assertThat(found.map { it.key }).doesNotHaveDuplicates()
        assertThat(found.single { it.kind == FindingKind.NEVER_USED_LICENCE }.skuId).isEqualTo("sku1")
        assertThat(found.single { it.kind == FindingKind.MAIL_FORWARDED_OUTSIDE }.details["destinationDomain"]).isEqualTo("gmail.com")
    }

    @Test
    fun `an archived seat is not reported gone, nor a seat known before the last scan reported new`() {
        val gone = java.util.UUID.randomUUID()
        val archived = java.util.UUID.randomUUID()
        val back = java.util.UUID.randomUUID()
        val fresh = java.util.UUID.randomUUID()
        val found = FindingProducers.produce(
            inputs(listOf(verdict(back, DormancyState.ACTIVE), verdict(fresh, DormancyState.ACTIVE)), previousSeatIds = setOf(gone, archived))
                .copy(archivedSeatIds = setOf(archived), seenBeforePreviousScan = setOf(gone, archived, back)),
        )
        assertThat(found.filter { it.kind == FindingKind.USER_GONE }.map { it.subjectId }).containsExactly(gone)
        assertThat(found.filter { it.kind == FindingKind.NEW_USER }.map { it.subjectId }).containsExactly(fresh)
    }

    // ---- Super admin continuity ----

    private val scanned = Instant.parse("2026-11-05T06:00:00Z")

    private fun hygieneOf(seat: UUID, superAdmin: Boolean?, lastSignIn: Instant? = null, suspended: Boolean = false, archived: Boolean = false, inReport: Boolean = true) =
        com.licencereclaim.hygiene.SeatHygiene(seat, inReport, null, null, null, null, null, null, null, null, null, suspended = suspended, archived = archived, superAdmin = superAdmin, lastSignInAt = lastSignIn)

    private fun continuity(vararg rows: com.licencereclaim.hygiene.SeatHygiene, fetched: Boolean = true, scannedAt: Instant? = scanned) =
        FindingProducers.produce(inputs(emptyList()).copy(hygiene = rows.toList(), hygieneFetched = fetched, scannedAt = scannedAt))

    private fun List<FindingCandidate>.sole() = filter { it.kind == FindingKind.SOLE_SUPER_ADMIN }
    private fun List<FindingCandidate>.quiet() = filter { it.kind == FindingKind.SUPER_ADMIN_NOT_SIGNING_IN }

    @Test
    fun `exactly one active super admin, with every active flag known, is a domain finding that names nobody`() {
        val found = continuity(hygieneOf(a, true), hygieneOf(b, false), hygieneOf(c, false)).sole().single()
        assertThat(found.subjectType).isEqualTo(SubjectType.DOMAIN)
        assertThat(found.subjectId).isNull()
        assertThat(found.monthlyMinor).isNull()
        assertThat(found.confidence).isEqualTo(Confidence.HIGH)
        assertThat(continuity(hygieneOf(a, true)).sole()).describedAs("a domain of one").hasSize(1)
    }

    @Test
    fun `an unknown flag on any active seat means no claim, either way`() {
        assertThat(continuity(hygieneOf(a, true), hygieneOf(b, null)).sole()).isEmpty()
        assertThat(continuity(hygieneOf(a, false), hygieneOf(b, null)).sole()).isEmpty()
        assertThat(continuity(hygieneOf(a, null)).sole()).isEmpty()
    }

    @Test
    fun `two super admins or none is no finding`() {
        assertThat(continuity(hygieneOf(a, true), hygieneOf(b, true)).sole()).isEmpty()
        assertThat(continuity(hygieneOf(a, false), hygieneOf(b, false)).sole()).isEmpty()
        assertThat(continuity().sole()).describedAs("no seats").isEmpty()
    }

    @Test
    fun `suspended and archived accounts cannot sign in, so they neither count as a second super admin nor block the claim`() {
        assertThat(continuity(hygieneOf(a, true), hygieneOf(b, true, suspended = true)).sole()).hasSize(1)
        assertThat(continuity(hygieneOf(a, true), hygieneOf(b, true, archived = true)).sole()).hasSize(1)
        assertThat(continuity(hygieneOf(a, true), hygieneOf(b, null, suspended = true), hygieneOf(c, null, archived = true)).sole())
            .describedAs("an unknown flag there is no gap: such a seat does not count anyway").hasSize(1)
        assertThat(continuity(hygieneOf(a, true, suspended = true), hygieneOf(b, false)).sole()).describedAs("the only one is suspended: not sole, and not this finding's claim").isEmpty()
    }

    @Test
    fun `the flag is the Directory's, so a seat missing from the usage report still counts`() {
        assertThat(continuity(hygieneOf(a, true, inReport = false), hygieneOf(b, false)).sole()).hasSize(1)
        assertThat(continuity(hygieneOf(a, true), hygieneOf(b, true, inReport = false)).sole()).describedAs("a second one the report left out").isEmpty()
    }

    @Test
    fun `a scan that could not read the report finds neither`() {
        val old = scanned.minus(java.time.Duration.ofDays(200))
        val found = continuity(hygieneOf(a, true, old), fetched = false)
        assertThat(found.sole()).isEmpty()
        assertThat(found.quiet()).isEmpty()
        assertThat(FindingKind.HYGIENE_KINDS).contains(FindingKind.SOLE_SUPER_ADMIN, FindingKind.SUPER_ADMIN_NOT_SIGNING_IN)
    }

    @Test
    fun `an active super admin's sign-in is a finding only when known and over 90 days old`() {
        fun days(n: Long) = scanned.minus(java.time.Duration.ofDays(n))
        val found = continuity(hygieneOf(a, true, days(91)), hygieneOf(b, true, days(90)), hygieneOf(c, true, null)).quiet()
        assertThat(found.map { it.subjectId }).describedAs("exactly 90 days is not over 90; a null sign-in is no claim").containsExactly(a)
        assertThat(found.single().details["lastSignInOn"]).isEqualTo(days(91).atZone(java.time.ZoneOffset.UTC).toLocalDate().toString())
        assertThat(found.single().subjectType).isEqualTo(SubjectType.SEAT)
    }

    @Test
    fun `no sign-in finding for a suspended, archived or ordinary account, nor with no date to measure from`() {
        val old = scanned.minus(java.time.Duration.ofDays(200))
        assertThat(continuity(hygieneOf(a, true, old, suspended = true), hygieneOf(b, true, old, archived = true)).quiet()).isEmpty()
        assertThat(continuity(hygieneOf(a, false, old), hygieneOf(b, null, old)).quiet()).isEmpty()
        assertThat(continuity(hygieneOf(a, true, old), scannedAt = null).quiet()).isEmpty()
        assertThat(continuity(hygieneOf(a, true, scanned.plusSeconds(3600))).quiet()).describedAs("a clock ahead of the scan").isEmpty()
    }

    @Test
    fun `what the super admin findings cannot judge is stated, narrowly`() {
        val old = scanned.minus(java.time.Duration.ofDays(200))
        assertThat(FindingProducers.superAdminFlagUnknown(listOf(hygieneOf(a, true), hygieneOf(b, null)))).isTrue()
        assertThat(FindingProducers.superAdminFlagUnknown(listOf(hygieneOf(a, null)))).isTrue()
        assertThat(FindingProducers.superAdminFlagUnknown(listOf(hygieneOf(a, true), hygieneOf(b, true), hygieneOf(c, null)))).describedAs("two known: more than one, whatever the third").isFalse()
        assertThat(FindingProducers.superAdminFlagUnknown(listOf(hygieneOf(a, true), hygieneOf(b, false)))).isFalse()
        assertThat(FindingProducers.superAdminFlagUnknown(listOf(hygieneOf(a, true), hygieneOf(b, null, suspended = true), hygieneOf(c, null, archived = true)))).describedAs("does not count anyway").isFalse()

        val rows = listOf(hygieneOf(a, true, null), hygieneOf(b, null), hygieneOf(c, true, old))
        assertThat(FindingProducers.signInUnknownSeats(rows, scanned)).containsExactlyInAnyOrder(a, b)
        assertThat(FindingProducers.signInUnknownSeats(rows, null)).describedAs("no date to measure from").containsExactlyInAnyOrder(a, b, c)
        assertThat(FindingProducers.signInUnknownSeats(listOf(hygieneOf(a, false, null), hygieneOf(b, true, null, suspended = true), hygieneOf(c, null, archived = true)), scanned))
            .describedAs("an ordinary account, or one that cannot sign in, is known not to be this finding").isEmpty()
    }

    @Test
    fun `the date of a sign-in is the tenant's day`() {
        // 23:30 UTC on the 1st is already the 2nd in Berlin (CEST).
        val signedIn = Instant.parse("2026-07-01T23:30:00Z")
        val found = FindingProducers.produce(inputs(emptyList()).copy(hygiene = listOf(hygieneOf(a, true, signedIn)), hygieneFetched = true, scannedAt = scanned, zone = java.time.ZoneId.of("Europe/Berlin")))
        assertThat(found.quiet().single().details["lastSignInOn"]).isEqualTo("2026-07-02")
    }

    @Test
    fun `a dormant seat nobody ever signed in to says so, with the password when it was never set`() {
        val lines = listOf(PricedLicence(a, "sku1", Money(1380, Currency.EUR), PriceProvenance.LIST_PRICE_ESTIMATE))
        val found = FindingProducers.produce(
            inputs(listOf(verdict(a, DormancyState.DORMANT), verdict(b, DormancyState.DORMANT)), lines).copy(signInFacts = mapOf(
                a to SignInFact(agreedToTerms = false, changePasswordAtNextLogin = true, anyUseSignal = false),
                b to SignInFact(agreedToTerms = true, changePasswordAtNextLogin = true, anyUseSignal = false),
            )),
        )
        val fa = found.single { it.kind == FindingKind.DORMANT_SEAT && it.subjectId == a }
        assertThat(fa.details["neverSignedIn"]).isEqualTo(true)
        assertThat(fa.details["firstPasswordNeverSet"]).isEqualTo(true)
        val fb = found.single { it.kind == FindingKind.DORMANT_SEAT && it.subjectId == b }
        assertThat(fb.details).describedAs("changePasswordAtNextLogin alone is no claim").doesNotContainKeys("neverSignedIn", "firstPasswordNeverSet")
        assertThat(fa.monthlyMinor).describedAs("never a price of its own").isEqualTo(1380L)
    }

    @Test
    fun `activity wins over agreedToTerms`() {
        val found = FindingProducers.produce(
            inputs(listOf(verdict(a, DormancyState.DORMANT))).copy(signInFacts = mapOf(a to SignInFact(false, false, anyUseSignal = true))),
        )
        assertThat(found.flatMap { it.details.keys }).doesNotContain("neverSignedIn")
    }

    @Test
    fun `a never-used licence on a seat nobody signed in to carries the fact too, and an active seat gets no finding for it`() {
        val found = FindingProducers.produce(
            inputs(listOf(verdict(a, DormancyState.ACTIVE, days = null), verdict(b, DormancyState.ACTIVE, days = null)))
                .copy(neverUsedSeatSkus = mapOf(a to setOf("sku1")), signInFacts = mapOf(a to SignInFact(false, null, false), b to SignInFact(false, null, false))),
        )
        assertThat(found.single { it.kind == FindingKind.NEVER_USED_LICENCE }.details["neverSignedIn"]).isEqualTo(true)
        assertThat(found.filter { it.subjectId == b }).describedAs("inside the window: visible on People, no finding").isEmpty()
    }

    private fun addOn(seat: UUID, product: String, sku: String, minor: Long? = null) = com.licencereclaim.persistence.AddOnLicenceRecord(
        seat, product, sku, "Name of $sku", minor, Currency.EUR, if (minor == null) PriceProvenance.UNPRICED else PriceProvenance.ADMIN_DECLARED,
    )

    @Test
    fun `an add-on on a dormant, suspended or archived seat is a finding with its figure, and on an active seat or an inventory product none`() {
        val archived = UUID.randomUUID()
        val active = UUID.randomUUID()
        val found = FindingProducers.produce(
            inputs(listOf(verdict(a, DormancyState.DORMANT, days = 140), verdict(b, DormancyState.DORMANT, suspended = true), verdict(active, DormancyState.ACTIVE)))
                .copy(
                    archivedSeatIds = setOf(archived),
                    addOnLicences = listOf(
                        addOn(a, "101038", "1010380002", minor = 900), addOn(b, "101033", "1010330003"), addOn(archived, "Google-Vault", "Google-Vault"),
                        addOn(active, "101038", "1010380002", minor = 900), addOn(archived, "101034", "1010340002"),
                        addOn(b, "Google-Vault", "Google-Vault-Former-Employee"), addOn(a, "101038", "1010380001"),
                    ),
                ),
        ).filter { it.kind == FindingKind.ADDON_ON_IDLE_SEAT }

        assertThat(found.map { it.key }).containsExactlyInAnyOrder(
            "ADDON_ON_IDLE_SEAT|$a|1010380002", "ADDON_ON_IDLE_SEAT|$b|1010330003", "ADDON_ON_IDLE_SEAT|$archived|Google-Vault",
        )
        val dormant = found.single { it.subjectId == a }
        assertThat(dormant.monthlyMinor).isEqualTo(900L)
        assertThat(dormant.provenance).isEqualTo(PriceProvenance.ADMIN_DECLARED)
        assertThat(dormant.details).containsEntry("productId", "101038").containsEntry("holder", "DORMANT").containsEntry("daysInactive", 140)
        val suspended = found.single { it.subjectId == b }
        assertThat(suspended.monthlyMinor).describedAs("unpriced: no figure, no provenance").isNull()
        assertThat(suspended.provenance).isNull()
        assertThat(suspended.details["holder"]).isEqualTo("SUSPENDED")
        assertThat(found.single { it.subjectId == archived }.details["holder"]).isEqualTo("ARCHIVED")
    }

    @Test
    fun `a suspended seat with an active verdict still gets an add-on finding (ruling 186)`() {
        val found = FindingProducers.produce(
            inputs(listOf(verdict(a, DormancyState.ACTIVE, suspended = true))).copy(addOnLicences = listOf(addOn(a, "101038", "1010380002", minor = 900))),
        ).single { it.kind == FindingKind.ADDON_ON_IDLE_SEAT }
        assertThat(found.details["holder"]).isEqualTo("SUSPENDED")
    }

    @Test
    fun `an add-on finding takes the dormant verdict's confidence and is never part of the idle figure`() {
        val found = FindingProducers.produce(
            inputs(listOf(verdict(a, DormancyState.DORMANT, confidence = Confidence.DEGRADED)))
                .copy(addOnLicences = listOf(addOn(a, "101038", "1010380002", minor = 900))),
        ).single { it.kind == FindingKind.ADDON_ON_IDLE_SEAT }
        assertThat(found.confidence).isEqualTo(Confidence.DEGRADED)
        assertThat(FindingKind.IDLE_KINDS).doesNotContain(FindingKind.ADDON_ON_IDLE_SEAT)
        assertThat(FindingKind.ADDON_ON_IDLE_SEAT.carriesFigure).isTrue()
    }

    @Test
    fun `a new admin role carries the date the log shows it was granted, and an old one does not`() {
        val on = java.time.LocalDate.of(2026, 11, 14)
        val base = inputs(listOf(verdict(a, DormancyState.ACTIVE, days = 1), verdict(b, DormancyState.ACTIVE, days = 1))).copy(
            hygiene = listOf(adminHygiene(a), adminHygiene(b)), hygieneFetched = true, previousAdminSeatIds = setOf(b),
            adminGrantedOn = mapOf(a to on, b to on),
        )
        val roles = FindingProducers.produce(base).filter { it.kind == FindingKind.ADMIN_ROLE }.associateBy { it.subjectId }
        assertThat(roles.getValue(a).details["grantedOn"]).isEqualTo("2026-11-14")
        assertThat(roles.getValue(b).details).describedAs("not new since the last scan").doesNotContainKey("grantedOn")
    }

    @Test
    fun `a departed account carries the date the log shows it was deleted`() {
        val on = java.time.LocalDate.of(2026, 11, 18)
        val found = FindingProducers.produce(inputs(listOf(verdict(a, DormancyState.ACTIVE, days = 1)), previousSeatIds = setOf(a, c)).copy(deletedOn = mapOf(c to on)))
        assertThat(found.single { it.kind == FindingKind.USER_GONE }.details["deletedOn"]).isEqualTo("2026-11-18")
    }

    @Test
    fun `a deletion from before the seat was last seen is an earlier departure, never this one's date`() {
        // Deleted and restored in September, seen on the scan of 12 November, gone again with its newest deletion not in the log.
        val gone = inputs(listOf(verdict(a, DormancyState.ACTIVE, days = 1)), previousSeatIds = setOf(a, c)).copy(previousScanStartedOn = java.time.LocalDate.of(2026, 11, 12))
        val older = FindingProducers.produce(gone.copy(deletedOn = mapOf(c to java.time.LocalDate.of(2026, 9, 1)))).single { it.kind == FindingKind.USER_GONE }
        assertThat(older.details).containsEntry("goneAfter", "2026-11-12").doesNotContainKey("deletedOn")
        val sameDay = FindingProducers.produce(gone.copy(deletedOn = mapOf(c to java.time.LocalDate.of(2026, 11, 12)))).single { it.kind == FindingKind.USER_GONE }
        assertThat(sameDay.details["deletedOn"]).describedAs("on the day the seat was last seen counts").isEqualTo("2026-11-12")
    }

    // Spec 2026-11-20 §1.3, §2.2, §3.3: admin sign-in strength, super admin recovery, mail DNS.

    private fun strength(
        seat: UUID, passkeys: Int?, keys: Int?, twoSv: Boolean? = true, protected: Boolean? = true, admin: Boolean? = true,
        superAdmin: Boolean? = false, suspended: Boolean = false, inReport: Boolean = true,
    ) = com.licencereclaim.hygiene.SeatHygiene(
        seat, inReport, twoSvEnrolled = twoSv, twoSvEnforced = false, adminRoles = null, authorizedApps = 0, passwordStrength = null, passwordStrengthRaw = null,
        passwordLengthCompliant = null, passwordLengthComplianceRaw = null, lessSecureAppsAllowed = null, suspended = suspended, admin = admin,
        superAdmin = superAdmin, twoSvProtected = protected, passkeysEnrolled = passkeys, securityKeys = keys,
    )

    private fun fact(
        seat: UUID, signIn: com.licencereclaim.google.SignInState? = null, methods: List<String> = emptyList(), phoneAt: Instant? = null,
        recovery: com.licencereclaim.google.RecoveryState? = null, email: Boolean? = null, phone: Boolean? = null,
    ) = com.licencereclaim.persistence.AdminAccountFact(seat, signIn, methods, phoneAt, recovery, email, phone)

    private fun List<FindingCandidate>.of(kind: FindingKind) = filter { it.kind == kind }

    @Test
    fun `an admin with both key counts known zero is ADMIN_NO_PASSKEY, and an admin without 2SV only NO_2SV`() {
        val base = inputs(emptyList()).copy(hygieneFetched = true, strengthRead = true)
        val found = FindingProducers.produce(base.copy(hygiene = listOf(strength(a, 0, 0, superAdmin = true, protected = true), strength(b, 0, 0, twoSv = false, protected = false))))
        val f = found.of(FindingKind.ADMIN_NO_PASSKEY).single()
        assertThat(f.subjectId).isEqualTo(a)
        assertThat(f.subjectType).isEqualTo(SubjectType.SEAT)
        assertThat(f.monthlyMinor).isNull()
        assertThat(f.details).containsEntry("superAdmin", true).containsEntry("twoSvProtected", true).doesNotContainKey("phoneCodeOn")
        assertThat(found.filter { it.subjectId == b }.map { it.kind }).describedAs("one card for one account: the more serious one")
            .contains(FindingKind.NO_2SV).doesNotContain(FindingKind.ADMIN_NO_PASSKEY)
        assertThat(FindingKind.HYGIENE_KINDS).contains(FindingKind.ADMIN_NO_PASSKEY)
    }

    @Test
    fun `a key enrolled, an unknown count, an ordinary account, a suspended admin or an unread strength read is no ADMIN_NO_PASSKEY`() {
        val base = inputs(emptyList()).copy(hygieneFetched = true, strengthRead = true)
        val rows = listOf(
            strength(a, 1, 0), strength(b, 0, 2), strength(c, null, 0),
            strength(UUID.randomUUID(), 0, null), strength(UUID.randomUUID(), 0, 0, admin = false), strength(UUID.randomUUID(), 0, 0, suspended = true),
            strength(UUID.randomUUID(), 0, 0, admin = null),
        )
        assertThat(FindingProducers.produce(base.copy(hygiene = rows)).of(FindingKind.ADMIN_NO_PASSKEY)).isEmpty()
        assertThat(FindingProducers.produce(base.copy(hygiene = listOf(strength(a, 0, 0)), strengthRead = false)).of(FindingKind.ADMIN_NO_PASSKEY))
            .describedAs("Google refused the keys: no claim").isEmpty()
        assertThat(FindingProducers.produce(base.copy(hygiene = listOf(strength(a, 0, 0)), hygieneFetched = false)).of(FindingKind.ADMIN_NO_PASSKEY)).isEmpty()
    }

    @Test
    fun `an admin Google says 2SV does not protect is no ADMIN_NO_PASSKEY, and is known either way`() {
        // Ruling 474: the admin table already says "Not protected by 2-step verification" for this account; a passkey card on
        // top would say its second step "can be phished" when Google says it has none that protects it.
        val base = inputs(emptyList()).copy(hygieneFetched = true, strengthRead = true)
        val rows = listOf(strength(a, 0, 0, twoSv = true, protected = false), strength(b, null, null, twoSv = true, protected = false))
        assertThat(FindingProducers.produce(base.copy(hygiene = rows)).of(FindingKind.ADMIN_NO_PASSKEY)).isEmpty()
        assertThat(FindingProducers.strengthUnknownSeats(rows)).describedAs("not protected is a known answer: an open finding resolves").isEmpty()
        assertThat(FindingProducers.produce(base.copy(hygiene = listOf(strength(a, 0, 0, protected = null)))).of(FindingKind.ADMIN_NO_PASSKEY))
            .describedAs("protection unknown, 2SV enrolled: the counts still decide").hasSize(1)
    }

    @Test
    fun `the seats whose passkey finding cannot be judged keep it open, narrowly`() {
        val d = UUID.randomUUID()
        val e = UUID.randomUUID()
        val rows = listOf(
            strength(a, null, 0), strength(b, 0, null), strength(c, null, null, admin = null),
            strength(d, 1, null), strength(e, 0, 0),
            strength(UUID.randomUUID(), null, null, admin = false), strength(UUID.randomUUID(), null, null, twoSv = false),
            strength(UUID.randomUUID(), null, null, suspended = true),
        )
        assertThat(FindingProducers.strengthUnknownSeats(rows)).describedAs("a known key, both zeros, an ordinary account, no 2SV or a suspended one are known")
            .containsExactlyInAnyOrder(a, b, c)
        assertThat(FindingInputsLoader.unavailableKinds(true, true, null, null, strengthRead = false)).contains(FindingKind.ADMIN_NO_PASSKEY)
        assertThat(FindingInputsLoader.unavailableKinds(true, true, null, null, strengthRead = true)).doesNotContain(FindingKind.ADMIN_NO_PASSKEY)
    }

    @Test
    fun `the passkey finding says when a phone code was last used, in the tenant's day, only from a read sign-in log`() {
        val phoneAt = Instant.parse("2026-11-01T23:30:00Z")
        val base = inputs(emptyList()).copy(hygieneFetched = true, strengthRead = true, hygiene = listOf(strength(a, 0, 0)), zone = java.time.ZoneId.of("Europe/Berlin"), adminAccountFetched = true)
        fun phoneOn(state: com.licencereclaim.google.SignInState?) =
            FindingProducers.produce(base.copy(adminFacts = mapOf(a to fact(a, state, listOf("idv_preregistered_phone"), phoneAt)))).of(FindingKind.ADMIN_NO_PASSKEY).single().details["phoneCodeOn"]
        assertThat(phoneOn(com.licencereclaim.google.SignInState.READ)).isEqualTo("2026-11-02")
        assertThat(phoneOn(com.licencereclaim.google.SignInState.PARTIAL)).isEqualTo("2026-11-02")
        assertThat(phoneOn(com.licencereclaim.google.SignInState.UNREAD)).isNull()
        assertThat(FindingProducers.produce(base).of(FindingKind.ADMIN_NO_PASSKEY).single().details).describedAs("no fact: the finding stands on the counts").doesNotContainKey("phoneCodeOn")
    }

    @Test
    fun `a super admin with neither recovery email nor phone is one finding, and one of them set is none`() {
        val base = inputs(emptyList()).copy(adminAccountFetched = true)
        val read = com.licencereclaim.google.RecoveryState.READ
        val found = FindingProducers.produce(base.copy(adminFacts = mapOf(
            a to fact(a, recovery = read, email = false, phone = false),
            b to fact(b, recovery = read, email = true, phone = false),
            c to fact(c, recovery = read, email = false, phone = true),
        ))).of(FindingKind.SUPER_ADMIN_NO_RECOVERY)
        assertThat(found.map { it.subjectId }).containsExactly(a)
        assertThat(found.single().subjectType).isEqualTo(SubjectType.SEAT)
        assertThat(found.single().monthlyMinor).isNull()
        val unread = FindingProducers.produce(base.copy(adminFacts = mapOf(a to fact(a, recovery = com.licencereclaim.google.RecoveryState.UNREAD))))
        assertThat(unread.of(FindingKind.SUPER_ADMIN_NO_RECOVERY)).isEmpty()
        assertThat(FindingProducers.produce(base.copy(adminAccountFetched = false, adminFacts = mapOf(a to fact(a, recovery = read, email = false, phone = false))))
            .of(FindingKind.SUPER_ADMIN_NO_RECOVERY)).describedAs("a stage that did not run claims nothing").isEmpty()
    }

    @Test
    fun `a super admin whose recovery was not read keeps an open finding open`() {
        val read = com.licencereclaim.google.RecoveryState.READ
        val d = UUID.randomUUID()
        val e = UUID.randomUUID()
        val hygiene = listOf(
            strength(a, 0, 0, superAdmin = true), strength(b, 0, 0, superAdmin = true), strength(c, 0, 0, superAdmin = null),
            strength(d, 0, 0, superAdmin = true), strength(e, 0, 0, superAdmin = false), strength(UUID.randomUUID(), 0, 0, superAdmin = true, suspended = true),
        )
        val facts = mapOf(
            a to fact(a, recovery = com.licencereclaim.google.RecoveryState.UNREAD),
            d to fact(d, recovery = read, email = true, phone = true),
        )
        assertThat(FindingProducers.recoveryUnknownSeats(hygiene, facts)).describedAs("unread, over the cap, or a flag unknown")
            .containsExactlyInAnyOrder(a, b, c)
        assertThat(FindingInputsLoader.unavailableKinds(true, true, null, null, adminAccountFetched = false)).contains(FindingKind.SUPER_ADMIN_NO_RECOVERY)
        assertThat(FindingInputsLoader.unavailableKinds(false, true, null, null, adminAccountFetched = true)).describedAs("no Directory flags to tell who is a super admin")
            .contains(FindingKind.SUPER_ADMIN_NO_RECOVERY)
        assertThat(FindingInputsLoader.unavailableKinds(true, true, null, null, adminAccountFetched = true)).doesNotContain(FindingKind.SUPER_ADMIN_NO_RECOVERY)
    }

    private fun dns(
        mx: com.licencereclaim.dns.MxStatus = com.licencereclaim.dns.MxStatus.GOOGLE,
        spf: com.licencereclaim.dns.SpfStatus = com.licencereclaim.dns.SpfStatus.GOOGLE,
        dmarc: com.licencereclaim.dns.DmarcStatus = com.licencereclaim.dns.DmarcStatus.ENFORCED,
        dkim: com.licencereclaim.dns.DkimStatus = com.licencereclaim.dns.DkimStatus.FOUND,
        fetched: Boolean = true, details: Map<String, Any?> = emptyMap(),
    ) = com.licencereclaim.persistence.MailDnsRecord("example.com", fetched, if (fetched) null else "MAIL_DNS_STAGE_ERROR", scanned,
        mx.takeIf { fetched }, spf.takeIf { fetched }, dmarc.takeIf { fetched }, "reject".takeIf { dmarc == com.licencereclaim.dns.DmarcStatus.ENFORCED }, "example.com", dkim.takeIf { fetched }, details)

    @Test
    fun `a mail DNS gap is one domain finding with its gaps in order`() {
        val found = FindingProducers.produce(inputs(emptyList()).copy(mailDns = dns(
            mx = com.licencereclaim.dns.MxStatus.NONE, spf = com.licencereclaim.dns.SpfStatus.MULTIPLE, dmarc = com.licencereclaim.dns.DmarcStatus.NONE,
            dkim = com.licencereclaim.dns.DkimStatus.NOT_AT_DEFAULT, details = mapOf("spfCount" to 2),
        ))).of(FindingKind.MAIL_DNS_GAP).single()
        assertThat(found.subjectType).isEqualTo(SubjectType.DOMAIN)
        assertThat(found.subjectId).isNull()
        assertThat(found.monthlyMinor).isNull()
        assertThat(found.details["gaps"]).isEqualTo(listOf("MX_NONE", "SPF_MULTIPLE", "DMARC_NONE"))
        assertThat(found.details).containsEntry("mx", "NONE").containsEntry("spf", "MULTIPLE").containsEntry("dmarc", "NONE").containsEntry("dkim", "NOT_AT_DEFAULT")
            .containsEntry("domain", "example.com").containsEntry("spfCount", 2).containsKey("dmarcPolicy").containsKey("dmarcFoundAt")
    }

    private fun openGap(details: Map<String, Any?>) = Finding(
        java.util.UUID.randomUUID(), java.util.UUID.randomUUID(), FindingKind.MAIL_DNS_GAP, SubjectType.DOMAIN, null, null,
        FindingKey.of(FindingKind.MAIL_DNS_GAP, null, null), null, null, null, com.licencereclaim.dormancy.Confidence.HIGH, details,
        Instant.parse("2026-10-01T00:00:00Z"), Instant.parse("2026-10-29T09:00:00Z"), java.util.UUID.randomUUID(), java.util.UUID.randomUUID(),
        null, null, AdminState.OPEN, null, null,
    )

    @Test
    fun `a gap this look could not answer is carried with its last sighting, a fixed one goes, and each current one is dated this scan`() {
        val open = openGap(mapOf("domain" to "example.com", "gaps" to listOf("SPF_MULTIPLE", "DMARC_NONE"), "gapsSeenOn" to mapOf("SPF_MULTIPLE" to "2026-10-29", "DMARC_NONE" to "2026-10-22")))
        val found = FindingProducers.produce(inputs(emptyList()).copy(scannedAt = scanned, openMailDnsGap = open, mailDns = dns(
            mx = com.licencereclaim.dns.MxStatus.NONE, spf = com.licencereclaim.dns.SpfStatus.GOOGLE, dmarc = com.licencereclaim.dns.DmarcStatus.UNKNOWN,
        ))).of(FindingKind.MAIL_DNS_GAP).single()
        assertThat(found.details["gaps"]).describedAs("this look's own gaps only").isEqualTo(listOf("MX_NONE"))
        assertThat(found.details["gapsUnknown"]).describedAs("DMARC unanswered: carried; SPF answered without the gap: gone").isEqualTo(listOf("DMARC_NONE"))
        assertThat(found.details["gapsSeenOn"]).isEqualTo(mapOf("MX_NONE" to "2026-11-05", "DMARC_NONE" to "2026-10-22"))

        val noDate = openGap(mapOf("domain" to "example.com", "gaps" to listOf("DMARC_NONE")))
        val fallback = FindingProducers.produce(inputs(emptyList()).copy(scannedAt = scanned, openMailDnsGap = noDate, mailDns = dns(
            spf = com.licencereclaim.dns.SpfStatus.NONE, dmarc = com.licencereclaim.dns.DmarcStatus.UNKNOWN,
        ))).of(FindingKind.MAIL_DNS_GAP).single()
        assertThat(fallback.details["gapsSeenOn"]).describedAs("an older finding's date is its last sighting")
            .isEqualTo(mapOf("SPF_NONE" to "2026-11-05", "DMARC_NONE" to "2026-10-29"))
        val first = FindingProducers.produce(inputs(emptyList()).copy(scannedAt = scanned, mailDns = dns(spf = com.licencereclaim.dns.SpfStatus.NONE)))
            .of(FindingKind.MAIL_DNS_GAP).single()
        assertThat(first.details).doesNotContainKey("gapsUnknown").containsEntry("gapsSeenOn", mapOf("SPF_NONE" to "2026-11-05"))
    }

    @Test
    fun `only a definite failure is a mail DNS gap, and only a clean, fully answered look resolves one`() {
        fun gap(r: com.licencereclaim.persistence.MailDnsRecord?) = FindingProducers.produce(inputs(emptyList()).copy(mailDns = r)).of(FindingKind.MAIL_DNS_GAP)
        assertThat(gap(dns())).isEmpty()
        assertThat(gap(dns(mx = com.licencereclaim.dns.MxStatus.OTHER, spf = com.licencereclaim.dns.SpfStatus.NOT_DIRECT, dmarc = com.licencereclaim.dns.DmarcStatus.MONITOR, dkim = com.licencereclaim.dns.DkimStatus.NOT_AT_DEFAULT)))
            .describedAs("a filter, an include, p=none and another selector are shown, not gaps").isEmpty()
        assertThat(gap(dns(mx = com.licencereclaim.dns.MxStatus.UNKNOWN, spf = com.licencereclaim.dns.SpfStatus.UNKNOWN, dmarc = com.licencereclaim.dns.DmarcStatus.UNKNOWN))).isEmpty()
        assertThat(gap(dns(spf = com.licencereclaim.dns.SpfStatus.PASS_ALL, dmarc = com.licencereclaim.dns.DmarcStatus.UNKNOWN))).describedAs("a gap found beside an unknown is still found").hasSize(1)
        assertThat(gap(dns(fetched = false))).isEmpty()
        assertThat(gap(null)).isEmpty()

        fun unavailable(r: com.licencereclaim.persistence.MailDnsRecord?) = FindingInputsLoader.unavailableKinds(true, true, null, null, mailDnsUnavailable = FindingProducers.mailDnsUnavailable(r))
        assertThat(unavailable(dns())).describedAs("clean and all known: resolves").doesNotContain(FindingKind.MAIL_DNS_GAP)
        assertThat(unavailable(dns(dkim = com.licencereclaim.dns.DkimStatus.UNKNOWN))).describedAs("DKIM is never a gap, so its unknown does not hold one open").doesNotContain(FindingKind.MAIL_DNS_GAP)
        assertThat(unavailable(dns(dmarc = com.licencereclaim.dns.DmarcStatus.UNKNOWN))).describedAs("no gap but something unknown: stays open").contains(FindingKind.MAIL_DNS_GAP)
        assertThat(unavailable(dns(mx = com.licencereclaim.dns.MxStatus.UNKNOWN))).contains(FindingKind.MAIL_DNS_GAP)
        assertThat(unavailable(dns(spf = com.licencereclaim.dns.SpfStatus.UNKNOWN))).contains(FindingKind.MAIL_DNS_GAP)
        assertThat(unavailable(dns(fetched = false))).contains(FindingKind.MAIL_DNS_GAP)
        assertThat(unavailable(null)).describedAs("no row: the stage did not record").contains(FindingKind.MAIL_DNS_GAP)
        assertThat(unavailable(dns(spf = com.licencereclaim.dns.SpfStatus.NONE, dmarc = com.licencereclaim.dns.DmarcStatus.UNKNOWN))).describedAs("a gap is produced, so the finding is matched, not held")
            .doesNotContain(FindingKind.MAIL_DNS_GAP)
    }
}
