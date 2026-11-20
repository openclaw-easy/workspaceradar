package com.licencereclaim.adminlog

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.google.AdminLogGroup
import com.licencereclaim.persistence.AdminLogActorKind
import com.licencereclaim.persistence.AdminLogEventRow
import com.licencereclaim.persistence.AdminLogRepository
import com.licencereclaim.persistence.AdminLogScanRecord
import com.licencereclaim.persistence.AdminLogTargetKind
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.scan.ScanFailureWriter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration
import java.time.Instant

/** Ruling 199 through the database: a failed scan in between never makes an event new twice, or never. */
class AdminLogReaderTest(
    @Autowired val reader: AdminLogReader,
    @Autowired val repo: AdminLogRepository,
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val failures: ScanFailureWriter,
    @Autowired val seats: com.licencereclaim.persistence.SeatRepository,
) : PostgresTestBase() {
    private val t0 = Instant.parse("2026-11-05T08:00:00Z")
    private fun read(at: Instant) = AdminLogScanRecord(true, null, at, AdminLogEvents.NAMES.toSet(), emptySet(), emptySet(), 0)
    private fun row(job: java.util.UUID, key: String, at: Instant, firstSeen: Instant) = AdminLogEventRow(
        key, "SUSPEND_USER", AdminLogGroup.ACCOUNTS, at, AdminLogActorKind.UNKNOWN, null, null, AdminLogTargetKind.UNMATCHED, null, emptyMap(), job, firstSeen,
    )

    @Test
    fun `a scan that failed in between leaves each event new on exactly one finished scan`() {
        val tenant = tenants.create("C-alr-1", "alr-1.test").id
        val p = jobs.create(tenant, 90).id
        repo.save(tenant, p, read(t0), listOf(row(p, "old", t0.minus(Duration.ofDays(1)), t0)))
        jobs.markFinished(tenant, p, ScanStatus.COMPLETE, null)

        val f = jobs.create(tenant, 90).id
        val fEnd = t0.plus(Duration.ofDays(2))
        repo.save(tenant, f, read(fEnd), listOf(row(f, "lagged", t0.minusSeconds(600), fEnd), row(f, "after", t0.plus(Duration.ofDays(1)), fEnd)))
        failures.failAndClear(tenant, f, "SCAN_ERROR", null)

        val s = jobs.create(tenant, 90).id
        val sEnd = t0.plus(Duration.ofDays(7))
        repo.save(tenant, s, read(sEnd), listOf(row(s, "lagged", t0.minusSeconds(600), sEnd), row(s, "after", t0.plus(Duration.ofDays(1)), sEnd), row(s, "old", t0.minus(Duration.ofDays(1)), sEnd)))
        jobs.markFinished(tenant, s, ScanStatus.COMPLETE, null)

        assertThat(reader.newOn(tenant, s).map { it.key }).containsExactlyInAnyOrder("lagged", "after")
        assertThat(reader.newOn(tenant, f)).describedAs("a failed scan has no read to speak from").isEmpty()
        // P asked again after F stored the lagged event: it is S's, not P's as well (P's first look is the 7 days before it).
        assertThat(reader.newOn(tenant, p).map { it.key }).containsExactly("old")
    }

    @Test
    fun `a scan that failed between two finished scans, inside the hour before the second, never makes an event new twice`() {
        val tenant = tenants.create("C-alr-2", "alr-2.test").id
        // P-prime: the first finished read.
        val pPrime = jobs.create(tenant, 90).id
        repo.save(tenant, pPrime, read(t0), emptyList())
        jobs.markFinished(tenant, pPrime, ScanStatus.COMPLETE, null)

        // F read the log half an hour before P, stored an event of the hour before P, and failed.
        val pEnd = t0.plus(Duration.ofDays(7))
        val fEnd = pEnd.minus(Duration.ofMinutes(30))
        val inOverlap = pEnd.minus(Duration.ofMinutes(40))
        val f = jobs.create(tenant, 90).id
        repo.save(tenant, f, read(fEnd), listOf(row(f, "in-overlap", inOverlap, fEnd)))
        failures.failAndClear(tenant, f, "SCAN_ERROR", null)

        // P read the same event (first-seen stays F's) and finished.
        val p = jobs.create(tenant, 90).id
        repo.save(tenant, p, read(pEnd), listOf(row(p, "in-overlap", inOverlap, pEnd)))
        jobs.markFinished(tenant, p, ScanStatus.COMPLETE, null)

        // S reads it again a week later, with an event Google lagged on in the hour before P.
        val sEnd = pEnd.plus(Duration.ofDays(7))
        val laggedAt = pEnd.minus(Duration.ofMinutes(10))
        val s = jobs.create(tenant, 90).id
        repo.save(tenant, s, read(sEnd), listOf(row(s, "in-overlap", inOverlap, sEnd), row(s, "lagged", laggedAt, sEnd)))
        jobs.markFinished(tenant, s, ScanStatus.COMPLETE, null)

        assertThat(reader.newOn(tenant, p).map { it.key }).containsExactly("in-overlap")
        assertThat(reader.newOn(tenant, s).map { it.key }).containsExactly("lagged")
        assertThat(reader.newOn(tenant, f)).isEmpty()
    }

    @Test
    fun `the reader gives a scan's record and view, and nothing for a scan with no read`() {
        val tenant = tenants.create("C-alr-3", "alr-3.test").id
        val j = jobs.create(tenant, 90).id
        repo.save(tenant, j, read(t0), listOf(row(j, "one", t0.minusSeconds(60), t0)))
        assertThat(reader.scan(tenant, j)?.windowEnd).isEqualTo(t0)
        assertThat(reader.view(tenant, j).map { it.key }).containsExactly("one")

        val none = jobs.create(tenant, 90).id
        assertThat(reader.scan(tenant, none)).isNull()
        assertThat(reader.view(tenant, none)).isEmpty()
        assertThat(reader.newOn(tenant, none)).isEmpty()

        val unavailable = jobs.create(tenant, 90).id
        repo.save(tenant, unavailable, AdminLogScanRecord(false, "FORBIDDEN", t0.plusSeconds(60), emptySet(), AdminLogEvents.NAMES.toSet(), emptySet(), 0), emptyList())
        assertThat(reader.newOn(tenant, unavailable)).describedAs("the whole log unknown is never new events").isEmpty()
    }

    @Test
    fun `finding dates never come from a log that was not read, and a seat-kind row without a seat is skipped`() {
        val tenant = tenants.create("C-alr-fd", "alr-fd.test").id
        val unread = jobs.create(tenant, 90).id
        repo.save(tenant, unread, AdminLogScanRecord(false, "NO_ACCESS", t0, emptySet(), emptySet(), emptySet(), 0), emptyList())
        jobs.markFinished(tenant, unread, ScanStatus.PARTIAL, null)
        assertThat(reader.findingDates(tenant, unread, java.time.ZoneOffset.UTC)).isEqualTo(AdminLogFindingDates(emptyMap(), emptyMap()))

        val read = jobs.create(tenant, 90).id
        val seatKindWithoutSeat = row(read, "del", t0.minusSeconds(60), t0).copy(name = "DELETE_USER", targetKind = AdminLogTargetKind.SEAT)
        repo.save(tenant, read, read(t0.plus(Duration.ofDays(1))), listOf(seatKindWithoutSeat))
        jobs.markFinished(tenant, read, ScanStatus.COMPLETE, null)
        assertThat(reader.findingDates(tenant, read, java.time.ZoneOffset.UTC)).isEqualTo(AdminLogFindingDates(emptyMap(), emptyMap()))
    }

    @Test
    fun `finding dates from stored rows, latest event wins, only new grants, only seat targets, in the tenant's day`() {
        val tenant = tenants.create("C-alr-fd2", "alr-fd2.test").id
        val ids = seats.upsertAll(tenant, (1..4).map { com.licencereclaim.google.GoogleUser("u$it", "u$it@t.test", false, false, "/", Instant.parse("2024-01-01T00:00:00Z"), null) })
        val (s1, s2, s3, s4) = listOf("u1", "u2", "u3", "u4").map { ids.getValue(it) }
        val pEnd = Instant.parse("2026-11-10T08:00:00Z")
        val sEnd = Instant.parse("2026-11-17T08:00:00Z")
        fun ev(job: java.util.UUID, key: String, name: String, at: Instant, seat: java.util.UUID?, kind: AdminLogTargetKind = AdminLogTargetKind.SEAT, seen: Instant) =
            AdminLogEventRow(key, name, AdminLogEvents.group(name)!!, at, AdminLogActorKind.UNKNOWN, null, null, kind, seat, emptyMap(), job, seen)
        val grantOld = Instant.parse("2026-11-09T12:00:00Z")

        val p = jobs.create(tenant, 90).id
        repo.save(tenant, p, read(pEnd), listOf(ev(p, "g3", "ASSIGN_ROLE", grantOld, s3, seen = pEnd)))
        jobs.markFinished(tenant, p, ScanStatus.COMPLETE, null)

        val s = jobs.create(tenant, 90).id
        repo.save(tenant, s, read(sEnd), listOf(
            ev(s, "g3", "ASSIGN_ROLE", grantOld, s3, seen = sEnd),
            ev(s, "g2", "GRANT_ADMIN_PRIVILEGE", Instant.parse("2026-11-14T23:30:00Z"), s2, seen = sEnd),
            ev(s, "d1a", "DELETE_USER", Instant.parse("2026-11-11T10:00:00Z"), s1, seen = sEnd),
            ev(s, "d1b", "DELETE_USER", Instant.parse("2026-11-14T23:30:00Z"), s1, seen = sEnd),
            ev(s, "d4", "DELETE_USER", Instant.parse("2026-11-15T10:00:00Z"), s4, AdminLogTargetKind.UNMATCHED, seen = sEnd),
        ))
        jobs.markFinished(tenant, s, ScanStatus.COMPLETE, null)

        val dates = reader.findingDates(tenant, s, java.time.ZoneId.of("Europe/Berlin"))
        assertThat(dates.deletedOn).describedAs("latest wins, 23:30Z is already the 15th in Berlin, a non-seat target is out")
            .isEqualTo(mapOf(s1 to java.time.LocalDate.of(2026, 11, 15)))
        assertThat(dates.grantedOn).describedAs("the grant new on this scan, in Berlin's day; the older one is not new")
            .isEqualTo(mapOf(s2 to java.time.LocalDate.of(2026, 11, 15)))
        assertThat(reader.findingDates(tenant, s, java.time.ZoneOffset.UTC).deletedOn).isEqualTo(mapOf(s1 to java.time.LocalDate.of(2026, 11, 14)))
    }
}
