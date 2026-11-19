package com.licencereclaim.scan

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.licencereclaim.PostgresTestBase
import com.licencereclaim.auth.GoogleOAuthService
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.agent.BriefingFixtures
import com.licencereclaim.agent.RoutineKind
import com.licencereclaim.insight.WrittenBy
import com.licencereclaim.persistence.AgentMessageRepository
import com.licencereclaim.persistence.BriefRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.TenantRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.mock.mockito.SpyBean
import org.springframework.jdbc.core.simple.JdbcClient
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Item 3 of the batch-2 fix wave: [EvidenceRepository.prune] existed with no caller anywhere
 * in `src/main`, and [com.licencereclaim.LicenceReclaimApplication] had no
 * `@EnableScheduling` -- so spec section 13's 30-day retention never actually ran against a
 * real deploy, however correct [EvidenceRepository.prune] itself was in isolation (see
 * [com.licencereclaim.google.RecordingGoogleWorkspaceClientTest]'s own pruning test, which
 * only ever called it directly). This test invokes [RetentionScheduler.pruneExpiredEvidence]
 * -- the method Spring's scheduler actually calls -- rather than [EvidenceRepository.prune]
 * itself, so it fails if the wiring (the retention window, the repository call) regresses,
 * not just the underlying SQL.
 *
 * The history and abandoned-domain sweeps (docs/decisions/2026-09-27-scan-history-retention.md)
 * are tested the same way: through the scheduled method, against real scans of the fixture
 * domain, and checked table by table in the database.
 */
class RetentionSchedulerTest(
    @Autowired val scheduler: RetentionScheduler,
    @Autowired val evidence: EvidenceRepository,
    @Autowired val tenants: TenantRepository,
    @Autowired val credentials: CredentialRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val orchestrator: ScanOrchestrator,
    @Autowired val jdbc: JdbcClient,
    @Autowired val briefs: BriefRepository,
    @Autowired val adminLogs: com.licencereclaim.persistence.AdminLogRepository,
    @Autowired val seatRepo: com.licencereclaim.persistence.SeatRepository,
) : PostgresTestBase() {

    /** Spied, never called for real: a test must not revoke a token at the real Google. */
    @SpyBean
    lateinit var oauth: GoogleOAuthService

    private val now = Instant.now()

    private fun connectedTenant(tag: String): UUID {
        val tenant = tenants.create("C-retention-$tag", "retention-$tag.test")
        credentials.save(tenant.id, "admin@retention-$tag.test", "refresh-$tag", listOf("scope"))
        return tenant.id
    }

    /** A real, COMPLETE scan of the fixture domain that started [daysAgo] days ago. */
    private fun scan(tenantId: UUID, daysAgo: Long): UUID {
        val job = orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        jobs.backdateStartedAt(job.id, now.minus(Duration.ofDays(daysAgo)))
        return job.id
    }

    /** Every table holding per-scan rows, asked of the database, so a table added later is covered. */
    private fun perScanTables(): List<String> =
        jdbc.sql(
            """select table_name from information_schema.columns
               where table_schema = 'public' and column_name = 'scan_job_id' order by table_name""",
        ).query(String::class.java).list()

    private fun rowsFor(table: String, jobId: UUID): Int =
        jdbc.sql("select count(*) from $table where scan_job_id = ?").param(jobId).query(Int::class.java).single()

    private fun finishedIds(tenantId: UUID) = jobs.finishedOldestFirst(tenantId).map { it.id }

    @Test
    fun `pruneExpiredEvidence removes rows past 30 days and leaves newer rows untouched`() {
        val tenant = tenants.create("C-retention", "retention.test")
        val job = jobs.create(tenant.id, 90)

        evidence.record(tenant.id, job.id, "reports", "/old", "{}", "{}", 200)
        evidence.backdate(job.id, Instant.now().minus(RetentionScheduler.RETENTION.plusDays(1)))
        evidence.record(tenant.id, job.id, "reports", "/new", "{}", "{}", 200)

        scheduler.pruneExpiredEvidence()

        val remaining = evidence.all(tenant.id, job.id)
        assertThat(remaining).hasSize(1)
        assertThat(remaining.single().endpoint).isEqualTo("/new")
    }

    @Test
    fun `pruneExpiredEvidence is a no-op when nothing is old enough`() {
        val tenant = tenants.create("C-retention-fresh", "retention-fresh.test")
        val job = jobs.create(tenant.id, 90)
        evidence.record(tenant.id, job.id, "reports", "/fresh", "{}", "{}", 200)

        scheduler.pruneExpiredEvidence()

        assertThat(evidence.all(tenant.id, job.id)).hasSize(1)
    }

    @Test
    fun `a scan over 12 months old is deleted with everything it stored, newer scans are not`() {
        val tenant = connectedTenant("expired")
        val old = scan(tenant, daysAgo = 370)
        val middle = scan(tenant, daysAgo = 30)
        val newest = scan(tenant, daysAgo = 1)
        val tables = perScanTables()
        // Guard the guard: the old scan must really have stored rows for "gone" to mean anything.
        assertThat(tables.filter { rowsFor(it, old) > 0 })
            .contains("seat_licence", "seat_activity", "dormancy_verdict", "savings_line", "seat_leaver_storage")

        scheduler.pruneExpiredHistory()

        assertThat(jobs.find(tenant, old)).isNull()
        assertThat(tables.associateWith { rowsFor(it, old) }.filterValues { it > 0 })
            .describedAs("rows left behind by the pruned scan").isEmpty()
        assertThat(finishedIds(tenant)).containsExactly(middle, newest)
        assertThat(rowsFor("dormancy_verdict", newest)).isPositive()
    }

    @Test
    fun `the two most recent complete scans are kept however old they are`() {
        // Monitoring off, admin rarely scans: History and the dashboard must not go blank.
        val tenant = connectedTenant("keep-two")
        scan(tenant, daysAgo = 500)
        val second = scan(tenant, daysAgo = 450)
        val latest = scan(tenant, daysAgo = 400)

        scheduler.pruneExpiredHistory()

        assertThat(finishedIds(tenant)).containsExactly(second, latest)
    }

    /** Since 2026-10-13 History compares PARTIAL scans too, so they count as the two kept. */
    @Test
    fun `the two most recent finished scans are kept even when they are partial`() {
        val tenant = connectedTenant("keep-partial")
        val complete = scan(tenant, daysAgo = 500)
        val partialA = scan(tenant, daysAgo = 450)
        val partialB = scan(tenant, daysAgo = 400)
        jdbc.sql("update scan_job set status = 'PARTIAL' where id in (?, ?)").params(partialA, partialB).update()

        scheduler.pruneExpiredHistory()

        assertThat(jobs.find(tenant, complete)).describedAs("older than both kept scans").isNull()
        assertThat(finishedIds(tenant)).containsExactly(partialA, partialB)
    }

    @Test
    fun `the newest scan is kept whatever its outcome, and a scan in flight is never touched`() {
        val tenant = connectedTenant("newest")
        val a = scan(tenant, daysAgo = 500)
        val b = scan(tenant, daysAgo = 480)
        val inFlight = jobs.create(tenant, FixtureDomain.THRESHOLD_DAYS).id
        jobs.backdateStartedAt(inFlight, now.minus(Duration.ofDays(470)))
        val failed = jobs.create(tenant, FixtureDomain.THRESHOLD_DAYS).id
        jobs.markFailed(tenant, failed, "SCAN_ERROR", null)
        jobs.backdateStartedAt(failed, now.minus(Duration.ofDays(400)))

        scheduler.pruneExpiredHistory()

        assertThat(jobs.find(tenant, failed)?.status).isEqualTo(ScanStatus.FAILED)
        assertThat(jobs.find(tenant, inFlight)).isNotNull()
        assertThat(finishedIds(tenant)).containsExactly(a, b)
    }

    @Test
    fun `a departed person's details go once no kept scan refers to them and they were last seen over 12 months ago`() {
        val tenant = connectedTenant("seats")
        scan(tenant, daysAgo = 1)
        // Everyone on the roster was last seen long ago, but a kept scan still refers to them.
        jdbc.sql("update seat set last_seen_at = ? where tenant_id = ?")
            .params(Timestamp.from(now.minus(Duration.ofDays(400))), tenant).update()
        val onRoster = seatCount(tenant)
        val departed = orphanSeat(tenant, "departed", lastSeenDaysAgo = 400)
        val justAdded = orphanSeat(tenant, "just-added", lastSeenDaysAgo = 0)

        scheduler.pruneExpiredHistory()

        assertThat(seatExists(departed)).isFalse()
        assertThat(seatExists(justAdded)).describedAs("a seat a running scan just wrote").isTrue()
        assertThat(seatCount(tenant)).isEqualTo(onRoster + 1)
    }

    /** A table added later with a foreign key to `seat` but missing from the list would have its
     *  rows cascade-deleted along with a seat the sweep wrongly thought unreferenced. */
    @Test
    fun `seat pruning knows every table that refers to a seat`() {
        val referencing = jdbc.sql(
            "select distinct conrelid::regclass::text from pg_constraint where contype = 'f' and confrelid = 'seat'::regclass",
        ).query(String::class.java).list()

        assertThat(referencing).hasSizeGreaterThan(3)
        assertThat(SeatRepository.SEAT_REFERENCES).containsExactlyInAnyOrderElementsOf(referencing)
    }

    @Test
    fun `pruneBriefAttempts removes attempts older than 2 days and leaves newer ones`() {
        val tenant = tenants.create("C-retention-brief", "retention-brief.test")
        briefs.recordAttempt(tenant.id, now.minus(Duration.ofDays(3)))
        briefs.recordAttempt(tenant.id, now)

        val appender = ListAppender<ILoggingEvent>().apply { start() }
        val logger = LoggerFactory.getLogger(RetentionScheduler::class.java) as Logger
        logger.addAppender(appender)
        try {
            scheduler.pruneBriefAttempts()
        } finally {
            logger.detachAppender(appender)
        }

        assertThat(briefs.attemptsSince(tenant.id, Instant.EPOCH)).isEqualTo(1)
        // Logged like the other prunes, so a sweep that removed rows leaves a trace.
        assertThat(appender.list.map { it.formattedMessage }).anyMatch { it.matches(Regex("pruned \\d+ brief_ai_attempt row\\(s\\) older than .*")) }
    }

    @Test
    fun `a domain no admin has opened is disconnected once its warning has run out, and only that one`() {
        doReturn(true).whenever(oauth).revoke(any())
        val abandoned = connectedTenant("abandoned")
        scan(abandoned, daysAgo = 8)
        tenants.backdateAdminSeen(abandoned, now.minus(Duration.ofDays(366)))
        tenants.markAbandonWarned(abandoned, now.minus(Duration.ofDays(31)))
        val active = connectedTenant("still-used")
        scan(active, daysAgo = 8)
        tenants.backdateAdminSeen(active, now.minus(Duration.ofDays(364)))
        tenants.markAbandonWarned(active, now.minus(Duration.ofDays(31)))

        scheduler.disconnectAbandonedTenants()

        assertThat(tenants.find(abandoned)).isNull()
        assertThat(jdbc.sql("select count(*) from seat where tenant_id = ?").param(abandoned).query(Int::class.java).single())
            .isZero()
        verify(oauth).revoke(abandoned)
        assertThat(tenants.find(active)).isNotNull()
        verify(oauth, never()).revoke(active)
    }

    /** This context has no mail sender, so nobody can be warned: the deletion waits 30 days, then goes. */
    @Test
    fun `with no way to send the warning, a domain goes 30 days after the 12 months`() {
        doReturn(true).whenever(oauth).revoke(any())
        val waits = connectedTenant("no-mail-waits")
        tenants.backdateAdminSeen(waits, now.minus(Duration.ofDays(394)))
        val goes = connectedTenant("no-mail-goes")
        tenants.backdateAdminSeen(goes, now.minus(Duration.ofDays(396)))

        scheduler.disconnectAbandonedTenants()

        assertThat(tenants.find(waits)).isNotNull()
        assertThat(tenants.find(goes)).isNull()
    }

    /** Mail recovering just before day 395 is the worst case: the warning gives its full notice, so the deletion is up to 60 days late (privacy §5). */
    @Test
    fun `a warning that got out at the last moment still gives its 30 days, so a deletion is at most 60 days late`() {
        doReturn(true).whenever(oauth).revoke(any())
        val waits = connectedTenant("late-warning-waits")
        tenants.backdateAdminSeen(waits, now.minus(Duration.ofDays(424)))
        tenants.markAbandonWarned(waits, now.minus(Duration.ofDays(29)))
        val goes = connectedTenant("late-warning-goes")
        tenants.backdateAdminSeen(goes, now.minus(Duration.ofDays(425)))
        tenants.markAbandonWarned(goes, now.minus(Duration.ofDays(31)))

        scheduler.disconnectAbandonedTenants()

        assertThat(tenants.find(waits)).isNotNull()
        assertThat(tenants.find(goes)).isNull()
    }

    private fun orphanSeat(tenantId: UUID, tag: String, lastSeenDaysAgo: Long): UUID {
        val id = UUID.randomUUID()
        jdbc.sql(
            """insert into seat (id, tenant_id, google_user_id, primary_email, suspended, archived,
                                 org_unit_path, creation_time, last_seen_at)
               values (?, ?, ?, ?, false, false, '/', now(), ?)""",
        ).params(id, tenantId, "g-$tag", "$tag@retention.test", Timestamp.from(now.minus(Duration.ofDays(lastSeenDaysAgo))))
            .update()
        return id
    }

    private fun seatExists(seatId: UUID) =
        jdbc.sql("select count(*) from seat where id = ?").param(seatId).query(Int::class.java).single() > 0

    private fun seatCount(tenantId: UUID) =
        jdbc.sql("select count(*) from seat where tenant_id = ?").param(tenantId).query(Int::class.java).single()

    // ---- the agent's records (agent spec §8) ----

    @Autowired lateinit var messages: AgentMessageRepository

    private fun message(tenantId: UUID, period: String, daysAgo: Long): UUID {
        val id = messages.enqueue(
            tenantId, RoutineKind.WEEKLY_BRIEFING, period, null, "admin@retention.test", "<$period@app.test>", "Subject",
            BriefingFixtures.priced(), "plain body", "<p>html</p>", WrittenBy.TEMPLATE, emptyList(), false,
        )!!
        jdbc.sql("update agent_message set created_at = ? where id = ?").params(Timestamp.from(now.minus(Duration.ofDays(daysAgo))), id).update()
        return id
    }

    private fun body(id: UUID): String? =
        jdbc.sql("select rendered_text from agent_message where id = ?").param(id).query(String::class.java).optional().orElse(null)

    @Test
    fun `pruneAgentMessageBodies blanks bodies past 30 days and keeps the rows`() {
        val tenantId = connectedTenant("agent-bodies")
        val old = message(tenantId, "old", 31)
        val fresh = message(tenantId, "fresh", 29)
        scheduler.pruneAgentMessageBodies()
        assertThat(body(old)).isEqualTo("")
        assertThat(body(fresh)).isEqualTo("plain body")
    }

    @Test
    fun `pruneAgentMessages deletes messages past a year`() {
        val tenantId = connectedTenant("agent-messages")
        val old = message(tenantId, "old", 366)
        val kept = message(tenantId, "kept", 364)
        scheduler.pruneAgentMessages()
        assertThat(body(old)).isNull()
        assertThat(body(kept)).isNotNull()
    }

    private fun finding(tenantId: UUID, resolvedDaysAgo: Long?): UUID {
        val id = UUID.randomUUID()
        val job = UUID.randomUUID()
        jdbc.sql(
            """insert into agent_finding (id, tenant_id, kind, subject_type, finding_key, confidence, first_seen_at, last_seen_at,
                                          first_scan_job_id, last_scan_job_id, resolved_at)
               values (?, ?, 'NO_2SV', 'DOMAIN', ?, 'HIGH', ?, ?, ?, ?, ?)""",
        ).params(
            id, tenantId, "NO_2SV|domain|$id", Timestamp.from(now.minus(Duration.ofDays(800))), Timestamp.from(now.minus(Duration.ofDays(800))),
            job, job, resolvedDaysAgo?.let { Timestamp.from(now.minus(Duration.ofDays(it))) },
        ).update()
        return id
    }

    private fun exists(table: String, id: UUID) =
        jdbc.sql("select count(*) from $table where id = ?").param(id).query(Int::class.java).single() == 1

    @Test
    fun `pruneResolvedFindings deletes findings resolved over a year ago, never an open one`() {
        val tenantId = connectedTenant("agent-findings")
        val old = finding(tenantId, resolvedDaysAgo = 366)
        val recent = finding(tenantId, resolvedDaysAgo = 364)
        val open = finding(tenantId, resolvedDaysAgo = null)
        scheduler.pruneResolvedFindings()
        assertThat(exists("agent_finding", old)).isFalse()
        assertThat(exists("agent_finding", recent)).isTrue()
        assertThat(exists("agent_finding", open)).isTrue()
    }

    private fun proposal(tenantId: UUID, state: String, decidedDaysAgo: Long?, expiredDaysAgo: Long = 1): UUID {
        val id = UUID.randomUUID()
        jdbc.sql(
            """insert into agent_proposal (id, tenant_id, kind, subject_type, proposal_key, realisable, explanation, state, created_at, expires_at, decided_at)
               values (?, ?, 'REVIEW', 'DOMAIN', ?, 'NONE', 'x', ?, ?, ?, ?)""",
        ).params(
            id, tenantId, "REVIEW|domain||$id", state, Timestamp.from(now.minus(Duration.ofDays(800))),
            Timestamp.from(now.minus(Duration.ofDays(expiredDaysAgo))), decidedDaysAgo?.let { Timestamp.from(now.minus(Duration.ofDays(it))) },
        ).update()
        return id
    }

    @Test
    fun `pruneDecidedProposals deletes proposals decided over a year ago, never an open or approved one`() {
        val tenantId = connectedTenant("agent-proposals")
        val declined = proposal(tenantId, "DECLINED", decidedDaysAgo = 366)
        val skipped = proposal(tenantId, "SKIPPED_CHANGED", decidedDaysAgo = 366)
        val expired = proposal(tenantId, "EXPIRED", decidedDaysAgo = null, expiredDaysAgo = 366)
        val recent = proposal(tenantId, "EXECUTED", decidedDaysAgo = 364)
        val recentlyExpired = proposal(tenantId, "EXPIRED", decidedDaysAgo = null, expiredDaysAgo = 364)
        val open = proposal(tenantId, "PROPOSED", decidedDaysAgo = null, expiredDaysAgo = 400)
        val approved = proposal(tenantId, "APPROVED", decidedDaysAgo = 400)
        scheduler.pruneDecidedProposals()
        assertThat(listOf(declined, skipped, expired).map { exists("agent_proposal", it) }).containsOnly(false)
        assertThat(listOf(recent, recentlyExpired, open, approved).map { exists("agent_proposal", it) }).containsOnly(true)
    }

    @Test
    fun `a decided proposal outlives the year while an action row points at it, so the evidence is not cut short`() {
        val tenantId = connectedTenant("agent-proposal-evidence")
        // Approved 366 days ago, but its action finished 300 days ago (held until then): the row has 65 days left.
        val executed = proposal(tenantId, "EXECUTED", decidedDaysAgo = 366)
        val action = UUID.randomUUID()
        jdbc.sql(
            """insert into action_evidence (id, tenant_id, proposal_id, kind, outcome, started_at, finished_at)
               values (?, ?, ?, 'RELEASE_LICENCE', 'DONE', ?, ?)""",
        ).params(action, tenantId, executed, Timestamp.from(now.minus(Duration.ofDays(300))), Timestamp.from(now.minus(Duration.ofDays(300)))).update()
        scheduler.pruneDecidedProposals()
        assertThat(exists("agent_proposal", executed)).isTrue()
        assertThat(exists("action_evidence", action)).isTrue()

        // Once the action row has had its year, it goes, and the proposal with the next sweep.
        jdbc.sql("update action_evidence set finished_at = ? where id = ?").params(Timestamp.from(now.minus(Duration.ofDays(366))), action).update()
        scheduler.pruneOldActions()
        scheduler.pruneDecidedProposals()
        assertThat(exists("action_evidence", action)).isFalse()
        assertThat(exists("agent_proposal", executed)).isFalse()
    }

    @Test
    fun `a seat named only by a kept admin log event is not pruned, and pruneAdminLog drops what is past its window`() {
        val t = tenants.create("C-retention-adminlog", "retention-adminlog.test").id
        val seat = seatRepo.upsertAll(t, listOf(com.licencereclaim.google.GoogleUser(
            "g-gone", "gone@retention-adminlog.test", false, false, "/", Instant.parse("2024-01-01T00:00:00Z"), null,
        ))).values.single()
        jdbc.sql("update seat set last_seen_at = now() - interval '400 days' where id = ?").param(seat).update()
        val job = jobs.create(t, 90).id
        val now = Instant.now()
        adminLogs.save(t, job, com.licencereclaim.persistence.AdminLogScanRecord(true, null, now, setOf("SUSPEND_USER"), emptySet(), emptySet(), 0), listOf(
            com.licencereclaim.persistence.AdminLogEventRow(
                "k1", "SUSPEND_USER", com.licencereclaim.google.AdminLogGroup.ACCOUNTS, now.minus(Duration.ofDays(10)),
                com.licencereclaim.persistence.AdminLogActorKind.UNKNOWN, null, null, com.licencereclaim.persistence.AdminLogTargetKind.SEAT, seat,
                emptyMap(), job, now,
            ),
        ))

        assertThat(seatRepo.pruneUnreferenced(now)).isZero()

        jdbc.sql("update admin_log_event set occurred_at = now() - interval '181 days' where tenant_id = ?").param(t).update()
        scheduler.pruneAdminLog()
        assertThat(jdbc.sql("select count(*) from admin_log_event where tenant_id = ?").param(t).query(Int::class.java).single()).isZero()
    }
}
