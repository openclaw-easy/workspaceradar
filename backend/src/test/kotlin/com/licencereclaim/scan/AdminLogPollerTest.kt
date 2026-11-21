package com.licencereclaim.scan

import com.licencereclaim.adminlog.AdminLogNews
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.google.AdminLogGroup
import com.licencereclaim.google.AdminLogListing
import com.licencereclaim.google.AdminLogRead
import com.licencereclaim.persistence.AdminLogPollRepository
import com.licencereclaim.persistence.AdminLogRepository
import com.licencereclaim.persistence.AdminLogTargetKind
import com.licencereclaim.persistence.PollStoreOutcome
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.AdminLogScanRecord
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.sql.Timestamp
import java.time.Duration
import java.util.UUID

/** Admin-log poll spec (2026-11-21) §2, rulings 853 to 862: who is read, when, once, and how it is stored. */
class AdminLogPollerTest : AdminLogPollTestBase() {
    @Autowired lateinit var polls: AdminLogPollRepository
    @Autowired lateinit var adminLogs: AdminLogRepository

    private fun eventCount(t: UUID) = jdbc.sql("select count(*) from admin_log_event where tenant_id = ?").param(t).query(Int::class.java).single()

    @Test
    fun `a due tenant is read once a day from its scan's start minus the hour, stored, and not read again that day`() {
        val (t, j) = connectedScan("poll-once")
        val now = tomorrowAt(9)
        pollClients.listings[t] = AdminLogListing.allRead(listOf(event("SUSPEND_USER", now.minusSeconds(3600), user = "bs-active-1@fixture.example")))

        assertThat(poller.runDue(now)[t]).isEqualTo(PollResult.STORED)
        assertThat(pollClients.asked.filter { it.first == t }).hasSize(1)
        val since = pollClients.asked.single { it.first == t }.second
        assertThat(since.keys).containsExactlyInAnyOrderElementsOf(AdminLogGroup.entries)
        assertThat(since.values.toSet()).containsExactly(jobs.find(t, j)!!.startedAt!!.minus(AdminLogNews.LAG).truncatedTo(java.time.temporal.ChronoUnit.SECONDS))
        val poll = polls.find(t)!!
        assertThat(poll.fetched).isTrue()
        assertThat(poll.baseScanJobId).isEqualTo(j)
        assertThat(poll.readEvents).containsExactlyInAnyOrderElementsOf(AdminLogEvents.NAMES)
        val stored = adminLogs.view(t, poll.record!!, nonSettingsFrom = now.minus(Duration.ofDays(2)), settingsFrom = now.minus(Duration.ofDays(2)))
        assertThat(stored).singleElement().satisfies({
            assertThat(it.firstScanJobId).isEqualTo(j)
            assertThat(it.firstSeenAt).isEqualTo(now.truncatedTo(java.time.temporal.ChronoUnit.SECONDS))
            assertThat(it.targetKind).describedAs("matched against the base scan's roster").isEqualTo(AdminLogTargetKind.SEAT)
        })

        assertThat(poller.runDue(now.plus(Duration.ofHours(3)))[t]).isEqualTo(PollResult.NOT_DUE)
        assertThat(pollClients.asked.filter { it.first == t }).describedAs("one call set a day").hasSize(1)
        assertThat(poller.runDue(now.plus(Duration.ofDays(1)))[t]).describedAs("the next day reads again").isEqualTo(PollResult.STORED)
        assertThat(pollClients.asked.filter { it.first == t }).hasSize(2)
    }

    @Test
    fun `nobody is read before 07 00 local, without the audit scope, while a scan is in flight, from a stale scan, or after a revoked grant`() {
        val (early, _) = connectedScan("poll-early")
        assertThat(poller.runDue(tomorrowAt(6))[early]).isEqualTo(PollResult.NOT_DUE)

        val (noScope, _) = connectedScan("poll-noscope", OAuthScopes.SENSITIVE - OAuthScopes.AUDIT_READ)
        assertThat(poller.runDue(tomorrowAt(9))[noScope]).isEqualTo(PollResult.NOT_DUE)

        val (busy, _) = connectedScan("poll-busy")
        jobs.create(busy, 90)
        assertThat(poller.runDue(tomorrowAt(9))).doesNotContainKey(busy)

        val (stale, _) = connectedScan("poll-stale")
        assertThat(poller.runDue(tomorrowAt(9, plusDays = 15))).doesNotContainKey(stale)

        val (revoked, _) = connectedScan("poll-revoked")
        val failed = jobs.create(revoked, 90)
        jobs.markFailed(revoked, failed.id, ScanOrchestrator.AUTH_FAILED, null)
        assertThat(poller.runDue(tomorrowAt(9))).doesNotContainKey(revoked)

        val (paused, _) = connectedScan("poll-paused")
        tenants.setMonitoring(paused, false)
        val (idle, _) = connectedScan("poll-idle")
        jdbc.sql("update tenant set last_admin_seen_at = ? where id = ?").params(Timestamp.from(tomorrowAt(9).minus(Duration.ofDays(91))), idle).update()
        val (disconnected, _) = runFixtureScan("poll-disconnected")
        val result = poller.runDue(tomorrowAt(9))
        assertThat(result).doesNotContainKeys(paused, idle, disconnected)
        assertThat(pollClients.asked.map { it.first }).doesNotContain(noScope, busy, revoked, paused, idle, disconnected)
    }

    @Test
    fun `one tenant's failure never stops the next, and its day stays claimed with the reason`() {
        val (a, _) = connectedScan("poll-fail-a")
        val (b, _) = connectedScan("poll-fail-b")
        pollClients.failing += a
        val result = poller.runDue(tomorrowAt(9))
        assertThat(result[a]).isEqualTo(PollResult.FAILED)
        assertThat(result[b]).isEqualTo(PollResult.STORED)
        assertThat(polls.find(a)!!.unavailableReason).isEqualTo("POLL_ERROR")
        assertThat(poller.runDue(tomorrowAt(11))[a]).describedAs("no retry the same day (ruling 854)").isEqualTo(PollResult.NOT_DUE)
    }

    @Test
    fun `the claim is one caller's, and a store without the claim, during a scan, or after a newer scan writes nothing`() {
        val (t, j) = connectedScan("poll-claim")
        val day = java.time.LocalDate.now(berlin).plusDays(1)
        val now = tomorrowAt(9)
        assertThat(polls.claim(t, day, j, now)).isTrue()
        assertThat(polls.claim(t, day, j, now)).isFalse()
        val record = AdminLogScanRecord(true, null, now, AdminLogEvents.NAMES.toSet(), emptySet(), emptySet(), 0)
        val row = com.licencereclaim.adminlog.AdminLogRows.row(event("ASSIGN_ROLE", now.minusSeconds(60), user = "x@fixture.example"), null, j, now, emptySet())

        assertThat(polls.store(t, day.plusDays(1), j, now, record, listOf(row))).isEqualTo(PollStoreOutcome.NOT_CLAIMED)
        val inFlight = jobs.create(t, 90)
        assertThat(polls.store(t, day, j, now, record, listOf(row))).isEqualTo(PollStoreOutcome.SCAN_IN_FLIGHT)
        assertThat(polls.find(t)!!.unavailableReason).isEqualTo("SCAN_IN_FLIGHT")
        jobs.markFinished(t, inFlight.id, ScanStatus.COMPLETE, null)
        assertThat(polls.store(t, day, j, now, record, listOf(row))).isEqualTo(PollStoreOutcome.SCAN_FINISHED_MEANWHILE)
        assertThat(eventCount(t)).isZero()
    }

    @Test
    fun `a poll never changes an event a scan stored, and matches nobody after a rename or an unread rename`() {
        val (t, j) = connectedScan("poll-insert-only")
        val now = tomorrowAt(9)
        val scanAt = jobs.find(t, j)!!.startedAt!!.plusSeconds(60).truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
        val scanned = com.licencereclaim.adminlog.AdminLogRows.row(event("ASSIGN_ROLE", scanAt, user = "bs-active-2@fixture.example", q = "kept"), null, j, scanAt, emptySet())
        // The scan stored it unmatched (as on a scan whose renames were unread).
        jdbc.sql("update scan_job set status = 'ROSTER_READY' where id = ?").param(j).update()
        adminLogs.save(t, j, AdminLogScanRecord(true, null, scanAt, AdminLogEvents.NAMES.toSet(), emptySet(), emptySet(), 0), listOf(scanned))
        jdbc.sql("update scan_job set status = 'COMPLETE' where id = ?").param(j).update()
        val granted = event("ASSIGN_ROLE", now.minusSeconds(600), user = "bs-active-4@fixture.example", q = "new")
        pollClients.listings[t] = AdminLogListing.allRead(listOf(event("ASSIGN_ROLE", scanAt, user = "bs-active-2@fixture.example", q = "kept"), granted))

        assertThat(poller.runDue(now)[t]).isEqualTo(PollResult.STORED)
        fun rows(id: UUID) = jdbc.sql("select event_key, target_kind, first_seen_at from admin_log_event where tenant_id = ? order by event_key").param(id)
            .query { rs, _ -> Triple(rs.getString(1), rs.getString(2), rs.getTimestamp(3).toInstant()) }.list()
        val kept = rows(t).single { it.first == scanned.key }
        assertThat(kept.second).describedAs("the scan's row is untouched, though the poll could match it").isEqualTo("UNMATCHED")
        assertThat(kept.third).isEqualTo(scanAt)
        assertThat(rows(t).single { it.first == granted.key }.second).describedAs("no address change: matched to the roster").isEqualTo("SEAT")

        // A rename in the window: nobody is matched (ruling 860).
        val (r, _) = connectedScan("poll-renamed")
        val renamed = event("RENAME_USER", now.minusSeconds(7200), user = "bs-active-3@fixture.example", renamedTo = "new@fixture.example")
        pollClients.listings[r] = AdminLogListing.allRead(listOf(renamed, granted))
        assertThat(poller.runDue(now)[r]).isEqualTo(PollResult.STORED)
        assertThat(rows(r).single { it.first == granted.key }.second).isEqualTo("UNMATCHED")

        // An unread RENAME_USER is the same unknown, even with nothing renamed.
        val (u, _) = connectedScan("poll-rename-unread")
        pollClients.listings[u] = AdminLogListing(listOf(granted), AdminLogEvents.NAMES.associateWith { if (it == AdminLogEvents.RENAME_USER) AdminLogRead.UNREAD else AdminLogRead.READ })
        assertThat(poller.runDue(now)[u]).isEqualTo(PollResult.STORED)
        assertThat(rows(u).single().second).isEqualTo("UNMATCHED")
        assertThat(polls.find(u)!!.unreadEvents).containsExactly(AdminLogEvents.RENAME_USER)
    }

    @Test
    fun `at most the sweep's cap of tenants is read in one sweep`() {
        val ids = (1..3).map { connectedScan("poll-cap-$it").first }
        val capped = AdminLogPoller(
            com.licencereclaim.adminlog.AdminLogPollProperties(enabled = true, maxPerSweep = 2), tenants, jobs, credentials, seats,
            polls, pollClients, alertsService, clock = java.time.Clock.systemUTC(),
        )
        val result = capped.runDue(tomorrowAt(9))
        assertThat(result.filterValues { it == PollResult.STORED }).hasSize(2)
        assertThat(ids.count { polls.find(it) != null }).isEqualTo(2)
    }

    @Autowired lateinit var alertsService: com.licencereclaim.agent.AdminAlertService
}
