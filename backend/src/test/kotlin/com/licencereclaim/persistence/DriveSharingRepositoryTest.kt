package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.scan.RetentionScheduler
import com.licencereclaim.scan.ScanFailureWriter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/** Drive sharing spec §4.4 and §4.5: one row per scan, one per owner, tenant-scoped, and kept no longer than the spec says. */
class DriveSharingRepositoryTest(
    @Autowired val repo: DriveSharingRepository,
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val seats: SeatRepository,
    @Autowired val failures: ScanFailureWriter,
    @Autowired val retention: RetentionScheduler,
    @Autowired val jdbc: JdbcClient,
) : PostgresTestBase() {
    private val end: Instant = Instant.now().truncatedTo(ChronoUnit.SECONDS)

    private fun seat(tenantId: UUID, local: String): UUID = seats.upsertAll(tenantId, listOf(GoogleUser(
        id = "g-$local", primaryEmail = "$local@x.test", suspended = false, archived = false, orgUnitPath = "/",
        creationTime = Instant.parse("2024-01-01T00:00:00Z"), lastLoginTime = null,
    ))).values.single()

    private fun record(
        windowEnd: Instant = end, fetched: Boolean = true, keys: List<String> = listOf("k2", "k1"), complete: Boolean = true,
        news: DriveNews = DriveNews(since = windowEnd.minus(Duration.ofDays(7)), firstLook = true, public = 2, link = 1, outside = 3, outsideDomains = 2, members = 1, incomplete = true, notCovered = listOf("1010020020")),
    ) = DriveSharingScanRecord(
        fetched = fetched, unavailableReason = if (fetched) null else "REFUSED:HTTP_403:forbidden",
        windowStart = windowEnd.minus(Duration.ofDays(30)), windowEnd = windowEnd,
        read = setOf("publish_change", "change_user_access"), partial = setOf("change_document_visibility"),
        unread = setOf("change_user_access_hierarchy_reconciled"), notReadable = setOf("change_document_access_scope_hierarchy_reconciled"),
        eventsSeen = 17, outsideOwnerEvents = 2,
        coverage = mapOf("1010020020" to SkuCoverage.SILENT, "1010020028" to SkuCoverage.LOGGED),
        news = news, boundaryKeys = keys, boundaryComplete = complete,
    )

    private fun owner(kind: DriveOwnerKind, seat: UUID?, domains: List<String> = emptyList(), public: Int = 1, members: List<String> = emptyList(), openDates: Boolean = true) = DriveOwnerRow(
        kind, seat, publicFiles = public, linkFiles = 2, publishedFiles = 0, outsideFiles = 3, viaFolder = 1, folders = 1, restrictedAgain = 0,
        outsideMembers = 0, outsideFileDomains = domains, moreFileDomains = 0, memberDomains = members, moreMemberDomains = 0, firstAt = end.minus(Duration.ofDays(5)), lastAt = end.minus(Duration.ofDays(1)),
        openFiles = public + 1, openViaFolder = 1, openFolders = 1,
        openFirstAt = end.minus(Duration.ofDays(4)).takeIf { openDates }, openLastAt = end.minus(Duration.ofDays(2)).takeIf { openDates },
    )

    private fun count(table: String, job: UUID) = jdbc.sql("select count(*) from $table where scan_job_id = ?").param(job).query(Int::class.java).single()

    @Test
    fun `a scan's read and its owners round-trip, domains sorted and capped at ten with the rest counted`() {
        val t = tenants.create("C-ds-1", "ds-1.test").id
        val a = seat(t, "a")
        val actor = seat(t, "actor")
        val j = jobs.create(t, 90).id
        val many = (1..13).map { "d$it.example" } + "D1.EXAMPLE"
        repo.save(t, j, record(), listOf(owner(DriveOwnerKind.SEAT, a, many, members = (1..12).map { "m$it.example" }), owner(DriveOwnerKind.SHARED_DRIVE, actor), owner(DriveOwnerKind.SHARED_DRIVE, null, openDates = false), owner(DriveOwnerKind.UNMATCHED, null)))

        val scan = repo.scan(t, j)!!
        assertThat(scan).isEqualTo(record().copy(boundaryKeys = listOf("k1", "k2")))
        val rows = repo.owners(t, j)
        assertThat(rows.map { it.kind to it.seatId }).containsExactlyInAnyOrder(
            DriveOwnerKind.SEAT to a, DriveOwnerKind.SHARED_DRIVE to actor, DriveOwnerKind.SHARED_DRIVE to null, DriveOwnerKind.UNMATCHED to null,
        )
        val seatRow = rows.single { it.kind == DriveOwnerKind.SEAT }
        assertThat(seatRow.outsideFileDomains).hasSize(10).isSorted().doesNotHaveDuplicates()
        assertThat(seatRow.moreFileDomains).isEqualTo(3)
        assertThat(seatRow.memberDomains).describedAs("each list capped on its own").hasSize(10)
        assertThat(seatRow.moreMemberDomains).isEqualTo(2)
        assertThat(seatRow.copy(outsideFileDomains = emptyList(), moreFileDomains = 0, memberDomains = emptyList(), moreMemberDomains = 0)).isEqualTo(owner(DriveOwnerKind.SEAT, a))
        // Final review 2: the open dates round-trip, and a row without any keeps none.
        assertThat(rows.single { it.kind == DriveOwnerKind.SHARED_DRIVE && it.seatId == null }).isEqualTo(owner(DriveOwnerKind.SHARED_DRIVE, null, openDates = false))

        // A second save of the same job replaces both.
        repo.save(t, j, record(fetched = false, keys = emptyList()), emptyList())
        assertThat(repo.scan(t, j)!!.fetched).isFalse()
        assertThat(repo.scan(t, j)!!.unavailableReason).isEqualTo("REFUSED:HTTP_403:forbidden")
        assertThat(repo.owners(t, j)).isEmpty()
    }

    @Test
    fun `more than a thousand boundary keys are not kept, and the boundary is then incomplete`() {
        val t = tenants.create("C-ds-2", "ds-2.test").id
        val j = jobs.create(t, 90).id
        repo.save(t, j, record(keys = (1..1001).map { "k$it" }), emptyList())
        assertThat(repo.scan(t, j)!!.boundaryKeys).isEmpty()
        assertThat(repo.scan(t, j)!!.boundaryComplete).isFalse()

        val j2 = jobs.create(t, 90).id
        repo.save(t, j2, record(keys = (1..1000).map { "k$it" }), emptyList())
        assertThat(repo.scan(t, j2)!!.boundaryKeys).hasSize(1000)
        assertThat(repo.scan(t, j2)!!.boundaryComplete).isTrue()
    }

    @Test
    fun `another tenant's scan reads as nothing`() {
        val t = tenants.create("C-ds-3", "ds-3.test").id
        val other = tenants.create("C-ds-3b", "ds-3b.test").id
        val a = seat(t, "a")
        val j = jobs.create(t, 90).id
        repo.save(t, j, record(), listOf(owner(DriveOwnerKind.SEAT, a)))
        assertThat(repo.scan(other, j)).isNull()
        assertThat(repo.owners(other, j)).isEmpty()
        assertThat(repo.driveUse(other, j)).isEqualTo(com.licencereclaim.persistence.DriveUse.NONE)
        jobs.markFinished(t, j, ScanStatus.COMPLETE, LocalDate.now())
        val later = jobs.create(other, 90).id
        assertThat(repo.previousFetched(other, later)).isNull()
    }

    @Test
    fun `the previous read is the latest earlier finished scan whose read was fetched`() {
        val t = tenants.create("C-ds-4", "ds-4.test").id
        fun scanAt(daysAgo: Long, status: ScanStatus?, fetched: Boolean = true): UUID {
            val j = jobs.create(t, 90).id
            jdbc.sql("update scan_job set started_at = ? where id = ?").params(Timestamp.from(end.minus(Duration.ofDays(daysAgo))), j).update()
            repo.save(t, j, record(windowEnd = end.minus(Duration.ofDays(daysAgo)), fetched = fetched), emptyList())
            if (status == ScanStatus.FAILED) jdbc.sql("update scan_job set status = 'FAILED' where id = ?").param(j).update()
            else if (status != null) jobs.markFinished(t, j, status, LocalDate.now())
            return j
        }
        val old = scanAt(20, ScanStatus.COMPLETE)
        val partial = scanAt(14, ScanStatus.PARTIAL)
        scanAt(10, ScanStatus.COMPLETE, fetched = false)
        scanAt(8, ScanStatus.FAILED)
        val current = scanAt(0, null)
        assertThat(repo.previousFetched(t, current)!!.windowEnd).isEqualTo(end.minus(Duration.ofDays(14)))
        assertThat(repo.previousFetched(t, partial)!!.windowEnd).isEqualTo(end.minus(Duration.ofDays(20)))
        assertThat(repo.previousFetched(t, old)).describedAs("a first look").isNull()
    }

    @Test
    fun `the probe's Drive activity is this scan's last Drive use per seat, and nothing else`() {
        val t = tenants.create("C-ds-5", "ds-5.test").id
        val a = seat(t, "a")
        val b = seat(t, "b")
        val j = jobs.create(t, 90).id
        fun activity(seat: UUID, key: String, at: Instant?) = jdbc.sql(
            "insert into seat_activity (id, tenant_id, scan_job_id, seat_id, signal_key, report_date, last_active_at) values (?, ?, ?, ?, ?, current_date, ?)",
        ).params(UUID.randomUUID(), t, j, seat, key, at?.let(Timestamp::from)).update()
        activity(a, "drive:timestamp_last_active_usage", end.minus(Duration.ofDays(3)))
        activity(a, "drive:timestamp_last_active_usage", end.minus(Duration.ofDays(1)))
        activity(a, "gmail:timestamp_last_interaction", end)
        activity(b, "drive:timestamp_last_active_usage", null)
        assertThat(repo.driveUse(t, j).lastActive).containsExactlyEntriesOf(mapOf(a to end.minus(Duration.ofDays(1))))
        assertThat(repo.driveUse(t, j).read).describedAs("both seats' Drive key was read; one used Drive").containsExactlyInAnyOrder(a, b)
    }

    @Test
    fun `a seat whose Drive key was read only on a partly landed date, or not at all, is not read (Batch A review 1)`() {
        val t = tenants.create("C-ds-5b", "ds-5b.test").id
        val a = seat(t, "a")
        val b = seat(t, "b")
        seat(t, "c")
        val j = jobs.create(t, 90).id
        jdbc.sql("update scan_job set partial_dates = array[current_date - 1] where id = ?").param(j).update()
        fun activity(seat: UUID, key: String, daysBack: Int) = jdbc.sql(
            "insert into seat_activity (id, tenant_id, scan_job_id, seat_id, signal_key, report_date, last_active_at) values (?, ?, ?, ?, ?, current_date - ?, null)",
        ).params(UUID.randomUUID(), t, j, seat, key, daysBack).update()
        activity(a, "drive:timestamp_last_active_usage", 0)
        activity(b, "drive:timestamp_last_active_usage", 1)
        val use = repo.driveUse(t, j)
        assertThat(use.read).containsExactly(a)
        assertThat(use.lastActive).isEmpty()
    }

    @Test
    fun `owner rows go 180 days after their read and boundary keys after 30, through the daily sweep`() {
        val t = tenants.create("C-ds-6", "ds-6.test").id
        val a = seat(t, "a")
        val old = jobs.create(t, 90).id
        val month = jobs.create(t, 90).id
        val fresh = jobs.create(t, 90).id
        repo.save(t, old, record(windowEnd = end.minus(Duration.ofDays(181))), listOf(owner(DriveOwnerKind.SEAT, a)))
        repo.save(t, month, record(windowEnd = end.minus(Duration.ofDays(31))), listOf(owner(DriveOwnerKind.SEAT, a)))
        repo.save(t, fresh, record(windowEnd = end.minus(Duration.ofDays(29))), listOf(owner(DriveOwnerKind.SEAT, a)))

        retention.pruneDriveSharing()

        assertThat(count("drive_sharing_owner", old)).isZero()
        assertThat(count("drive_sharing_owner", month)).isOne()
        assertThat(count("drive_sharing_owner", fresh)).isOne()
        assertThat(repo.scan(t, old)).describedAs("the scan row follows its scan").isNotNull()
        listOf(old, month).forEach {
            assertThat(repo.scan(t, it)!!.boundaryKeys).isEmpty()
            assertThat(repo.scan(t, it)!!.boundaryComplete).isFalse()
        }
        assertThat(repo.scan(t, fresh)!!.boundaryKeys).containsExactly("k1", "k2")
        assertThat(repo.scan(t, fresh)!!.boundaryComplete).isTrue()

        assertThat(repo.pruneOwners(end.minus(Duration.ofDays(30)))).isEqualTo(1)
        assertThat(repo.clearBoundaries(end)).isEqualTo(1)
    }

    @Test
    fun `a scan failed while finishing loses its rows, a pruned scan takes them along, and disconnect removes everything`() {
        val t = tenants.create("C-ds-7", "ds-7.test").id
        val a = seat(t, "a")
        val failed = jobs.create(t, 90).id
        repo.save(t, failed, record(), listOf(owner(DriveOwnerKind.SEAT, a)))
        assertThat(failures.failAndClear(t, failed, "SCAN_ERROR", null)).isTrue()
        assertThat(count("drive_sharing_scan", failed)).isZero()
        assertThat(count("drive_sharing_owner", failed)).isZero()

        val pruned = jobs.create(t, 90).id
        repo.save(t, pruned, record(), listOf(owner(DriveOwnerKind.SEAT, a)))
        jdbc.sql("delete from scan_job where id = ?").param(pruned).update()
        assertThat(count("drive_sharing_scan", pruned)).isZero()
        assertThat(count("drive_sharing_owner", pruned)).isZero()

        val kept = jobs.create(t, 90).id
        repo.save(t, kept, record(), listOf(owner(DriveOwnerKind.SEAT, a), owner(DriveOwnerKind.UNMATCHED, null)))
        tenants.delete(t)
        assertThat(count("drive_sharing_scan", kept)).isZero()
        assertThat(count("drive_sharing_owner", kept)).isZero()
    }

    @Test
    fun `a seat with sharing counts on a kept scan is not pruned`() {
        val t = tenants.create("C-ds-8", "ds-8.test").id
        val a = seat(t, "a")
        val j = jobs.create(t, 90).id
        repo.save(t, j, record(), listOf(owner(DriveOwnerKind.SEAT, a)))
        jdbc.sql("update seat set last_seen_at = ? where id = ?").params(Timestamp.from(end.minus(Duration.ofDays(400))), a).update()
        seats.pruneUnreferenced(end.minus(Duration.ofDays(365)))
        assertThat(seats.find(t, a)).isNotNull()
    }

    @Test
    fun `a save behind a finished job is refused`() {
        val t = tenants.create("C-ds-9", "ds-9.test").id
        val j = jobs.create(t, 90).id
        jobs.markFinished(t, j, ScanStatus.COMPLETE, LocalDate.now())
        org.assertj.core.api.Assertions.assertThatThrownBy { repo.save(t, j, record(), emptyList()) }.isInstanceOf(JobNoLongerInFlightException::class.java)
        assertThat(repo.scan(t, j)).isNull()
    }
}
