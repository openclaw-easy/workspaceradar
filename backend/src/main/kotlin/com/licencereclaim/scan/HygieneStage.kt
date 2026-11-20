package com.licencereclaim.scan

import com.licencereclaim.google.GooglePermissionDeniedException
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.OptionalSignalGuard
import com.licencereclaim.google.PermanentGoogleException
import com.licencereclaim.google.UsageReport
import com.licencereclaim.hygiene.HygieneEngine
import com.licencereclaim.persistence.HygieneRepository
import com.licencereclaim.persistence.HygieneScanRecord
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.Tenant
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.LocalDate

/**
 * Account hygiene for one scan (docs/FEATURES.md, Batch 4 feature 4): one extra Accounts usage
 * report, on the date the dormancy verdicts were measured, for the seven hygiene parameters.
 *
 * These are facts about each account's set-up, not about use, so a fully landed report from a day
 * or two earlier answers them as well as the snapshot's own. When Google flags the snapshot's
 * Accounts data as only partly landed, the stage steps back to the most recent complete day, up
 * to [MAX_DAYS_BACK] days, and records that day as the report date the screen shows (live scan,
 * 2026-10-13: Accounts stayed partial on the snapshot, and the whole Security screen was "could
 * not check"). A partial report itself is never read: a missing value there is not "no".
 * Like [AiSeatStage] it runs inside its own try/catch in [ScanOrchestrator], so it can never fail
 * a scan, and every outcome is recorded -- "could not check" included.
 *
 * Spec 2026-11-20 §1.1: the sign-in strength keys ([HygieneEngine.STRENGTH_PARAMETERS]) are asked only when Google accepts
 * them; refused, the report is read exactly as before and `strength_read` is false.
 */
@Component
class HygieneStage(
    private val engine: HygieneEngine,
    private val repo: HygieneRepository,
) {
    private val log = LoggerFactory.getLogger(HygieneStage::class.java)

    fun run(tenant: Tenant, job: ScanJob, client: GoogleWorkspaceClient, reportDate: LocalDate, roster: Roster) {
        var strengthRead = OptionalSignalGuard.probeNames(client, reportDate, HygieneEngine.STRENGTH_PARAMETERS)
        // Ruling 442: kept on a blip, refused after all: that report is asked again without them, never lost over them.
        fun read(date: LocalDate): UsageReport {
            if (!strengthRead) return client.getUserUsageReport(date, HygieneEngine.PARAMETERS)
            return try {
                client.getUserUsageReport(date, HygieneEngine.PARAMETERS + HygieneEngine.STRENGTH_PARAMETERS)
            } catch (e: PermanentGoogleException) {
                if (e is GooglePermissionDeniedException) throw e
                log.warn("scan {} tenant {}: the hygiene report with the strength keys failed ({}); read without them", job.id, tenant.id, e.javaClass.simpleName)
                strengthRead = false
                client.getUserUsageReport(date, HygieneEngine.PARAMETERS)
            }
        }
        // An empty or partial report is Google not having the data, not a domain with nothing to report.
        val report = (0L..MAX_DAYS_BACK)
            .asSequence()
            .map { read(reportDate.minusDays(it)) }
            .firstOrNull { it.hasData }
        if (report == null) {
            recordUnavailable(tenant, job, "NO_REPORT_DATA", reportDate)
            return
        }
        fun seatId(userId: String) = ReclamationCalculator.seatIdFor(tenant.id, userId)
        val seats = engine.judge(
            tenant.id, ReclamationCalculator::seatIdFor, roster.users.map { seatId(it.id) }, report,
            suspended = roster.users.filter { it.suspended }.mapTo(HashSet()) { seatId(it.id) },
            archived = roster.users.filter { it.archived }.mapTo(HashSet()) { seatId(it.id) },
            directoryAdmin = roster.users.mapNotNull { u -> u.isAdmin?.let { seatId(u.id) to it } }.toMap(),
            directorySuperAdmin = roster.users.mapNotNull { u -> u.isSuperAdmin?.let { seatId(u.id) to it } }.toMap(),
            directoryLastSignIn = roster.users.mapNotNull { u -> u.lastLoginTime?.let { seatId(u.id) to it } }.toMap(),
        )
        repo.save(tenant.id, job.id, HygieneScanRecord(true, null, report.date, strengthRead), seats)
    }

    fun recordUnavailable(tenant: Tenant, job: ScanJob, reason: String, reportDate: LocalDate? = null) {
        repo.save(tenant.id, job.id, HygieneScanRecord(false, reason, reportDate), emptyList())
    }

    companion object {
        /** Accounts data lands within about five days; older than that, Google has no more to give. */
        const val MAX_DAYS_BACK = 5L
    }
}
