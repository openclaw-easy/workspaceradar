package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import javax.sql.DataSource

/**
 * V46 on a V45 database that holds scans, in a schema of its own (ruling 570): the marker is backfilled with `finished_at` for a
 * finished scan a finding names (created, last seen or resolved on it) and for each tenant's latest finished scan; every other
 * scan keeps it null.
 */
class V46MigrationTest : PostgresTestBase() {
    @Autowired lateinit var dataSource: DataSource
    @Autowired lateinit var shared: JdbcClient

    private val schema = "v46_hook_marker"
    private val now: Instant = Instant.now().truncatedTo(ChronoUnit.SECONDS)

    private fun flyway(target: String) = Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema)
        .locations("classpath:db/migration").target(target).load()

    private fun tenant(tag: String): UUID = UUID.randomUUID().also {
        shared.sql("insert into $schema.tenant (id, google_customer_id, primary_domain) values (?, ?, ?)").params(it, "C-$tag", "$tag.test").update()
    }

    private fun scan(tenant: UUID, status: String, daysAgo: Long, finished: Boolean = true): UUID = UUID.randomUUID().also {
        val started = now.minus(daysAgo, ChronoUnit.DAYS)
        shared.sql(
            "insert into $schema.scan_job (id, tenant_id, status, threshold_days, started_at, finished_at) values (?, ?, ?, 90, ?, ?)",
        ).params(it, tenant, status, Timestamp.from(started), if (finished) Timestamp.from(started.plusSeconds(600)) else null).update()
    }

    private fun finding(tenant: UUID, first: UUID, last: UUID = first, resolvedBy: UUID? = null) = shared.sql(
        """insert into $schema.agent_finding (id, tenant_id, kind, subject_type, finding_key, confidence, first_seen_at, last_seen_at,
                                              first_scan_job_id, last_scan_job_id, resolved_at, resolved_by_scan_job_id)
           values (?, ?, 'DORMANT_SEAT', 'DOMAIN', ?, 'HIGH', now(), now(), ?, ?, ?, ?)""",
    ).params(UUID.randomUUID(), tenant, "k-${UUID.randomUUID()}", first, last, resolvedBy?.let { Timestamp.from(now) }, resolvedBy).update()

    private fun marker(job: UUID): Instant? =
        shared.sql("select agent_reconciled_at from $schema.scan_job where id = ?").param(job).query { rs, _ -> rs.getTimestamp(1)?.toInstant() }.single()

    private fun finishedAt(job: UUID): Instant =
        shared.sql("select finished_at from $schema.scan_job where id = ?").param(job).query { rs, _ -> rs.getTimestamp(1).toInstant() }.single()

    @Test
    fun `backfills the marker for scans a finding names and each tenant's latest finished scan, and nothing else`() {
        shared.sql("drop schema if exists $schema cascade").update()
        try {
            flyway("45").migrate()
            val a = tenant("v46-a")
            val firstSeen = scan(a, "COMPLETE", daysAgo = 30)
            val lastSeen = scan(a, "PARTIAL", daysAgo = 23)
            val resolved = scan(a, "COMPLETE", daysAgo = 16)
            val untouched = scan(a, "COMPLETE", daysAgo = 9)
            val latestClean = scan(a, "COMPLETE", daysAgo = 2)
            val failedNewer = scan(a, "FAILED", daysAgo = 1)
            val inFlight = scan(a, "ROSTER_READY", daysAgo = 0, finished = false)
            finding(a, first = firstSeen, last = lastSeen)
            finding(a, first = firstSeen, last = firstSeen, resolvedBy = resolved)
            // A failed scan a finding names (impossible from the hook, which skips failed scans) is still not marked.
            finding(a, first = failedNewer)

            val b = tenant("v46-b")
            val bOld = scan(b, "COMPLETE", daysAgo = 10)
            val bLatest = scan(b, "PARTIAL", daysAgo = 3)
            val c = tenant("v46-c")
            val cOnlyFailed = scan(c, "FAILED", daysAgo = 1)

            flyway("46").migrate()

            listOf(firstSeen, lastSeen, resolved, latestClean, bLatest).forEach { job ->
                assertThat(marker(job)).describedAs("marked: $job").isEqualTo(finishedAt(job))
            }
            listOf(untouched, failedNewer, inFlight, bOld, cOnlyFailed).forEach { job ->
                assertThat(marker(job)).describedAs("not marked: $job").isNull()
            }
        } finally {
            shared.sql("drop schema if exists $schema cascade").update()
        }
    }
}
