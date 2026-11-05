package com.licencereclaim.scan

import com.licencereclaim.google.GoogleCredentialRejectedException
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.UsageReport
import com.licencereclaim.persistence.JobNoLongerInFlightException
import com.licencereclaim.persistence.LeaverStorageRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.Tenant
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.util.UUID

/**
 * How much storage each suspended account that holds a licence still has (spec 2026-11-05 §5), so that
 * releasing that licence can say what to transfer before the account is deleted.
 *
 * Asks only about those seats, one user at a time, and never the whole domain: nobody else's storage is
 * read, or kept in the evidence. Nothing reads any other figure: a suspended seat with no licence is never
 * proposed on, and an archived account gets no verdict at all. Who holds a licence comes from the [Roster],
 * whose licences the roster stage has already matched to Directory ids, so it costs no Google call. A
 * licence naming a user any other way is unclear and counts as none, so the seat is not read: holdings
 * that are empty or do not match read nothing rather than guess. With no such seat, no call is made.
 *
 * The first seat finds the landed date: its report is read only when every application has landed,
 * stepping back up to [HygieneStage.MAX_DAYS_BACK] days. Each other seat is then read once, on that
 * date. A seat the search has passed over (no row on any date, or a failed call) stays unknown, the
 * next one takes up the search, and it stops after [GIVE_UP_AFTER] seats. At most [MAX_SEATS] seats
 * are read per scan, lowest id first, so a large domain gets the same ones each time.
 *
 * There is no "could not check" record: a row is a figure Google gave, and no row is unknown, whether
 * the seat was missing, its value unusable, its call failed or it was past the cap. One failed call
 * loses only that seat's figure. [GIVE_UP_AFTER] failures in a row, or a refused credential, end the
 * reads and keep what was read, since each further call would only wait out its own retries. A job
 * reaped mid-stage is not a failed read: [JobNoLongerInFlightException] goes up and nothing is saved.
 * Isolated in [ScanOrchestrator] like the other optional stages, so it can never fail a scan.
 */
@Component
class LeaverStage(private val repo: LeaverStorageRepository) {
    private val log = LoggerFactory.getLogger(LeaverStage::class.java)

    fun run(tenant: Tenant, job: ScanJob, client: GoogleWorkspaceClient, reportDate: LocalDate, roster: Roster) {
        val holders = roster.licences.mapTo(HashSet()) { it.userId }
        val seats = roster.users.filter { it.suspended && !it.archived && it.id in holders }.sortedBy { it.id }.take(MAX_SEATS)
        if (seats.isEmpty()) return
        val reader = Reader(job, client)
        val landed = findLanded(seats, reportDate, reader) ?: return
        val known = linkedMapOf<UUID, Long>()
        fun keep(user: GoogleUser, report: UsageReport) {
            usedMb(report, user)?.let { known[ReclamationCalculator.seatIdFor(tenant.id, user.id)] = it }
        }
        keep(seats[landed.seatIndex], landed.report)
        for (user in seats.drop(landed.seatIndex + 1)) {
            if (reader.stopped) break
            reader.read(landed.date, user)?.takeIf { it.hasData }?.let { keep(user, it) }
        }
        repo.save(tenant.id, job.id, landed.date, known)
    }

    private class Landed(val seatIndex: Int, val date: LocalDate, val report: UsageReport)

    /** The first complete report, from the first seat that gives one. A partial report is never read: a missing value there is not a figure. */
    private fun findLanded(seats: List<GoogleUser>, reportDate: LocalDate, reader: Reader): Landed? {
        for ((index, user) in seats.take(GIVE_UP_AFTER).withIndex()) {
            for (back in 0L..HygieneStage.MAX_DAYS_BACK) {
                val date = reportDate.minusDays(back)
                val report = reader.read(date, user) ?: break
                if (report.hasData) return Landed(index, date, report)
            }
            if (reader.stopped) return null
        }
        return null
    }

    /** Null for anything but that user's own whole number of MB, zero or more: a negative figure is not a small one. */
    private fun usedMb(report: UsageReport, user: GoogleUser): Long? =
        report.rows.singleOrNull { it.userId == user.id }?.parameters?.get(USED_QUOTA_MB)?.trim()?.toLongOrNull()?.takeIf { it >= 0 }

    /** One seat's call: null when it failed, which costs that seat its figure and nobody else's. */
    private inner class Reader(private val job: ScanJob, private val client: GoogleWorkspaceClient) {
        private var failuresInARow = 0
        var stopped = false
            private set

        fun read(date: LocalDate, user: GoogleUser): UsageReport? =
            try {
                client.getSingleUserUsageReport(date, PARAMETERS, user.id).also { failuresInARow = 0 }
            } catch (e: JobNoLongerInFlightException) {
                throw e
            } catch (e: GoogleCredentialRejectedException) {
                log.warn("leaver storage for scan {}: Google refused the credential; stopping the reads", job.id)
                stopped = true
                null
            } catch (e: Exception) {
                // The type only: an error may repeat what it was reading (ScanOrchestrator.describe).
                log.warn("leaver storage for scan {}: one read failed: {}", job.id, e.javaClass.simpleName)
                stopped = ++failuresInARow >= GIVE_UP_AFTER
                null
            }
    }

    companion object {
        const val USED_QUOTA_MB = "accounts:used_quota_in_mb"
        val PARAMETERS = listOf(USED_QUOTA_MB)

        /** The most seats one scan reads, so a domain with many leavers cannot spend a scan's time or Google's quota on this. */
        const val MAX_SEATS = 200

        /** How many seats may try to find the landed date, and how many failed calls in a row end the reads. */
        const val GIVE_UP_AFTER = 3
    }
}
