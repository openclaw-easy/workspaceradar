package com.licencereclaim.api

import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.ProposalKey
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.api.dto.DriveOwnerDto
import com.licencereclaim.api.dto.DriveSharingDto
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.drive.DriveSharingState
import com.licencereclaim.drive.DriveSharingView
import com.licencereclaim.persistence.DriveSharingRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.TenantRepository
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.util.UUID

/**
 * Drive sharing spec §5: one scan's Drive read, for Security. The Security screen's entitlement, as the hygiene view: 401 without a
 * session, 404 for another tenant's scan, 409 on a FAILED one. With `DRIVE_SHARING_ENABLED` off, `{state: OFF}` and nothing else
 * (spec §7.2). Stored rows only; nothing here calls Google. Rows only for a READ or PARTIAL read.
 */
@RestController
class DriveSharingController(
    private val tenants: TenantRepository,
    private val jobs: ScanJobRepository,
    private val repo: DriveSharingRepository,
    private val seats: SeatRepository,
    private val results: ScanResultRepository,
    private val findings: FindingRepository,
    private val proposals: ProposalRepository,
    private val gates: FeatureGates,
    private val clock: Clock = Clock.systemUTC(),
) {
    @GetMapping("/api/v1/scans/{jobId}/drive-sharing")
    fun driveSharing(@PathVariable jobId: UUID, http: HttpServletRequest): ResponseEntity<DriveSharingDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val job = jobs.find(tenantId, jobId) ?: return ResponseEntity.notFound().build()
        if (job.status == ScanStatus.FAILED) throw ScanFailedException(job.id, job.errorCode)
        if (!gates.driveSharing(tenant)) return ResponseEntity.ok(DriveSharingDto(DriveSharingState.OFF))

        val finished = job.status == ScanStatus.COMPLETE || job.status == ScanStatus.PARTIAL
        val scan = if (finished) repo.scan(tenantId, jobId) else null
        val state = DriveSharingView.state(scan, finished, enabled = true)
        val zone = tenant.timeZone
        val read = state == DriveSharingState.READ || state == DriveSharingState.PARTIAL
        val rows = if (read) repo.owners(tenantId, jobId) else emptyList()
        val emails = if (rows.any { it.seatId != null }) seats.emails(tenantId) else emptyMap()
        val now = clock.instant()
        val reviews = if (rows.any { it.seatId != null }) {
            proposals.open(tenantId, now, now.atZone(zone).toLocalDate()).filter { it.kind == ProposalKind.REVIEW }.associateBy { it.key }
        } else emptyMap()
        val skuNames = if (read && scan!!.coverage.values.any { it != com.licencereclaim.persistence.SkuCoverage.LOGGED }) {
            results.skuNames(tenantId, jobId)
        } else emptyMap()
        // Spec §5: the settings line only while the security reads show the settings finding (ruling 542 hides it otherwise).
        val settingsOpen = read && gates.securityReads(tenant) && findings.openOfKind(tenantId, FindingKind.SETTING_DRIVE_PUBLIC_LINKS).isNotEmpty()
        return ResponseEntity.ok(
            DriveSharingDto(
                state = state,
                windowStart = scan?.takeIf { read }?.windowStart?.atZone(zone)?.toLocalDate(),
                rows = DriveSharingView.ordered(rows, emails).map { r ->
                    DriveOwnerDto(
                        kind = r.kind, seatId = r.seatId, email = r.seatId?.let(emails::get), publicFiles = r.publicFiles, publishedFiles = r.publishedFiles,
                        linkFiles = r.linkFiles, outsideFiles = r.outsideFiles, viaFolder = r.viaFolder, folders = r.folders, restrictedAgain = r.restrictedAgain,
                        outsideMembers = r.outsideMembers, outsideFileDomains = r.outsideFileDomains, moreFileDomains = r.moreFileDomains, memberDomains = r.memberDomains,
                        moreMemberDomains = r.moreMemberDomains, openFiles = r.openFiles, openViaFolder = r.openViaFolder, openFolders = r.openFolders,
                        firstOn = r.firstAt.atZone(zone).toLocalDate(), lastOn = r.lastAt.atZone(zone).toLocalDate(),
                        reviewId = r.seatId?.let { reviews[ProposalKey.of(ProposalKind.REVIEW, it, null, FindingKind.DRIVE_FILES_PUBLIC)]?.id },
                    )
                },
                partialKinds = if (state == DriveSharingState.PARTIAL) DriveSharingView.partialKinds(scan) else emptyList(),
                notCovered = if (read) DriveSharingView.notCovered(scan, skuNames) else emptyList(),
                unreadCoverage = if (read) DriveSharingView.unchecked(scan, skuNames) else emptyList(),
                noSignal = if (read) DriveSharingView.noSignal(scan, skuNames) else emptyList(),
                uncoveredAccounts = if (read) DriveSharingView.uncovered(scan) else 0,
                refusedReason = if (state == DriveSharingState.REFUSED) DriveSharingView.refusedReason(scan) else null,
                settingsDriveOpen = settingsOpen,
            ),
        )
    }
}
