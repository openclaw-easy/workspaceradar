package com.licencereclaim.api.dto

import com.licencereclaim.drive.DriveSharingState
import com.licencereclaim.persistence.DriveOwnerKind
import java.time.LocalDate
import java.util.UUID

/**
 * Drive sharing spec §5: `GET /api/v1/scans/{jobId}/drive-sharing`, what Security's "Files shared outside your domain" shows. No field
 * can carry a file's name or id, or a shared drive's name: rows are per owner, counts, outside domains and dates (spec §4.1).
 * [windowStart]: the first day the read covers, in the tenant's zone. [partialKinds]: what a PARTIAL read could not finish, in words.
 * [notCovered]: names of SKUs whose accounts' own files the log shows nothing of (SILENT); [unreadCoverage]: SKUs that could not be
 * checked (UNREAD); [noSignal]: SKUs nobody on whom used Drive in the window (NO_SIGNAL), whose "none seen" has that reason (spec
 * §3.4). [uncoveredAccounts]: accounts on no licence the coverage names, so no "none" (ruling 753). [refusedReason]: Google's
 * status and reason code, never its message. [settingsDriveOpen]: an open
 * `SETTING_DRIVE_PUBLIC_LINKS` finding, shown only with the security reads on.
 */
data class DriveSharingDto(
    val state: DriveSharingState,
    val windowStart: LocalDate? = null,
    val rows: List<DriveOwnerDto> = emptyList(),
    val partialKinds: List<String> = emptyList(),
    val notCovered: List<String> = emptyList(),
    val unreadCoverage: List<String> = emptyList(),
    val noSignal: List<String> = emptyList(),
    val uncoveredAccounts: Int = 0,
    val refusedReason: String? = null,
    val settingsDriveOpen: Boolean = false,
)

/**
 * One owner (spec §5). [email]: the seat's address; for SHARED_DRIVE the address of the seat that changed the sharing, null when
 * that was no seat; null for UNMATCHED. [firstOn], [lastOn]: the earliest and latest counted change, in the tenant's zone.
 * [reviewId]: the open `DRIVE_FILES_PUBLIC` review of the row's seat, if any.
 */
data class DriveOwnerDto(
    val kind: DriveOwnerKind,
    val seatId: UUID?,
    val email: String?,
    val publicFiles: Int,
    val publishedFiles: Int,
    val linkFiles: Int,
    val outsideFiles: Int,
    val viaFolder: Int,
    val folders: Int,
    val restrictedAgain: Int,
    val outsideMembers: Int,
    /** The domains files were shared with (OUTSIDE), at most 10, and how many more. Never a member's domain (ruling 726). */
    val outsideFileDomains: List<String>,
    val moreFileDomains: Int,
    /** The domains of outside people added to shared drives (MEMBER_OUTSIDE), at most 10, and how many more. */
    val memberDomains: List<String>,
    val moreMemberDomains: Int,
    /** Distinct files open to anyone (public, published or link) and not seen restricted again: what the finding tests (ruling 700),
     *  and what turns Security's border red (ruling 738). */
    val openFiles: Int,
    /** `viaFolder` and `folders` over the files open to anyone only (ruling 722). */
    val openViaFolder: Int,
    val openFolders: Int,
    val firstOn: LocalDate,
    val lastOn: LocalDate,
    val reviewId: UUID?,
)
