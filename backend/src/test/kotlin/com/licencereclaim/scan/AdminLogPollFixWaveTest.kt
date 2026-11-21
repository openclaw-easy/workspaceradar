package com.licencereclaim.scan

import com.licencereclaim.adminlog.AdminLogMatcher
import com.licencereclaim.adminlog.AdminLogPollProperties
import com.licencereclaim.adminlog.AdminLogReader
import com.licencereclaim.adminlog.AdminLogRows
import com.licencereclaim.agent.AdminAlertService
import com.licencereclaim.google.AdminLogEvent
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.google.AdminLogGroup
import com.licencereclaim.google.AdminLogListing
import com.licencereclaim.google.AdminLogRead
import com.licencereclaim.persistence.AdminLogPollRepository
import com.licencereclaim.persistence.AdminLogRepository
import com.licencereclaim.persistence.AdminLogScanRecord
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.ScanStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.CountDownLatch
import com.licencereclaim.signedIn
import org.springframework.test.web.servlet.get

/** The final review's fix wave (rulings 879 to 889): each test fails on the build before it. */
class AdminLogPollFixWaveTest : AdminLogPollTestBase() {
    @Autowired lateinit var polls: AdminLogPollRepository
    @Autowired lateinit var adminLogs: AdminLogRepository
    @Autowired lateinit var reader: AdminLogReader
    @Autowired lateinit var alerts: AdminAlertService
    @Autowired lateinit var evidence: EvidenceRepository

    private fun setScanRead(j: UUID, at: Instant) =
        jdbc.sql("update admin_log_scan set window_end = ? where scan_job_id = ?").params(Timestamp.from(at), j).update()

    private fun firstSeen(t: UUID, key: String) =
        jdbc.sql("select first_seen_at from admin_log_event where tenant_id = ? and event_key = ?").params(t, key).query(Timestamp::class.java).single().toInstant()

    // ---- I-1 ----

    @Test
    fun `I-1, a read later than the sweep's start is stamped with its own time, so the base scan's news never moves`() {
        val (t, j) = connectedScan("fix-i1")
        val sweepStart = tomorrowAt(9)
        // A Rescan that read the log five minutes after the sweep began, while earlier tenants were read.
        val sEnd = sweepStart.plusSeconds(300)
        setScanRead(j, sEnd)
        val lagged = event("ASSIGN_ROLE", sEnd.minusSeconds(60), user = "bs-active-1@fixture.example", q = "lagged")
        pollClients.listings[t] = AdminLogListing.allRead(listOf(lagged))
        val newsBefore = reader.newOn(t, j).map { it.key }

        assertThat(pollerAt(sEnd.plusSeconds(120)).runDue(sweepStart)[t]).isEqualTo(PollResult.STORED)

        assertThat(firstSeen(t, lagged.key)).isEqualTo(sEnd.plusSeconds(120))
        assertThat(reader.newOn(t, j).map { it.key }).describedAs("not the base scan's news, after its email").isEqualTo(newsBefore).doesNotContain(lagged.key)
    }

    @Test
    fun `I-1, a read stamped no later than the base scan's own read is discarded`() {
        val (t, j) = connectedScan("fix-i1-belt")
        val sEnd = tomorrowAt(9).plusSeconds(300)
        setScanRead(j, sEnd)
        pollClients.listings[t] = AdminLogListing.allRead(listOf(event("ASSIGN_ROLE", sEnd.minusSeconds(60), user = "bs-active-1@fixture.example")))
        assertThat(pollerAt(sEnd).runDue(tomorrowAt(9))[t]).isEqualTo(PollResult.DISCARDED)
        assertThat(polls.find(t)!!.unavailableReason).isEqualTo("SCAN_FINISHED_MEANWHILE")
        assertThat(jdbc.sql("select count(*) from admin_log_event where tenant_id = ?").param(t).query(Int::class.java).single()).isZero()
    }

    @Test
    fun `M-11, a scan that starts while the read runs makes the read discarded through runDue`() {
        val (t, _) = connectedScan("fix-race")
        pollClients.listings[t] = AdminLogListing.allRead(listOf(event("ASSIGN_ROLE", tomorrowAt(9).minusSeconds(60), user = "bs-active-1@fixture.example")))
        pollClients.during = { id -> jobs.createIfIdle(id, 90, com.licencereclaim.persistence.ScanTrigger.MANUAL) }
        assertThat(runPoll(tomorrowAt(9))[t]).isEqualTo(PollResult.DISCARDED)
        assertThat(polls.find(t)!!.unavailableReason).isEqualTo("SCAN_IN_FLIGHT")
        assertThat(jdbc.sql("select count(*) from admin_log_event where tenant_id = ?").param(t).query(Int::class.java).single()).isZero()
    }

    // ---- I-2 ----

    @Test
    fun `I-2, a rename leaves only the addresses it touched unmatched, and those rows are provisional`() {
        val (t, _) = connectedScan("fix-i2-narrow")
        val now = tomorrowAt(9)
        val renamed = event("RENAME_USER", now.minusSeconds(7200), user = "bs-active-3@fixture.example", renamedTo = "new@fixture.example")
        val other = event("ASSIGN_ROLE", now.minusSeconds(600), user = "bs-active-4@fixture.example", actor = "bs-active-1@fixture.example", q = "other")
        val touched = event("ASSIGN_ROLE", now.minusSeconds(500), user = "bs-active-3@fixture.example", actor = "bs-active-1@fixture.example", q = "touched")
        pollClients.listings[t] = AdminLogListing.allRead(listOf(renamed, other, touched))
        assertThat(runPoll(now)[t]).isEqualTo(PollResult.STORED)
        fun kind(key: String) = jdbc.sql("select target_kind || '|' || provisional from admin_log_event where tenant_id = ? and event_key = ?").params(t, key).query(String::class.java).single()
        assertThat(kind(other.key)).isEqualTo("SEAT|false")
        assertThat(kind(touched.key)).isEqualTo("UNMATCHED|true")
    }

    @Test
    fun `I-2, the next scan repairs what a poll could not match, the transfer's destination and an outside actor included`() {
        val (t, _) = connectedScan("fix-i2-repair")
        val now = tomorrowAt(9)
        val transfer = AdminLogEvent(
            "$now|tr|CREATE_DATA_TRANSFER_REQUEST|0", "CREATE_DATA_TRANSFER_REQUEST", AdminLogGroup.OFFBOARDING, now.minusSeconds(600),
            "admin@reseller.example", "USER", "bs-active-5@fixture.example", "bs-active-6@fixture.example", null, mapOf("apps" to listOf("Drive and Docs")),
        )
        // RENAME_USER unread on the poll: no address is matched at all.
        pollClients.listings[t] = AdminLogListing(listOf(transfer), AdminLogEvents.NAMES.associateWith { if (it == AdminLogEvents.RENAME_USER) AdminLogRead.UNREAD else AdminLogRead.READ })
        assertThat(runPoll(now)[t]).isEqualTo(PollResult.STORED)
        val stored = adminLogs.alertCandidates(t, setOf("CREATE_DATA_TRANSFER_REQUEST"), now.minusSeconds(3600), now).single()
        assertThat(stored.provisional).isTrue()
        assertThat(stored.details).containsKey("destinationDomain").doesNotContainKey("destinationSeatId")
        val firstSeenAt = stored.firstSeenAt

        // The next scan reads the same event with every name read.
        val s = jobs.create(t, 90).id
        val matcher = AdminLogMatcher(seats.emails(t), emptyList())
        val scanAt = now.plusSeconds(3600)
        adminLogs.save(t, s, AdminLogScanRecord(true, null, scanAt, AdminLogEvents.NAMES.toSet(), emptySet(), emptySet(), 0),
            listOf(AdminLogRows.row(transfer, matcher, s, scanAt, setOf("fixture.example"))))
        jobs.markFinished(t, s, ScanStatus.COMPLETE, null)

        val repaired = adminLogs.alertCandidates(t, setOf("CREATE_DATA_TRANSFER_REQUEST"), now.minusSeconds(3600), now).single()
        assertThat(repaired.provisional).isFalse()
        assertThat(repaired.details["destinationSeatId"]).isEqualTo(seatIdByEmailPrefix(t, "bs-active-6@").toString())
        assertThat(repaired.targetSeatId).isEqualTo(seatIdByEmailPrefix(t, "bs-active-5@"))
        assertThat(repaired.actorKind.name).isEqualTo("OUTSIDE")
        assertThat(repaired.actorDomain).isEqualTo("reseller.example")
        assertThat(repaired.firstSeenAt).describedAs("first seen never moves").isEqualTo(firstSeenAt)

        // A scan-stored row is never replaced: a later scan's unmatched read leaves its seats.
        val s2 = jobs.create(t, 90).id
        adminLogs.save(t, s2, AdminLogScanRecord(true, null, scanAt.plusSeconds(60), AdminLogEvents.NAMES.toSet(), emptySet(), emptySet(), 0),
            listOf(AdminLogRows.row(transfer, null, s2, scanAt.plusSeconds(60), emptySet())))
        assertThat(adminLogs.alertCandidates(t, setOf("CREATE_DATA_TRANSFER_REQUEST"), now.minusSeconds(3600), now).single().targetSeatId)
            .isEqualTo(seatIdByEmailPrefix(t, "bs-active-5@"))
    }

    // ---- I-3 ----

    @Test
    fun `I-3, a failed or empty next day keeps the last stored read on Security, and says the latest check did not finish`() {
        val (t, j) = connectedScan("fix-i3")
        val day1 = tomorrowAt(9)
        val grant = event("ASSIGN_ROLE", day1.minusSeconds(600), user = "bs-active-1@fixture.example")
        pollClients.listings[t] = AdminLogListing.allRead(listOf(grant))
        assertThat(runPoll(day1)[t]).isEqualTo(PollResult.STORED)
        assertThat(reader.sinceScan(t, j)!!.admin.map { it.key }).containsExactly(grant.key)

        // Day 2: every name unread (Google failing on the first one).
        pollClients.listings[t] = AdminLogListing.unavailable("TRANSIENT_ERROR")
        assertThat(runPoll(tomorrowAt(9, plusDays = 2))[t]).isEqualTo(PollResult.DISCARDED)
        assertThat(polls.find(t)!!.unavailableReason).isEqualTo("NOTHING_READ")
        val kept = reader.sinceScan(t, j)!!
        assertThat(kept.admin.map { it.key }).containsExactly(grant.key)
        assertThat(kept.latestCheckFailed).isTrue()

        // Day 3: the read throws.
        pollClients.failing += t
        assertThat(runPoll(tomorrowAt(9, plusDays = 3))[t]).isEqualTo(PollResult.FAILED)
        assertThat(reader.sinceScan(t, j)!!.admin.map { it.key }).containsExactly(grant.key)

        val log = objectMapper.readTree(mockMvc.get("/api/v1/scans/$j/admin-log") { signedIn(t) }.andReturn().response.contentAsString)
        assertThat(log["sinceScan"]["latestCheckFailed"].asBoolean()).isTrue()
        assertThat(log["sinceScan"]["days"]).hasSize(1)
    }

    // ---- I-4 ----

    @Test
    fun `I-4, a sweep runs on the poll's own thread and returns at once, and a second waits for the first`() {
        val (t, _) = connectedScan("fix-i4")
        val gate = CountDownLatch(1)
        pollClients.gate = gate
        val p = pollerAt(tomorrowAt(9))
        try {
            val started = System.nanoTime()
            assertThat(p.submitSweep()).isTrue()
            assertThat((System.nanoTime() - started) / 1_000_000).describedAs("the scheduler thread is free at once").isLessThan(2_000)
            assertThat(p.submitSweep()).describedAs("one sweep at a time").isFalse()
            gate.countDown()
            val deadline = System.currentTimeMillis() + 20_000
            while (p.sweeping && System.currentTimeMillis() < deadline) Thread.sleep(50)
            assertThat(p.sweeping).isFalse()
            assertThat(polls.find(t)!!.storedToday).isTrue()
            assertThat(pollClients.threads).containsOnly(AdminLogPoller.THREAD_NAME)
        } finally {
            gate.countDown()
            p.stop()
        }
    }

    @Test
    fun `I-4, the poll's client has the short budget`() {
        assertThat(ScanOrchestrator.POLL_MAX_ATTEMPTS).isLessThanOrEqualTo(2)
        assertThat(ScanOrchestrator.POLL_BUDGET).isLessThanOrEqualTo(java.time.Duration.ofMinutes(2))
    }

    // ---- M-5, M-9 ----

    @Test
    fun `M-5, a scan's evidence bundle leaves the daily check's responses out`() {
        val (t, j) = connectedScan("fix-m5")
        val before = evidence.count(t, j)
        evidence.record(t, j, "reports", ScanOrchestrator.POLL_EVIDENCE_PREFIX + "activities.list admin ASSIGN_ROLE", "{}", "{}", 200)
        assertThat(evidence.count(t, j)).isEqualTo(before)
        assertThat(evidence.page(t, j, 10_000, 0).map { it.endpoint }).noneMatch { it.startsWith(ScanOrchestrator.POLL_EVIDENCE_PREFIX) }
    }

    @Test
    fun `M-9, tenants that fail before their claim do not use the sweep's places`() {
        val (a, _) = connectedScan("fix-m9-a")
        val (b, _) = connectedScan("fix-m9-b")
        // Reading a's tenant row throws, before any claim.
        val broken = object : com.licencereclaim.persistence.TenantRepository(jdbc) {
            override fun find(tenantId: UUID) = if (tenantId == a) error("broken") else super.find(tenantId)
        }
        val p = AdminLogPoller(AdminLogPollProperties(enabled = true, maxPerSweep = 1), broken, jobs, credentials, seats, polls, pollClients, alertService,
            clock = Clock.fixed(tomorrowAt(9), ZoneOffset.UTC))
        val result = p.runDue(tomorrowAt(9))
        assertThat(result.values.count { it == PollResult.STORED }).isEqualTo(1)
        assertThat(polls.find(b)).isNotNull()
    }

    // ---- re-review N-1, N-2, N-4 ----

    @Test
    fun `N-1 and N-2, a destination not on the roster makes the row provisional, a scan that matched nobody leaves it so, a scan that matched repairs it`() {
        val (t, _) = connectedScan("fix-n1")
        val now = tomorrowAt(9)
        val transfer = AdminLogEvent(
            "$now|n1|CREATE_DATA_TRANSFER_REQUEST|0", "CREATE_DATA_TRANSFER_REQUEST", AdminLogGroup.OFFBOARDING, now.minusSeconds(600),
            "bs-active-1@fixture.example", "USER", "bs-active-5@fixture.example", "fresh@fixture.example", null, emptyMap(),
        )
        pollClients.listings[t] = AdminLogListing.allRead(listOf(transfer))
        assertThat(runPoll(now)[t]).isEqualTo(PollResult.STORED)
        fun row() = adminLogs.alertCandidates(t, setOf("CREATE_DATA_TRANSFER_REQUEST"), now.minusSeconds(3600), now).single()
        assertThat(row().provisional).describedAs("fresh@ joined after the base scan's roster").isTrue()
        assertThat(row().details).containsEntry("destinationDomain", "fixture.example")
        assertThat(row().targetKind.name).isEqualTo("SEAT")

        // A scan that matched nobody (its renames unread): the row stays as the poll stored it, still provisional.
        val unmatched = jobs.create(t, 90).id
        adminLogs.save(t, unmatched, AdminLogScanRecord(true, null, now.plusSeconds(60), AdminLogEvents.NAMES.toSet() - AdminLogEvents.RENAME_USER, setOf(AdminLogEvents.RENAME_USER), emptySet(), 0),
            listOf(AdminLogRows.row(transfer, null, unmatched, now.plusSeconds(60), emptySet()).copy(provisional = true)))
        jobs.markFinished(t, unmatched, ScanStatus.PARTIAL, null)
        assertThat(row().provisional).isTrue()
        assertThat(row().targetKind.name).describedAs("not spent on a read that repairs nothing").isEqualTo("SEAT")

        // The account now exists; a scan that matched repairs it.
        jdbc.sql("insert into seat (id, tenant_id, google_user_id, primary_email, suspended, archived, org_unit_path, creation_time) values (?, ?, 'fresh-1', 'fresh@fixture.example', false, false, '/', now())")
            .params(UUID.randomUUID(), t).update()
        val matched = jobs.create(t, 90).id
        adminLogs.save(t, matched, AdminLogScanRecord(true, null, now.plusSeconds(120), AdminLogEvents.NAMES.toSet(), emptySet(), emptySet(), 0),
            listOf(AdminLogRows.row(transfer, AdminLogMatcher(seats.emails(t), emptyList()), matched, now.plusSeconds(120), setOf("fixture.example"))))
        assertThat(row().provisional).isFalse()
        assertThat(row().details).containsKey("destinationSeatId").doesNotContainKey("destinationDomain")
        assertThat(jdbc.sql("select count(*) from admin_log_event where tenant_id = ? and provisional").param(t).query(Int::class.java).single()).isZero()
    }

    @Test
    fun `N-4, after stop the sweep claims no further tenant`() {
        val (a, _) = connectedScan("fix-n4-a")
        val (b, _) = connectedScan("fix-n4-b")
        val p = pollerAt(tomorrowAt(9))
        pollClients.during = { p.stop() }
        val result = p.runDue(tomorrowAt(9))
        assertThat(result.values.filter { it in AdminLogPoller.CLAIMED }).hasSize(1)
        assertThat(listOf(a, b).count { polls.find(it) != null }).isEqualTo(1)
    }
}
