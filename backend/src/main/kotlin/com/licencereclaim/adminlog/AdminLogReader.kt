package com.licencereclaim.adminlog

import com.licencereclaim.agent.BriefingAdminLog
import com.licencereclaim.agent.BriefingFlagged
import com.licencereclaim.google.AdminLogGroup
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.agent.BriefingTemplate
import com.licencereclaim.persistence.AdminLogEventRow
import com.licencereclaim.persistence.AdminLogPollRepository
import com.licencereclaim.persistence.EarlierAdminLogRead
import com.licencereclaim.persistence.AdminLogRepository
import com.licencereclaim.persistence.AdminLogScanRecord
import com.licencereclaim.persistence.AdminLogTargetKind
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.Tenant
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/**
 * The read side of the admin log for one scan: its view, and what is new on it. Everything else reads the log through here, and
 * through here sees the `admin` names only ([AdminLogScanRecord.admin], ruling 402): Google's login warnings are not admin changes.
 */
@Component
class AdminLogReader(
    private val repo: AdminLogRepository,
    private val jobs: ScanJobRepository,
    private val polls: AdminLogPollRepository? = null,
    private val pollProps: AdminLogPollProperties = AdminLogPollProperties(),
    private val clock: java.time.Clock = java.time.Clock.systemUTC(),
) {

    /**
     * Admin-log poll spec (2026-11-21) §4.1, ruling 866: what the daily read found after [jobId]'s read, only while [jobId] is the
     * latest finished scan and the latest read's base. Null otherwise, when the flag is off, and when the read saw nothing of the
     * log (no block is drawn for it). Events of names that read covered, after the scan's read and up to the poll's, newest first.
     */
    fun sinceScan(tenantId: UUID, jobId: UUID): AdminLogSince? {
        if (!pollProps.enabled) return null
        val latest = jobs.latestFinished(tenantId)?.takeIf { it.id == jobId } ?: return null
        // Ruling 880: the last stored read, whatever became of today's claim.
        val poll = polls?.find(tenantId)?.takeIf { it.storedBaseScanJobId == jobId } ?: return null
        val record = poll.record?.takeIf { !it.wholeLogUnread } ?: return null
        val scanEnd = repo.scan(tenantId, jobId)?.takeIf { it.fetched }?.windowEnd ?: latest.startedAt ?: return null
        if (!record.windowEnd.isAfter(scanEnd)) return null
        val events = repo.view(tenantId, record, nonSettingsFrom = scanEnd, settingsFrom = scanEnd)
        // Today's check was claimed after the stored one and did not finish: said, never silent (ruling 880).
        val latestFailed = poll.storedOn?.let { poll.pollDate.isAfter(it) } == true &&
            (poll.unavailableReason != null || poll.claimedAt.isBefore(clock.instant().minus(CLAIM_STALE_AFTER)))
        return AdminLogSince(
            record, scanEnd, latest,
            events.filter { it.name in AdminLogEvents.ADMIN_NAMES }, events.filter { it.name in AdminLogEvents.LOGIN_NAMES },
            latestFailed,
        )
    }

    /** Spec §4.2, ruling 868: Home's line for [since], in the briefing's bits and counting; null when there is nothing to say. */
    fun dailyCheckLine(tenant: Tenant, since: AdminLogSince): DailyCheckLine? {
        val earlier = listOf(EarlierAdminLogRead(since.scan.id, since.scanEnd, since.record.readEvents))
        val admin = AdminLogNews.briefing(since.record.admin, since.admin, earlier, tenant.timeZone, previousRead = true)
        val flagged = GoogleFlagged.briefing(since.record.login, since.flagged, earlier, tenant.timeZone)
        val scanOn = (since.scan.startedAt ?: since.scanEnd).atZone(tenant.timeZone).toLocalDate()
        val text = BriefingTemplate.dailyCheckLead(admin, flagged, scanOn) ?: return null
        // Ruling 891 as N-6 refined it: where Home's link goes, from the counts, never from the sentence's words.
        return DailyCheckLine(text, if (BriefingTemplate.adminLogBits(admin).isNotEmpty()) DailyCheckLine.ADMIN_CHANGES else DailyCheckLine.FLAGGED)
    }

    fun scan(tenantId: UUID, jobId: UUID): AdminLogScanRecord? = repo.scan(tenantId, jobId)?.admin

    fun view(tenantId: UUID, jobId: UUID): List<AdminLogEventRow> = scan(tenantId, jobId)?.let { repo.view(tenantId, it) }.orEmpty()

    /** [scan]'s view, only the events matched to one of [seats]. */
    fun viewFor(tenantId: UUID, scan: AdminLogScanRecord, seats: Set<UUID>): List<AdminLogEventRow> = repo.view(tenantId, scan.admin, targetSeats = seats)

    fun newOn(tenantId: UUID, jobId: UUID): List<AdminLogEventRow> {
        val scan = scan(tenantId, jobId)?.takeIf { !it.wholeLogUnread } ?: return emptyList()
        return AdminLogNews.newOn(repo.view(tenantId, scan), scan, repo.earlierReads(tenantId, scan.windowEnd))
    }

    /** The briefing's admin-log facts for [job] (spec §2.2), from its read and the finished scans before it. */
    fun briefing(tenant: Tenant, job: ScanJob): BriefingAdminLog {
        val scan = scan(tenant.id, job.id) ?: return BriefingAdminLog.NONE
        val previous = jobs.previousFinished(tenant.id, job)
        val previousRead = previous?.let { scan(tenant.id, it.id) }?.let { !it.wholeLogUnread } ?: false
        if (scan.wholeLogUnread) return AdminLogNews.briefing(scan, emptyList(), emptyList(), tenant.timeZone, previousRead)
        val earlier = repo.earlierReads(tenant.id, scan.windowEnd)
        return AdminLogNews.briefing(scan, AdminLogNews.newOn(repo.view(tenant.id, scan), scan, earlier), earlier, tenant.timeZone, previousRead)
    }

    /**
     * Spec 2026-11-20 §4.2: Google's account warnings new on [job], from its read of the `login` names alone and the finished
     * scans before it. Nothing when none of them was read.
     */
    fun flagged(tenant: Tenant, job: ScanJob): BriefingFlagged {
        val scan = flaggedScan(tenant.id, job.id)?.takeIf { !it.wholeLogUnread } ?: return BriefingFlagged.NONE
        val earlier = repo.earlierReads(tenant.id, scan.windowEnd)
        return GoogleFlagged.briefing(scan, AdminLogNews.newOn(repo.view(tenant.id, scan), scan, earlier), earlier, tenant.timeZone)
    }

    /** The `login` partition of a scan's read (ruling 402): the only way to Google's warnings. */
    fun flaggedScan(tenantId: UUID, jobId: UUID): AdminLogScanRecord? = repo.scan(tenantId, jobId)?.login

    /** [scan]'s warnings from [from] on, newest first; with [seats], only those matched to one of them. */
    fun flaggedView(tenantId: UUID, scan: AdminLogScanRecord, from: Instant = scan.windowStart(AdminLogGroup.GOOGLE_FLAGGED), seats: Set<UUID>? = null): List<AdminLogEventRow> =
        repo.view(tenantId, scan, nonSettingsFrom = from, targetSeats = seats).filter { it.name in AdminLogEvents.LOGIN_NAMES }

    /**
     * Spec §2.5, §3.3: per seat, the latest grant new on this scan, and the latest deletion in its view; tenant-zone dates.
     * Both come only from events of names this scan read (the view and newOn hold nothing else), so an unread name gives no date.
     */
    fun findingDates(tenantId: UUID, jobId: UUID, zone: ZoneId): AdminLogFindingDates {
        fun latestBySeat(events: List<AdminLogEventRow>, names: Set<String>): Map<UUID, LocalDate> =
            events.filter { it.name in names && it.targetKind == AdminLogTargetKind.SEAT }
                .mapNotNull { e -> e.targetSeatId?.let { it to e.occurredAt } }
                .groupBy({ it.first }, { it.second })
                .mapValues { (_, at) -> at.max().atZone(zone).toLocalDate() }
        return AdminLogFindingDates(latestBySeat(newOn(tenantId, jobId), AdminLogEvents.GRANTS), latestBySeat(view(tenantId, jobId), setOf("DELETE_USER")))
    }
}

/**
 * Admin-log poll spec (2026-11-21) §4.1: the latest daily read after [scan], whose read of the log ended at [scanEnd]: its
 * [record], and its events after [scanEnd], split as Security shows them ([admin] names, Google's [flagged] warnings).
 */
data class AdminLogSince(
    val record: AdminLogScanRecord,
    val scanEnd: Instant,
    val scan: ScanJob,
    val admin: List<AdminLogEventRow>,
    val flagged: List<AdminLogEventRow>,
    /** A later day's check was claimed and did not finish: these rows are from the one before (ruling 880). */
    val latestCheckFailed: Boolean = false,
)

/** Home's daily-check line (spec 2026-11-21 §4.2) and the Security section it links to ([ADMIN_CHANGES] or [FLAGGED]). */
data class DailyCheckLine(val text: String, val anchor: String) {
    companion object {
        const val ADMIN_CHANGES = "admin-changes"
        const val FLAGGED = "flagged-by-google"
    }
}

/** A claim this old with nothing stored has not finished: a read takes seconds to a few minutes (ruling 880). */
val CLAIM_STALE_AFTER: java.time.Duration = java.time.Duration.ofHours(1)

/** What the agent's findings take from the admin log (spec §2.5, §3.3). */
data class AdminLogFindingDates(val grantedOn: Map<UUID, LocalDate>, val deletedOn: Map<UUID, LocalDate>)
