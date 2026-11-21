package com.licencereclaim.api

import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.ProposalKey
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.api.dto.MobileDeviceCountsDto
import com.licencereclaim.api.dto.MobileDeviceDto
import com.licencereclaim.api.dto.MobileDevicesDto
import com.licencereclaim.api.dto.MobileDevicesState
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.google.DeviceCompromised
import com.licencereclaim.google.DeviceEncryption
import com.licencereclaim.google.DeviceStatus
import com.licencereclaim.google.MobileDeviceRead
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.DeviceAccountState
import com.licencereclaim.persistence.MobileDeviceRepository
import com.licencereclaim.persistence.MobileDeviceRow
import com.licencereclaim.persistence.MobileDeviceScanRecord
import com.licencereclaim.persistence.MobileDeviceScanStatus
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.TenantRepository
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.Duration
import java.util.UUID

/**
 * Mobile devices spec §6: one scan's device read, for Security's "Phones and tablets". 401 without a session, 404 for another
 * tenant's scan, 409 on a FAILED one; `{state: OFF}` with the gate off (ruling 1001). Stored rows only; nothing here calls Google.
 * Rows only for a READ or PARTIAL read, shown even if the scope was removed since (they were true at the read).
 */
@RestController
class MobileDevicesController(
    private val tenants: TenantRepository,
    private val jobs: ScanJobRepository,
    private val repo: MobileDeviceRepository,
    private val seats: SeatRepository,
    private val proposals: ProposalRepository,
    private val credentials: CredentialRepository,
    private val gates: FeatureGates,
    private val clock: Clock = Clock.systemUTC(),
) {
    @GetMapping("/api/v1/scans/{jobId}/mobile-devices")
    fun mobileDevices(@PathVariable jobId: UUID, http: HttpServletRequest): ResponseEntity<MobileDevicesDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val job = jobs.find(tenantId, jobId) ?: return ResponseEntity.notFound().build()
        if (job.status == ScanStatus.FAILED) throw ScanFailedException(job.id, job.errorCode)
        if (!gates.mobileDevices(tenant)) return ResponseEntity.ok(MobileDevicesDto(MobileDevicesState.OFF))

        val held = OAuthScopes.holds(credentials.grantedScopes(tenantId), OAuthScopes.DEVICES_READ)
        val finished = job.status == ScanStatus.COMPLETE || job.status == ScanStatus.PARTIAL
        val scan = if (finished) repo.scan(tenantId, jobId) else null
        val zone = tenant.timeZone
        val state = state(scan, finished, held)
        // Review M-4 (ruling 1031): Google's PERMISSION_DENIED offers the grant again even when Radar's record says the scope is held.
        val permissionDenied = state == MobileDevicesState.REFUSED && scan?.reason == MobileDeviceRead.PERMISSION_DENIED
        val grant = GRANT_URL.takeIf { (!held && (state == MobileDevicesState.OFFER || state == MobileDevicesState.REFUSED)) || permissionDenied }
        if (state != MobileDevicesState.READ && state != MobileDevicesState.PARTIAL) {
            return ResponseEntity.ok(
                MobileDevicesDto(
                    state, grant, readOn = scan?.takeIf { state == MobileDevicesState.REFUSED || state == MobileDevicesState.FAILED }?.readAt?.atZone(zone)?.toLocalDate(),
                    reason = scan?.reason?.takeIf { state == MobileDevicesState.REFUSED || state == MobileDevicesState.FAILED },
                ),
            )
        }
        val read = scan!!
        val rows = repo.devices(tenantId, jobId)
        val emails = if (rows.isEmpty()) emptyMap() else seats.emails(tenantId)
        val now = clock.instant()
        val reviews = if (rows.isEmpty()) emptyMap() else {
            proposals.open(tenantId, now, now.atZone(zone).toLocalDate()).filter { it.kind == ProposalKind.REVIEW }.associateBy { it.key }
        }
        fun stale(r: MobileDeviceRow) = isStale(r, read)
        val listed = rows.map { r ->
            // Review N-4: a seat's review sits only on the rows its finding counts, not on a healthy second phone.
            val about = when {
                onLeaver(r) -> FindingKind.DEVICE_ON_LEAVER
                countedCompromised(r) -> FindingKind.DEVICE_COMPROMISED
                else -> null
            }
            val review = about?.let { reviews[ProposalKey.of(ProposalKind.REVIEW, r.seatId, null, it)] }
            MobileDeviceDto(
                seatId = r.seatId.toString(), email = emails[r.seatId], accountState = r.accountState, type = r.type, model = r.model,
                os = r.os, status = r.status, lastSyncOn = r.lastSyncAt?.atZone(zone)?.toLocalDate(), compromised = r.compromised,
                encryption = r.encryption, stale = stale(r), onLeaver = onLeaver(r), reviewId = review?.id?.toString(),
            )
        }.sortedWith(ORDER)
        val counts = MobileDeviceCountsDto(
            devices = rows.size,
            devicesSeen = read.devicesSeen,
            people = rows.map { it.seatId }.distinct().size,
            onLeavers = rows.count(::onLeaver),
            compromised = rows.count { it.compromised == DeviceCompromised.COMPROMISED },
            pending = rows.count { it.status == DeviceStatus.PENDING },
            stale = rows.count(::stale),
            notEncrypted = rows.count { it.encryption == DeviceEncryption.NOT_ENCRYPTED },
            unmatched = read.unmatchedDevices,
            atLeast = read.status == MobileDeviceScanStatus.PARTIAL,
        )
        return ResponseEntity.ok(
            MobileDevicesDto(state, readOn = read.readAt.atZone(zone).toLocalDate(), reason = read.reason?.takeIf { read.status == MobileDeviceScanStatus.PARTIAL }, counts = counts, devices = listed),
        )
    }

    companion object {
        const val GRANT_URL = "/oauth2/grant?feature=DEVICES_READ&return=%2Fsecurity%3Fgrant%3DDEVICES_READ%23phones"

        /** Spec §6: what one scan's read lets the section say, given whether the scope is held now. */
        fun state(scan: MobileDeviceScanRecord?, finished: Boolean, held: Boolean): MobileDevicesState = when {
            // A running scan without the scope will read nothing: the offer is what helps, not a wait.
            !finished && !held -> MobileDevicesState.OFFER
            !finished -> MobileDevicesState.PENDING
            scan?.status == MobileDeviceScanStatus.READ -> MobileDevicesState.READ
            scan?.status == MobileDeviceScanStatus.PARTIAL -> MobileDevicesState.PARTIAL
            scan?.status == MobileDeviceScanStatus.REFUSED -> MobileDevicesState.REFUSED
            !held -> MobileDevicesState.OFFER
            scan?.status == MobileDeviceScanStatus.FAILED -> MobileDevicesState.FAILED
            else -> MobileDevicesState.WAITING
        }

        /** The finding's own predicate (ruling 1012): a leaver's device of known status, not wiped or being wiped. */
        fun onLeaver(r: MobileDeviceRow): Boolean =
            r.accountState != DeviceAccountState.ACTIVE && r.status !in setOf(DeviceStatus.WIPING, DeviceStatus.WIPED, DeviceStatus.UNKNOWN)

        /** The compromised finding's own predicate (ruling 1013): an active seat's device Google calls compromised, of known status, not wiped. */
        fun countedCompromised(r: MobileDeviceRow): Boolean =
            r.accountState == DeviceAccountState.ACTIVE && r.compromised == DeviceCompromised.COMPROMISED &&
                r.status !in setOf(DeviceStatus.WIPING, DeviceStatus.WIPED, DeviceStatus.UNKNOWN)

        /** Ruling 1027: a last sync older than 90 days at the read; no last sync is not known, never stale. */
        fun isStale(r: MobileDeviceRow, scan: MobileDeviceScanRecord): Boolean =
            r.lastSyncAt?.isBefore(scan.readAt.minus(Duration.ofDays(MobileDeviceRead.STALE_DAYS))) == true

        /** Leavers' devices first, then compromised, waiting, stale; then by address and the newest sync. */
        val ORDER: Comparator<MobileDeviceDto> = compareBy<MobileDeviceDto>(
            { !it.onLeaver }, { it.compromised != DeviceCompromised.COMPROMISED }, { it.status != DeviceStatus.PENDING }, { !it.stale },
            { it.email ?: "￿" },
        ).thenByDescending { it.lastSyncOn }
    }
}
