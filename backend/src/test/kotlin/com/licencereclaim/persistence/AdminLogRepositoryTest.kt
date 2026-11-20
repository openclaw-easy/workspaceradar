package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.google.AdminLogGroup
import com.licencereclaim.google.GoogleUser
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Spec 2026-11-19 (admin log) §1.3: one row per scan, one row per Google event, deduped across scans. */
class AdminLogRepositoryTest(
    @Autowired val repo: AdminLogRepository,
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val seats: SeatRepository,
    @Autowired val failures: com.licencereclaim.scan.ScanFailureWriter,
    @Autowired val jdbc: JdbcClient,
    @Autowired val mapper: com.fasterxml.jackson.databind.ObjectMapper,
) : PostgresTestBase() {
    private val end = Instant.parse("2026-11-19T08:00:00Z")

    private fun seat(tenantId: UUID, local: String): UUID = seats.upsertAll(tenantId, listOf(GoogleUser(
        id = "g-$local", primaryEmail = "$local@x.test", suspended = false, archived = false, orgUnitPath = "/",
        creationTime = Instant.parse("2024-01-01T00:00:00Z"), lastLoginTime = null,
    ))).values.single()

    private fun record(windowEnd: Instant = end, read: Set<String> = AdminLogEvents.NAMES.toSet(), fetched: Boolean = true) =
        AdminLogScanRecord(fetched, null, windowEnd, read, AdminLogEvents.NAMES.toSet() - read, emptySet(), 0)

    private fun row(job: UUID, name: String, at: Instant, target: UUID? = null, firstSeen: Instant = end, key: String = "$at|q|$name|0", details: Map<String, Any?> = emptyMap()) =
        AdminLogEventRow(
            key, name, AdminLogEvents.group(name)!!, at, AdminLogActorKind.UNKNOWN, null, null,
            if (target == null) AdminLogTargetKind.UNMATCHED else AdminLogTargetKind.SEAT, target, details, job, firstSeen,
        )

    @Test
    fun `a scan's read and its events are stored, and an event Google sends again is stored once`() {
        val t = tenants.create("C-al-1", "al-1.test").id
        val a = seat(t, "a")
        val j1 = jobs.create(t, 90).id
        val at = end.minus(Duration.ofDays(3))
        repo.save(t, j1, record(), listOf(row(j1, "SUSPEND_USER", at, a)))
        val j2 = jobs.create(t, 90).id
        repo.save(t, j2, record(end.plusSeconds(3600)), listOf(row(j2, "SUSPEND_USER", at, a, firstSeen = end.plusSeconds(3600))))

        val stored = jdbc.sql("select first_scan_job_id, first_seen_at from admin_log_event where tenant_id = ?").param(t)
            .query { rs, _ -> rs.getObject(1, UUID::class.java) to rs.getTimestamp(2).toInstant() }.list()
        assertThat(stored).containsExactly(j1 to end)
        assertThat(repo.scan(t, j1)!!.readEvents).hasSize(52)
        assertThat(repo.scan(t, j2)!!.windowEnd).isEqualTo(end.plusSeconds(3600))
    }

    @Test
    fun `a later scan fills a target it could not match, and changes nothing else`() {
        val t = tenants.create("C-al-2", "al-2.test").id
        val j1 = jobs.create(t, 90).id
        val at = end.minus(Duration.ofDays(3))
        repo.save(t, j1, record(), listOf(row(j1, "SUSPEND_USER", at, null, details = mapOf("x" to "first"))))
        val a = seat(t, "a")
        val j2 = jobs.create(t, 90).id
        repo.save(t, j2, record(), listOf(row(j2, "SUSPEND_USER", at, a, details = mapOf("x" to "second"))))

        val s = repo.view(t, repo.scan(t, j2)!!).single()
        assertThat(s.targetSeatId).isEqualTo(a)
        assertThat(s.targetKind).isEqualTo(AdminLogTargetKind.SEAT)
        assertThat(s.details).isEqualTo(mapOf("x" to "first"))
        assertThat(s.firstScanJobId).isEqualTo(j1)
    }

    @Test
    fun `a scan's view is the names it read, inside each group's window ending at its read`() {
        val t = tenants.create("C-al-3", "al-3.test").id
        val j = jobs.create(t, 90).id
        repo.save(t, j, record(read = AdminLogEvents.NAMES.toSet() - "DELETE_USER"), listOf(
            row(j, "SUSPEND_USER", end.minus(Duration.ofDays(179)), key = "in-180"),
            row(j, "SUSPEND_USER", end.minus(Duration.ofDays(181)), key = "out-180"),
            row(j, "CHANGE_APPLICATION_SETTING", end.minus(Duration.ofDays(34)), key = "in-35"),
            row(j, "CHANGE_APPLICATION_SETTING", end.minus(Duration.ofDays(36)), key = "out-35"),
            row(j, "DELETE_USER", end.minus(Duration.ofDays(1)), key = "unread-name"),
            row(j, "SUSPEND_USER", end.plusSeconds(60), key = "after-the-read"),
        ))

        assertThat(repo.view(t, repo.scan(t, j)!!).map { it.key }).containsExactly("in-35", "in-180")
        assertThat(repo.view(t, record(fetched = false))).isEmpty()
    }

    @Test
    fun `nothing is written behind a job no longer in flight, and failing a job clears its read but keeps the events`() {
        val t = tenants.create("C-al-4", "al-4.test").id
        val j = jobs.create(t, 90).id
        repo.save(t, j, record(), listOf(row(j, "SUSPEND_USER", end.minus(Duration.ofDays(1)))))

        assertThat(failures.failAndClear(t, j, "SCAN_ERROR", null)).isTrue()

        assertThat(repo.scan(t, j)).isNull()
        assertThat(jdbc.sql("select count(*) from admin_log_event where tenant_id = ?").param(t).query(Int::class.java).single()).isOne()
        assertThatThrownBy { repo.save(t, j, record(), emptyList()) }.isInstanceOf(JobNoLongerInFlightException::class.java)
    }

    @Test
    fun `earlier reads list only finished scans before the instant, newest first`() {
        val t = tenants.create("C-al-5", "al-5.test").id
        val done = jobs.create(t, 90).id
        repo.save(t, done, record(end.minus(Duration.ofDays(7))), emptyList())
        jobs.markFinished(t, done, ScanStatus.COMPLETE, null)
        val running = jobs.create(t, 90).id
        repo.save(t, running, record(end.minus(Duration.ofDays(1))), emptyList())

        assertThat(repo.earlierReads(t, end).map { it.scanJobId }).containsExactly(done)
        assertThat(repo.earlierReads(t, end.minus(Duration.ofDays(8)))).isEmpty()
    }

    @Test
    fun `events past their group's window are pruned, settings at 35 days and the rest at 180`() {
        val t = tenants.create("C-al-6", "al-6.test").id
        val j = jobs.create(t, 90).id
        repo.save(t, j, record(), listOf(
            row(j, "SUSPEND_USER", end.minus(Duration.ofDays(179)), key = "keep-180"),
            row(j, "SUSPEND_USER", end.minus(Duration.ofDays(181)), key = "drop-180"),
            row(j, "CHANGE_APPLICATION_SETTING", end.minus(Duration.ofDays(34)), key = "keep-35"),
            row(j, "CHANGE_APPLICATION_SETTING", end.minus(Duration.ofDays(36)), key = "drop-35"),
        ))

        assertThat(repo.pruneOutsideWindows(end)).isEqualTo(2)
        assertThat(jdbc.sql("select event_key from admin_log_event where tenant_id = ? order by event_key").param(t).query(String::class.java).list())
            .containsExactly("keep-180", "keep-35")
    }

    @Test
    fun `details too large for the column are kept as an omitted note`() {
        val t = tenants.create("C-al-7", "al-7.test").id
        val j = jobs.create(t, 90).id
        repo.save(t, j, record(), listOf(row(j, "CHANGE_APPLICATION_SETTING", end.minus(Duration.ofDays(1)), details = mapOf("v" to "x".repeat(5000)))))

        assertThat(repo.view(t, repo.scan(t, j)!!).single().details).isEqualTo(mapOf("omitted" to true))
    }

    private fun jsonbTextBytes(details: Map<String, Any?>): Int =
        jdbc.sql("select octet_length(?::jsonb::text)").param(mapper.writeValueAsString(details)).query(Int::class.java).single()

    private fun storedDetails(details: Map<String, Any?>): Map<String, Any?> {
        val t = tenants.create("C-al-size-${UUID.randomUUID()}", "al-size.test").id
        val j = jobs.create(t, 90).id
        repo.save(t, j, record(), listOf(row(j, "CHANGE_APPLICATION_SETTING", end.minus(Duration.ofDays(1)), details = details)))
        return repo.view(t, repo.scan(t, j)!!).single().details
    }

    @Test
    fun `details under the limit as compact JSON but over it as the column prints them are omitted, and the save succeeds`() {
        // 250 keys: jsonb prints ": " and ", ", about 500 bytes more than Jackson's compact form.
        val details = (0 until 250).associate { "k%03d".format(it) to "v".repeat(5) }
        assertThat(mapper.writeValueAsString(details).toByteArray(Charsets.UTF_8).size).isLessThan(AdminLogRepository.MAX_DETAILS_BYTES)
        assertThat(jsonbTextBytes(details)).isGreaterThan(AdminLogRepository.MAX_DETAILS_BYTES)

        assertThat(storedDetails(details)).isEqualTo(mapOf("omitted" to true))
    }

    @Test
    fun `the limit counts bytes, so multi-byte details under 4000 characters but over 4000 bytes are omitted, and ones that fit are kept`() {
        val over = mapOf("v" to "é".repeat(2500))
        assertThat(mapper.writeValueAsString(over).length).isLessThan(AdminLogRepository.MAX_DETAILS_BYTES)
        assertThat(jsonbTextBytes(over)).isGreaterThan(AdminLogRepository.MAX_DETAILS_BYTES)
        assertThat(storedDetails(over)).isEqualTo(mapOf("omitted" to true))

        val fits = mapOf("v" to "é".repeat(1990))
        assertThat(jsonbTextBytes(fits)).isLessThanOrEqualTo(AdminLogRepository.MAX_DETAILS_BYTES)
        assertThat(storedDetails(fits)).isEqualTo(fits)
    }

    @Test
    fun `a later scan that matches the actor to a seat makes it a seat actor and drops the outside domain`() {
        val t = tenants.create("C-al-8", "al-8.test").id
        val j1 = jobs.create(t, 90).id
        val at = end.minus(Duration.ofDays(2))
        val first = row(j1, "SUSPEND_USER", at).copy(actorKind = AdminLogActorKind.OUTSIDE, actorDomain = "partner.test")
        repo.save(t, j1, record(), listOf(first))
        val admin = seat(t, "admin")
        val j2 = jobs.create(t, 90).id
        repo.save(t, j2, record(), listOf(first.copy(actorKind = AdminLogActorKind.SEAT, actorSeatId = admin, actorDomain = null, firstScanJobId = j2)))

        val s = repo.view(t, repo.scan(t, j2)!!).single()
        assertThat(s.actorKind).isEqualTo(AdminLogActorKind.SEAT)
        assertThat(s.actorSeatId).isEqualTo(admin)
        assertThat(s.actorDomain).isNull()
        assertThat(s.firstScanJobId).isEqualTo(j1)
    }

    @Test
    fun `a seat named only as an event's actor is not pruned`() {
        val t = tenants.create("C-al-9", "al-9.test").id
        val admin = seat(t, "admin")
        val j = jobs.create(t, 90).id
        repo.save(t, j, record(), listOf(row(j, "SUSPEND_USER", end.minus(Duration.ofDays(2))).copy(actorKind = AdminLogActorKind.SEAT, actorSeatId = admin)))
        jdbc.sql("update seat set last_seen_at = now() - interval '400 days' where id = ?").param(admin).update()

        assertThat(seats.pruneUnreferenced(Instant.now())).isZero()

        jdbc.sql("delete from admin_log_event where tenant_id = ?").param(t).update()
        assertThat(seats.pruneUnreferenced(Instant.now())).isOne()
    }
}
