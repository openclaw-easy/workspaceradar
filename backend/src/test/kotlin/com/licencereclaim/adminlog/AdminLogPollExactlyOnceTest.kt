package com.licencereclaim.adminlog

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.persistence.AdminLogActorKind
import com.licencereclaim.persistence.AdminLogEventRow
import com.licencereclaim.persistence.AdminLogPollRepository
import com.licencereclaim.persistence.AdminLogRepository
import com.licencereclaim.persistence.AdminLogScanRecord
import com.licencereclaim.persistence.AdminLogTargetKind
import com.licencereclaim.persistence.PollStoreOutcome
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.TenantRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/**
 * Admin-log poll spec (2026-11-21) §3, rulings 863 to 865: an event the daily read stores first is new on the next finished scan
 * that reads its name, exactly once, and the scan before keeps its own news. Through the database, as a poll and the scans
 * around it store them.
 */
class AdminLogPollExactlyOnceTest(
    @Autowired val reader: AdminLogReader,
    @Autowired val repo: AdminLogRepository,
    @Autowired val polls: AdminLogPollRepository,
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
) : PostgresTestBase() {
    private val t0 = Instant.parse("2026-11-10T08:00:00Z")
    private val pollAt = t0.plus(Duration.ofDays(1))
    private val sEnd = t0.plus(Duration.ofDays(7))
    private val all = AdminLogEvents.NAMES.toSet()
    private fun read(at: Instant, unread: Set<String> = emptySet()) = AdminLogScanRecord(true, null, at, all - unread, unread, emptySet(), 0)

    private fun row(job: UUID, key: String, name: String, at: Instant, firstSeen: Instant, actor: AdminLogActorKind = AdminLogActorKind.UNKNOWN) = AdminLogEventRow(
        key, name, AdminLogEvents.group(name)!!, at, actor, null, null, AdminLogTargetKind.UNMATCHED, null, emptyMap(), job, firstSeen,
    )

    /** A scan that reads [events] (stored with its own first-seen, as the stage writes them) and finishes. */
    private fun scan(tenant: UUID, end: Instant, events: List<Pair<String, Pair<String, Instant>>>, unread: Set<String> = emptySet()): UUID {
        val j = jobs.create(tenant, 90).id
        repo.save(tenant, j, read(end, unread), events.filter { it.second.first !in unread }.map { (k, v) -> row(j, k, v.first, v.second, end) })
        jobs.markFinished(tenant, j, ScanStatus.COMPLETE, null)
        return j
    }

    /** The daily read at [at], based on the latest finished scan [base], storing [events] first-seen at [at]. */
    private fun poll(tenant: UUID, base: UUID, at: Instant, events: List<Pair<String, Pair<String, Instant>>>) {
        val day = LocalDate.ofInstant(at, ZoneOffset.UTC)
        assertThat(polls.claim(tenant, day, base, at)).isTrue()
        assertThat(polls.store(tenant, day, base, t0.minus(Duration.ofHours(1)), read(at), events.map { (k, v) -> row(base, k, v.first, v.second, at) }))
            .isEqualTo(PollStoreOutcome.STORED)
    }

    @Test
    fun `an event the poll stored first is new on the next scan once, a lagged one too, and the scan before keeps its news`() {
        val t = tenants.create("C-poll-once", "poll-once.test").id
        val before = "SUSPEND_USER" to t0.minus(Duration.ofDays(1))
        val p = scan(t, t0, listOf("before" to before))
        val afterP = "ASSIGN_ROLE" to t0.plus(Duration.ofHours(12))
        // Google landed it late: P read the log ten minutes after it happened and did not see it.
        val lagged = "CREATE_EMAIL_MONITOR" to t0.minus(Duration.ofMinutes(10))
        val warning = "account_disabled_hijacked" to t0.plus(Duration.ofHours(20))
        val newsOfPBefore = reader.newOn(t, p).map { it.key }
        poll(t, p, pollAt, listOf("afterP" to afterP, "lagged" to lagged, "warning" to warning))

        assertThat(reader.newOn(t, p).map { it.key }).describedAs("the base scan's news never moves").isEqualTo(newsOfPBefore).containsExactly("before")
        assertThat(reader.view(t, p).map { it.key }).describedAs("the lagged event is a true fact in P's view").contains("lagged")

        val later = "SUSPEND_USER" to t0.plus(Duration.ofDays(3))
        val s = scan(t, sEnd, listOf("before" to before, "afterP" to afterP, "lagged" to lagged, "warning" to warning, "later" to later))
        // Google's warnings are the login partition's (ruling 402): counted by `flagged`, below.
        assertThat(reader.newOn(t, s).map { it.key }).containsExactlyInAnyOrder("afterP", "lagged", "later")
        val s2 = scan(t, sEnd.plus(Duration.ofDays(7)), listOf("before" to before, "afterP" to afterP, "lagged" to lagged, "warning" to warning, "later" to later))
        assertThat(reader.newOn(t, s2)).describedAs("nothing twice").isEmpty()

        // The briefing's parts count them on S, once.
        val tenant = tenants.find(t)!!
        val briefing = reader.briefing(tenant, jobs.find(t, s)!!)
        assertThat(briefing.adminGrants).isEqualTo(1)
        assertThat(briefing.emailMonitors).isEqualTo(1)
        assertThat(briefing.suspended).isEqualTo(1)
        assertThat(reader.flagged(tenant, jobs.find(t, s)!!).hijacked).isEqualTo(1)
        assertThat(reader.briefing(tenant, jobs.find(t, s2)!!).empty).isTrue()
        assertThat(reader.flagged(tenant, jobs.find(t, s2)!!).empty).isTrue()
        assertThat(reader.briefing(tenant, jobs.find(t, p)!!).emailMonitors).describedAs("P never counts the lagged monitor").isZero()
    }

    @Test
    fun `a name the next scan cannot read is reported by the scan after it, once`() {
        val t = tenants.create("C-poll-unread", "poll-unread.test").id
        val p = scan(t, t0, emptyList())
        val monitor = "CREATE_EMAIL_MONITOR" to t0.plus(Duration.ofHours(12))
        poll(t, p, pollAt, listOf("monitor" to monitor))
        val s = scan(t, sEnd, listOf("monitor" to monitor), unread = setOf("CREATE_EMAIL_MONITOR"))
        assertThat(reader.newOn(t, s)).isEmpty()
        val s2 = scan(t, sEnd.plus(Duration.ofDays(7)), listOf("monitor" to monitor))
        assertThat(reader.newOn(t, s2).map { it.key }).containsExactly("monitor")
        val s3 = scan(t, sEnd.plus(Duration.ofDays(14)), listOf("monitor" to monitor))
        assertThat(reader.newOn(t, s3)).isEmpty()
    }

    @Test
    fun `a poll is never an earlier read, and the findings' grant date comes from the next scan`() {
        val t = tenants.create("C-poll-dates", "poll-dates.test").id
        val p = scan(t, t0, emptyList())
        poll(t, p, pollAt, emptyList())
        assertThat(repo.earlierReads(t, sEnd).map { it.scanJobId }).containsExactly(p)

        val seat = UUID.randomUUID()
        jdbc.sql(
            """insert into seat (id, tenant_id, google_user_id, primary_email, suspended, archived, org_unit_path, creation_time) values (?, ?, 'u-1', 'a@poll-dates.test', false, false, '/', now())""",
        ).params(seat, t).update()
        val grantAt = t0.plus(Duration.ofHours(30))
        val day = LocalDate.ofInstant(pollAt.plus(Duration.ofDays(1)), ZoneOffset.UTC)
        assertThat(polls.claim(t, day, p, pollAt.plus(Duration.ofDays(1)))).isTrue()
        polls.store(t, day, p, t0, read(pollAt.plus(Duration.ofDays(1))),
            listOf(row(p, "grant", "ASSIGN_ROLE", grantAt, pollAt.plus(Duration.ofDays(1))).copy(targetKind = AdminLogTargetKind.SEAT, targetSeatId = seat)))
        val s = scan(t, sEnd, emptyList())
        assertThat(reader.findingDates(t, s, ZoneOffset.UTC).grantedOn).containsEntry(seat, LocalDate.ofInstant(grantAt, ZoneOffset.UTC))
        assertThat(reader.findingDates(t, p, ZoneOffset.UTC).grantedOn).isEmpty()
    }

    @Autowired lateinit var jdbc: org.springframework.jdbc.core.simple.JdbcClient
}
