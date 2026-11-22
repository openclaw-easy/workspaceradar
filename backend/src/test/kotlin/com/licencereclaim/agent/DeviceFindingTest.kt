package com.licencereclaim.agent

import com.licencereclaim.google.DeviceCompromised
import com.licencereclaim.google.DeviceEncryption
import com.licencereclaim.google.DeviceStatus
import com.licencereclaim.google.DeviceType
import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.DeviceAccountState
import com.licencereclaim.persistence.MobileDeviceRow
import com.licencereclaim.persistence.MobileDeviceScanRecord
import com.licencereclaim.persistence.MobileDeviceScanStatus
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** Mobile devices spec §5, rulings 1009, 1012-1016: the two device findings, what never raises them, and their reviews. */
class DeviceFindingTest {
    private val leaver = UUID.fromString("00000000-0000-0000-0000-00000000000a")
    private val active = UUID.fromString("00000000-0000-0000-0000-00000000000b")
    private val archived = UUID.fromString("00000000-0000-0000-0000-00000000000c")
    private val readAt = Instant.parse("2026-11-21T08:00:00Z")
    private val berlin = ZoneId.of("Europe/Berlin")

    private fun scan(status: MobileDeviceScanStatus = MobileDeviceScanStatus.READ) = MobileDeviceScanRecord(status, null, readAt, 1, 1, 0)

    private fun row(
        seat: UUID, state: DeviceAccountState, status: DeviceStatus = DeviceStatus.APPROVED, compromised: DeviceCompromised = DeviceCompromised.NOT_COMPROMISED,
        model: String? = "Pixel 8", lastSync: Instant? = Instant.parse("2026-11-17T23:30:00Z"),
    ) = MobileDeviceRow(seat, state, DeviceType.ANDROID, model, "Android 15", status, lastSync, compromised, DeviceEncryption.ENCRYPTED)

    private fun inputs(scan: MobileDeviceScanRecord?, rows: List<MobileDeviceRow>) = FindingInputs(
        currency = Currency.EUR, verdicts = emptyList(), savingsLines = emptyList(), activePricedLines = emptyList(), neverUsedSeatSkus = emptyMap(),
        atRiskBeforeRenewalSeatIds = emptySet(), unusedAiAddons = emptyList(), hygiene = emptyList(), hygieneFetched = false, forwardingBySeat = emptyMap(),
        sharedMailboxSeats = emptyList(), editionOversized = null, unassigned = null, currentSeatIds = emptySet(), previousSeatIds = null,
        releasedLicenceValueBySeat = emptyMap(), previousAdminSeatIds = null, previousForwardingSeatIds = null, unavailableKinds = emptySet(),
        zone = berlin, devices = scan, deviceRows = rows,
    )

    private fun found(i: FindingInputs) = FindingProducers.produce(i).filter { it.kind in FindingKind.DEVICE_KINDS }

    @Test
    fun `a leaver's device not wiped raises DEVICE_ON_LEAVER with its count, models and the latest sync in the tenant's zone`() {
        val f = found(inputs(scan(), listOf(
            row(leaver, DeviceAccountState.SUSPENDED),
            row(leaver, DeviceAccountState.SUSPENDED, model = "iPad", lastSync = Instant.parse("2026-11-01T10:00:00Z"), status = DeviceStatus.BLOCKED),
            row(leaver, DeviceAccountState.SUSPENDED, status = DeviceStatus.WIPED, model = "Old phone"),
        )))
        val c = f.single()
        assertThat(c.kind).isEqualTo(FindingKind.DEVICE_ON_LEAVER)
        assertThat(c.subjectId).isEqualTo(leaver)
        assertThat(c.monthlyMinor).isNull()
        assertThat(c.details).containsEntry("devices", 2).containsEntry("models", listOf("Pixel 8", "iPad"))
            .containsEntry("lastSyncOn", "2026-11-18").containsEntry("state", "SUSPENDED").containsEntry("atLeast", false)
    }

    @Test
    fun `an archived leaver counts, a wiped, wiping or unknown-status device never raises, an active seat never raises the leaver kind`() {
        val f = found(inputs(scan(), listOf(
            row(archived, DeviceAccountState.ARCHIVED, status = DeviceStatus.PENDING),
            row(leaver, DeviceAccountState.SUSPENDED, status = DeviceStatus.WIPING),
            row(leaver, DeviceAccountState.SUSPENDED, status = DeviceStatus.UNKNOWN),
            row(active, DeviceAccountState.ACTIVE),
        )))
        assertThat(f.map { it.kind to it.subjectId }).containsExactly(FindingKind.DEVICE_ON_LEAVER to archived)
        assertThat(f.single().details["state"]).isEqualTo("ARCHIVED")
    }

    @Test
    fun `a compromised device on an active seat raises DEVICE_COMPROMISED, not when unknown, not when wiped, and a leaver's is the leaver finding`() {
        val f = found(inputs(scan(), listOf(
            row(active, DeviceAccountState.ACTIVE, compromised = DeviceCompromised.COMPROMISED),
            row(active, DeviceAccountState.ACTIVE, compromised = DeviceCompromised.UNKNOWN),
            row(archived, DeviceAccountState.ACTIVE, compromised = DeviceCompromised.COMPROMISED, status = DeviceStatus.WIPED),
            row(leaver, DeviceAccountState.SUSPENDED, compromised = DeviceCompromised.COMPROMISED),
        )))
        assertThat(f.map { it.kind to it.subjectId }).containsExactlyInAnyOrder(FindingKind.DEVICE_COMPROMISED to active, FindingKind.DEVICE_ON_LEAVER to leaver)
        assertThat(f.single { it.kind == FindingKind.DEVICE_COMPROMISED }.details["devices"]).isEqualTo(1)
    }

    @Test
    fun `ruling 1016 - no row, not granted, refused or failed raises nothing and cannot resolve, a partial read raises with at least`() {
        val rows = listOf(row(leaver, DeviceAccountState.SUSPENDED))
        assertThat(found(inputs(null, rows))).isEmpty()
        for (s in listOf(MobileDeviceScanStatus.NOT_GRANTED, MobileDeviceScanStatus.REFUSED, MobileDeviceScanStatus.FAILED)) {
            assertThat(found(inputs(scan(s), rows))).describedAs("$s").isEmpty()
            assertThat(FindingProducers.devicesUnavailable(scan(s))).describedAs("$s").isTrue()
        }
        assertThat(FindingProducers.devicesUnavailable(null)).isTrue()
        assertThat(FindingProducers.devicesUnavailable(scan(MobileDeviceScanStatus.PARTIAL))).isTrue()
        assertThat(FindingProducers.devicesUnavailable(scan())).isFalse()
        // Ruling 1008: a full read that lists nothing (mobile management off empties the list) cannot resolve either.
        assertThat(FindingProducers.devicesUnavailable(scan().copy(devicesSeen = 0))).isTrue()
        // Review I-1 (ruling 1029): devices listed, none matched a seat (no `email`, or only outside addresses): nobody's were seen.
        assertThat(FindingProducers.devicesUnavailable(scan().copy(devicesSeen = 3, unmatchedDevices = 3))).isTrue()
        assertThat(FindingProducers.devicesUnavailable(scan().copy(devicesSeen = 3, unmatchedDevices = 2))).isFalse()
        assertThat(found(inputs(scan(MobileDeviceScanStatus.PARTIAL), rows)).single().details["atLeast"]).isEqualTo(true)
    }

    private fun finding(c: FindingCandidate, state: AdminState = AdminState.OPEN) = Finding(
        id = UUID.nameUUIDFromBytes(c.key.toByteArray()), tenantId = UUID.randomUUID(), kind = c.kind, subjectType = c.subjectType, subjectId = c.subjectId,
        skuId = c.skuId, key = c.key, monthlyMinor = null, currency = null, provenance = null, confidence = c.confidence, details = c.details,
        firstSeenAt = readAt, lastSeenAt = readAt, firstScanJobId = UUID.randomUUID(), lastScanJobId = UUID.randomUUID(), resolvedAt = null,
        resolvedByScanJobId = null, adminState = state, snoozedUntil = null, ignoreReason = null,
    )

    private fun ctx(findings: List<Finding>, on: Boolean = true, raised: Map<String, Set<UUID>> = emptyMap(), ignored: Set<FindingKind> = emptySet()) = ProposalContext(
        findings, PlanType.FLEXIBLE, null, emptySet(), null, emptySet(), ignored, emptySet(), emptySet(), emptySet(), emptySet(), emptySet(),
        emptyMap(), UUID.randomUUID(), LocalDate.of(2026, 11, 21), suspensionsEnabled = false, raisedReviews = raised,
        mobileDevices = on, seatEmails = mapOf(leaver to "lee@x.test", active to "ann@x.test"),
    )

    private val both = found(inputs(scan(), listOf(
        row(leaver, DeviceAccountState.SUSPENDED),
        row(active, DeviceAccountState.ACTIVE, compromised = DeviceCompromised.COMPROMISED, model = "Galaxy S9"),
    ))).map { finding(it) }

    @Test
    fun `ruling 1015 - one review per finding, no figure, no action, linking the device list, saying Radar never wipes`() {
        val cands = ProposalRules.propose(ctx(both))
        assertThat(cands).hasSize(2).allSatisfy {
            assertThat(it.kind).isEqualTo(ProposalKind.REVIEW)
            assertThat(it.monthlyMinor).isNull()
            assertThat(it.reviewUrl).isEqualTo(ProposalRules.CONSOLE_DEVICES)
            assertThat(it.explanation).contains("Radar never wipes or blocks a device.")
        }
        val leaverReview = cands.single { it.subjectId == leaver }
        assertThat(leaverReview.key).isEqualTo(ProposalKey.of(ProposalKind.REVIEW, leaver, null, FindingKind.DEVICE_ON_LEAVER))
        assertThat(leaverReview.explanation).isEqualTo(
            "Google still lists 1 phone or tablet (Pixel 8) for lee@x.test, a suspended account, and the account was not wiped from it. " +
                "It last synced on 18 November 2026. The account no longer syncs, but what the device already holds, such as mail and files, " +
                "stays on it until the account is wiped. In the Admin console, open Devices, then Mobile devices, find the device and choose " +
                "Wipe account if it should not keep work data. Radar never wipes or blocks a device.",
        )
        assertThat(cands.single { it.subjectId == active }.explanation).startsWith("Google reports 1 device (Galaxy S9) of ann@x.test as compromised")
    }

    @Test
    fun `no review with the gate off, for a muted kind, a snoozed finding, a seat without an address, or one raised before`() {
        assertThat(ProposalRules.propose(ctx(both, on = false))).isEmpty()
        assertThat(ProposalRules.propose(ctx(both, ignored = FindingKind.DEVICE_KINDS))).isEmpty()
        assertThat(ProposalRules.propose(ctx(both.map { it.copy(adminState = AdminState.SNOOZED) }))).isEmpty()
        val key = ProposalKey.of(ProposalKind.REVIEW, leaver, null, FindingKind.DEVICE_ON_LEAVER)
        assertThat(ProposalRules.propose(ctx(both, raised = mapOf(key to setOf(both.first { it.subjectId == leaver }.id)))).map { it.subjectId }).containsExactly(active)
        val stranger = both.first().copy(subjectId = UUID.randomUUID())
        assertThat(ProposalRules.deviceReviews(ctx(listOf(stranger)))).isEmpty()
    }

    @Test
    fun `review M-1 (ruling 1030) - a leaver with a device of unknown status cannot resolve`() {
        val unknown = FindingProducers.deviceUnknownSeats(listOf(
            row(leaver, DeviceAccountState.SUSPENDED, status = DeviceStatus.UNKNOWN),
            row(archived, DeviceAccountState.ARCHIVED, status = DeviceStatus.WIPED),
            row(active, DeviceAccountState.ACTIVE, compromised = DeviceCompromised.UNKNOWN),
        ))
        assertThat(unknown[FindingKind.DEVICE_ON_LEAVER]).containsExactly(leaver)
        assertThat(unknown.keys).containsExactly(FindingKind.DEVICE_ON_LEAVER)
    }

    @Test
    fun `re-review R-1 (ruling 1038) - a compromised finding stays open only when the unknown device could be one it counted`() {
        val f = found(inputs(scan(), listOf(row(active, DeviceAccountState.ACTIVE, compromised = DeviceCompromised.COMPROMISED, model = "Galaxy S9"))))
            .single().let { finding(it) }
        fun mayBe(vararg rows: MobileDeviceRow) = FindingProducers.compromisedMayStillBe(f, rows.toList())
        // The rooted Galaxy fixed; the iPhone beside it always "Undetected": the finding can resolve.
        assertThat(mayBe(row(active, DeviceAccountState.ACTIVE, model = "Galaxy S9"), row(active, DeviceAccountState.ACTIVE, compromised = DeviceCompromised.UNKNOWN, model = "iPhone 15"))).isFalse()
        // The Galaxy itself now unknown, by flag or by status: it may still be compromised.
        assertThat(mayBe(row(active, DeviceAccountState.ACTIVE, compromised = DeviceCompromised.UNKNOWN, model = "Galaxy S9"))).isTrue()
        assertThat(mayBe(row(active, DeviceAccountState.ACTIVE, status = DeviceStatus.UNKNOWN, model = "Galaxy S9"))).isTrue()
        // An unknown device with no model could be it.
        assertThat(mayBe(row(active, DeviceAccountState.ACTIVE, compromised = DeviceCompromised.UNKNOWN, model = null))).isTrue()
        // Another seat's unknown device never counts; nothing unknown, nothing held.
        assertThat(mayBe(row(leaver, DeviceAccountState.ACTIVE, compromised = DeviceCompromised.UNKNOWN, model = "Galaxy S9"))).isFalse()
        assertThat(mayBe()).isFalse()
        // A finding that stored no models, or as many as it keeps, may have counted any device.
        assertThat(FindingProducers.compromisedMayStillBe(f.copy(details = f.details + ("models" to emptyList<String>())),
            listOf(row(active, DeviceAccountState.ACTIVE, compromised = DeviceCompromised.UNKNOWN, model = "iPhone 15")))).isTrue()
        assertThat(FindingProducers.compromisedMayStillBe(f.copy(details = f.details + ("models" to listOf("A", "B", "C"))),
            listOf(row(active, DeviceAccountState.ACTIVE, compromised = DeviceCompromised.UNKNOWN, model = "iPhone 15")))).isTrue()
    }

    @Test
    fun `review N-1 - one device on a partial read is still singular`() {
        val one = DeviceFindingDetails(1, emptyList(), null, "SUSPENDED", atLeast = true)
        assertThat(ProposalText.deviceOnLeaver(one, "x@y.test")).startsWith("Google still lists at least 1 phone or tablet for x@y.test")
        assertThat(ProposalText.deviceCompromised(one.copy(state = "ACTIVE"), "x@y.test")).startsWith("Google reports at least 1 device of x@y.test")
    }

    @Test
    fun `several devices, an archived account, a partial read and no sync date are worded as such`() {
        val d = DeviceFindingDetails(3, listOf("A", "B"), null, "ARCHIVED", atLeast = true)
        val text = ProposalText.deviceOnLeaver(d, "x@y.test")
        assertThat(text).startsWith("Google still lists at least 3 phones or tablets (A, B) for x@y.test, an archived account, and the account was not wiped from them.")
            .doesNotContain("last synced")
        val two = ProposalText.deviceCompromised(DeviceFindingDetails(2, emptyList(), LocalDate.of(2026, 11, 2), "ACTIVE", false), "x@y.test")
        assertThat(two).startsWith("Google reports 2 devices of x@y.test as compromised").contains("The latest last synced on 2 November 2026.")
    }

    @Test
    fun `details stored by the finding read back, and malformed ones give no review`() {
        val f = both.first { it.subjectId == leaver }
        assertThat(DeviceFindingDetails.of(f)).isEqualTo(DeviceFindingDetails(1, listOf("Pixel 8"), LocalDate.of(2026, 11, 18), "SUSPENDED", false))
        assertThat(DeviceFindingDetails.of(f.copy(details = mapOf("devices" to 0, "state" to "SUSPENDED")))).isNull()
        assertThat(DeviceFindingDetails.of(f.copy(details = mapOf("devices" to 1)))).isNull()
        assertThat(ProposalRules.deviceReviews(ctx(listOf(f.copy(details = emptyMap()))))).isEmpty()
    }

    @Test
    fun `the device kinds are hidden with the gate off and only then`() {
        assertThat(SettingsVisibility.hiddenKinds(securityReads = true, driveSharing = true, mobileDevices = false, groupsAudit = true)).isEqualTo(FindingKind.DEVICE_KINDS)
        assertThat(SettingsVisibility.hiddenKinds(securityReads = true, driveSharing = true, mobileDevices = true, groupsAudit = true)).isEmpty()
        assertThat(FindingKind.DEVICE_KINDS.none { it.carriesFigure }).isTrue()
    }
}
