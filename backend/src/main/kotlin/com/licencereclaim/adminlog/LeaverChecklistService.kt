package com.licencereclaim.adminlog

import com.licencereclaim.agent.Finding
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.ProposalText
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.persistence.AdminLogTargetKind
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ForwardingRepository
import com.licencereclaim.persistence.LeaverStorageRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.Tenant
import org.springframework.stereotype.Component
import java.time.Clock
import java.util.UUID

/** One leaver, with the address the app shows it by. */
data class LeaverView(val entry: LeaverEntry, val email: String)

/**
 * Spec 2026-11-19 (admin log) §3.1, ruling 220: every seat with an open `SUSPENDED_STILL_LICENSED` or `USER_GONE` finding last
 * seen on [ScanJob], with its checklist from that scan's stored view; none when the scan has no admin-log read (ruling 267).
 * Today is the tenant's, from the [Clock] (the e2e harness moves it for the restore countdown).
 */
@Component
class LeaverChecklistService(
    private val findings: FindingRepository,
    private val adminLog: AdminLogReader,
    private val seats: SeatRepository,
    private val forwarding: ForwardingRepository,
    private val leaverStorage: LeaverStorageRepository,
    private val clock: Clock = Clock.systemUTC(),
    /** Mobile devices review M-3 (ruling 1032): what the device read saw for each leaver; null (a test), the line as before. */
    private val gates: com.licencereclaim.config.FeatureGates? = null,
    private val mobileDevices: com.licencereclaim.persistence.MobileDeviceRepository? = null,
) {
    /**
     * Ruling 220, 285: the leaver set of [jobId]: open `SUSPENDED_STILL_LICENSED` and `USER_GONE` findings last seen on it, one per
     * seat, or only those among [only]. The checklists below and Ask Radar's `LEAVERS` read the same set.
     */
    fun leaverFindings(tenantId: UUID, jobId: UUID, only: Set<UUID>? = null): List<Finding> =
        findings.open(tenantId)
            .filter { it.kind in KINDS && it.lastScanJobId == jobId && it.subjectId != null && (only == null || it.subjectId in only) }
            .distinctBy { it.subjectId }

    /** Every leaver on [job], or only those among [only] (a proposal's seats), whose events alone are then read. */
    fun forScan(tenant: Tenant, job: ScanJob, only: Set<UUID>? = null): List<LeaverView> {
        val leavers = leaverFindings(tenant.id, job.id, only)
        if (leavers.isEmpty()) return emptyList()
        // Ruling 267: no admin_log_scan row (every scan before V43, or a stage that recorded nothing) means the read was never
        // tried, so "Could not check on this scan." would be false: no leavers, and so no summary on any proposal.
        val scan = adminLog.scan(tenant.id, job.id) ?: return emptyList()
        val emails = seats.emails(tenant.id)
        // Only events matched to one of these seats; the checklist filters again by its own seat (never `!!` a seat id).
        val bySeat = adminLog.viewFor(tenant.id, scan, leavers.mapNotNull { f -> f.subjectId }.toSet())
            .filter { it.targetKind == AdminLogTargetKind.SEAT }
            .groupBy { it.targetSeatId }
        // Spec 2026-11-20 §4.3: Google's disablements of these seats, from the login partition of the same read.
        val disabled = adminLog.flaggedScan(tenant.id, job.id)?.takeIf { !it.wholeLogUnread }
            ?.let { adminLog.flaggedView(tenant.id, it, seats = leavers.mapNotNull { f -> f.subjectId }.toSet()) }.orEmpty()
            .filter { it.name in AdminLogEvents.FLAGGED_DISABLED && it.targetKind == AdminLogTargetKind.SEAT }
            .groupBy { it.targetSeatId }
        val forwards = forwarding.scan(tenant.id, job.id)?.takeIf { it.fetched }?.let { forwarding.rows(tenant.id, job.id) }.orEmpty()
        val storage = leaverStorage.usedMbBySeat(tenant.id, job.id)
        val reportDate = leaverStorage.reportDate(tenant.id, job.id)
        val labels = AdminLogLabels(emails)
        val today = clock.instant().atZone(tenant.timeZone).toLocalDate()
        val devices = deviceFacts(tenant, job)
        return leavers.mapNotNull { f ->
            val seat = f.subjectId ?: return@mapNotNull null
            val email = emails[seat] ?: return@mapNotNull null
            val kind = if (f.kind == FindingKind.USER_GONE) LeaverKind.GONE else LeaverKind.SUSPENDED
            val fwd = forwards.filter { it.actorEmail.equals(email, ignoreCase = true) }.maxByOrNull { it.turnedOnAt }
                ?.let { ForwardingFact(it.destinationDomain, it.turnedOnAt) }
            val input = LeaverInput(
                seat, kind, bySeat[seat].orEmpty(), ProposalText.goneAfter(f), storage[seat], reportDate, fwd, disabled[seat].orEmpty(),
                devices = devices?.let { (bySeatCount, atLeast) -> LeaverDevices(bySeatCount[seat] ?: 0, atLeast) },
            )
            LeaverView(LeaverChecklist.build(input, scan, labels, tenant.timeZone, today), email)
        }.sortedBy { it.email }
    }

    /**
     * Ruling 1032: per seat, devices of known status not wiped, and whether the read stopped early; null when the read is off for the
     * tenant, was not made on [job], or cannot be read now (optional, as the rest of the checklist's inputs).
     */
    private fun deviceFacts(tenant: Tenant, job: ScanJob): Pair<Map<UUID, Int>, Boolean>? {
        val repo = mobileDevices ?: return null
        if (gates?.mobileDevices(tenant) != true) return null
        return try {
            val scan = repo.scan(tenant.id, job.id)?.takeIf { it.shown } ?: return null
            val gone = setOf(com.licencereclaim.google.DeviceStatus.WIPING, com.licencereclaim.google.DeviceStatus.WIPED, com.licencereclaim.google.DeviceStatus.UNKNOWN)
            repo.devices(tenant.id, job.id).filter { it.status !in gone }.groupingBy { it.seatId }.eachCount() to
                (scan.status == com.licencereclaim.persistence.MobileDeviceScanStatus.PARTIAL)
        } catch (e: Exception) {
            org.slf4j.LoggerFactory.getLogger(LeaverChecklistService::class.java)
                .warn("Device rows could not be read for the leaver checklist, tenant {}: {}", tenant.id, e.javaClass.name)
            null
        }
    }

    /** The one-line summary of each leaver among [seats] on [job], by seat; none without a finished scan. */
    fun summaries(tenant: Tenant, job: ScanJob?, seats: Set<UUID>): Map<UUID, LeaverSummary> =
        entries(tenant, job, seats).mapValues { it.value.summary }

    /** Each leaver among [seats] on [job], by seat: its summary and, for a suspended one, its suspension date; none without a finished scan. */
    fun entries(tenant: Tenant, job: ScanJob?, seats: Set<UUID>): Map<UUID, LeaverEntry> =
        job?.let { forScan(tenant, it, seats).associate { v -> v.entry.seatId to v.entry } }.orEmpty()

    companion object {
        val KINDS = setOf(FindingKind.SUSPENDED_STILL_LICENSED, FindingKind.USER_GONE)
    }
}
