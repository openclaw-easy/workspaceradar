package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.google.TokenLogEvents
import com.licencereclaim.scan.RetentionScheduler
import com.licencereclaim.scan.ScanFailureWriter
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import javax.sql.DataSource

/** Token log spec §2.2 and §4, rulings 814 to 816: one row per scan, one per app, tenant-scoped, cleaned, pruned, and V49's checks. */
class TokenLogRepositoryTest(
    @Autowired val repo: TokenLogRepository,
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val failures: ScanFailureWriter,
    @Autowired val retention: RetentionScheduler,
    @Autowired val jdbc: JdbcClient,
    @Autowired val dataSource: DataSource,
) : PostgresTestBase() {
    private val end: Instant = Instant.now().truncatedTo(ChronoUnit.SECONDS)

    private fun record(windowEnd: Instant = end, fetched: Boolean = true) = TokenLogScanRecord(
        fetched = fetched, unavailableReason = if (fetched) null else "REFUSED:HTTP_403:forbidden",
        windowStart = windowEnd.minus(Duration.ofDays(30)), windowEnd = windowEnd,
        read = setOf("request", "revoke"), partial = setOf("authorize"), unread = emptySet(), notReadable = emptySet(),
        eventsSeen = 9, unattributedRequests = 1, unattributedGrants = 2, unattributedRevokes = 3, moreApps = 0,
    )

    private fun count(table: String, job: UUID) = jdbc.sql("select count(*) from $table where scan_job_id = ?").param(job).query(Int::class.java).single()

    @Test
    fun `saves and reads back the scan and its apps, replacing an earlier save, and cleans rows the table would refuse`() {
        val t = tenants.create("C-tl-1", "tl-1.test").id
        val job = jobs.create(t, 90).id
        val at = end.minus(Duration.ofDays(2))
        repo.save(t, job, record(), listOf(TokenAppRow("old", "Old", requests = 1, requesters = 1, lastRequestedAt = at)))
        repo.save(
            t, job, record(),
            listOf(
                TokenAppRow("111-zoom.apps.googleusercontent.com", "Zoom", requests = 3, requesters = 2, lastRequestedAt = at, revokes = 1, lastRevokedAt = at, unidentifiedRequests = 1),
                TokenAppRow("bad client id!", "  Slack  ", grants = 2, granters = 5, lastGrantedAt = at),
                TokenAppRow(null, null, requests = 1, lastRequestedAt = at),
                TokenAppRow("nothing", "Nothing"),
                TokenAppRow("dates-only", "Undated", requests = 2),
            ),
        )
        val scan = repo.scan(t, job)!!
        assertThat(scan.read).containsExactlyInAnyOrder("request", "revoke")
        assertThat(scan.partial).containsExactly("authorize")
        assertThat(scan.eventsSeen to scan.unattributedEvents).isEqualTo(9 to 6)
        assertThat(Triple(scan.unattributedRequests, scan.unattributedGrants, scan.unattributedRevokes)).describedAs("ruling 830: per name").isEqualTo(Triple(1, 2, 3))
        val apps = repo.apps(t, job)
        assertThat(apps.map { it.clientId to it.appName }).containsExactly("111-zoom.apps.googleusercontent.com" to "Zoom", null to "Slack")
        assertThat(apps[1].granters).describedAs("never more people than events").isEqualTo(2)
        assertThat(apps[0].lastRevokedAt).isEqualTo(at)
        assertThat(apps[0].unidentifiedRequests).describedAs("ruling 831").isOne()
        assertThat(repo.scan(t, UUID.randomUUID())).isNull()
        assertThat(repo.scan(tenants.create("C-tl-1b", "tl-1b.test").id, job)).describedAs("another tenant").isNull()
    }

    @Test
    fun `more apps than the cap are counted, a failed scan loses its rows, a pruned scan and old apps go, disconnect removes everything`() {
        val t = tenants.create("C-tl-2", "tl-2.test").id
        val at = end.minus(Duration.ofDays(1))
        val capped = jobs.create(t, 90).id
        repo.save(t, capped, record(), (1..203).map { TokenAppRow("app-$it", "App $it", grants = 1, granters = 1, lastGrantedAt = at) })
        assertThat(count("token_log_app", capped)).isEqualTo(TokenLogRepository.MAX_APPS)
        assertThat(repo.scan(t, capped)!!.moreApps).isEqualTo(3)

        val failed = jobs.create(t, 90).id
        repo.save(t, failed, record(), listOf(TokenAppRow("a", "A", requests = 1, requesters = 1, lastRequestedAt = at)))
        assertThat(failures.failAndClear(t, failed, "SCAN_ERROR", null)).isTrue()
        assertThat(count("token_log_scan", failed)).isZero()
        assertThat(count("token_log_app", failed)).isZero()

        val old = jobs.create(t, 90).id
        repo.save(t, old, record(windowEnd = end.minus(Duration.ofDays(181))), listOf(TokenAppRow("a", "A", requests = 1, requesters = 1, lastRequestedAt = at)))
        retention.pruneTokenLog()
        assertThat(count("token_log_app", old)).describedAs("ruling 816: 180 days after the read").isZero()
        assertThat(count("token_log_scan", old)).describedAs("the scan row follows its scan").isOne()
        assertThat(count("token_log_app", capped)).isEqualTo(TokenLogRepository.MAX_APPS)

        jdbc.sql("delete from scan_job where id = ?").param(capped).update()
        assertThat(count("token_log_app", capped)).isZero()
        jdbc.sql("delete from tenant where id = ?").param(t).update()
        assertThat(jdbc.sql("select count(*) from token_log_scan where tenant_id = ?").param(t).query(Int::class.java).single()).isZero()
    }

    @Test
    fun `V49 applies on a V48 database with rows, and its checks refuse what they guard`() {
        val schema = "v49_token_log"
        fun flyway(target: String) = Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema)
            .locations("classpath:db/migration").target(target).load()
        jdbc.sql("drop schema if exists $schema cascade").update()
        try {
            flyway("48").migrate()
            val tenant = UUID.randomUUID()
            val other = UUID.randomUUID()
            val job = UUID.randomUUID()
            jdbc.sql("insert into $schema.tenant (id, google_customer_id, primary_domain) values (?, 'C-v49', 'v49.test'), (?, 'C-v49b', 'v49b.test')").params(tenant, other).update()
            jdbc.sql("insert into $schema.scan_job (id, tenant_id, status, threshold_days) values (?, ?, 'COMPLETE', 90)").params(job, tenant).update()
            flyway("49").migrate()
            assertThat(jdbc.sql("select count(*) from $schema.scan_job").query(Int::class.java).single()).isOne()

            fun scanRow(extra: String = "", values: String = "", vararg params: Any) = jdbc.sql(
                "insert into $schema.token_log_scan (scan_job_id, tenant_id, fetched, window_start, window_end$extra) values (?, ?, true, now() - interval '30 days', now()$values)",
            ).params(job, tenant, *params).update()
            fun app(client: String?, name: String?, extra: String = ", requests, last_requested_at", values: String = ", 1, now()", vararg params: Any) = jdbc.sql(
                "insert into $schema.token_log_app (tenant_id, scan_job_id, client_id, app_name$extra) values (?, ?, ?, ?$values)",
            ).params(tenant, job, client, name, *params).update()
            fun refused(what: String, block: () -> Unit) =
                assertThatThrownBy { block() }.describedAs(what).isInstanceOf(DataIntegrityViolationException::class.java)

            scanRow()
            refused("a second row for the scan") { scanRow() }
            jdbc.sql("delete from $schema.token_log_scan").update()
            refused("negative events") { scanRow(", events_seen", ", ?", -1) }
            refused("a negative unattributed count") { scanRow(", unattributed_grants", ", ?", -1) }
            refused("a window ending before it starts") {
                jdbc.sql("insert into $schema.token_log_scan (scan_job_id, tenant_id, fetched, window_start, window_end) values (?, ?, true, now(), now() - interval '1 day')").params(job, tenant).update()
            }
            refused("another tenant's scan") {
                jdbc.sql("insert into $schema.token_log_scan (scan_job_id, tenant_id, fetched, window_start, window_end) values (?, ?, true, now(), now())").params(job, other).update()
            }

            app("zoom-id", "Zoom")
            app(null, "Slack")
            refused("the same app twice: nulls are not distinct") { app(null, "Slack") }
            refused("no client ID and no name") { app(null, null) }
            refused("a client ID with a space") { app("bad id", "X") }
            refused("an empty name") { app(null, "") }
            refused("a name over 200 characters") { app(null, "n".repeat(201)) }
            refused("nothing counted") { app("empty", "E", "", "") }
            refused("a count without its date") { app("x1", "X", ", requests", ", 1") }
            refused("a date without its count") { app("x2", "X", ", grants, last_revoked_at", ", 1, now()") }
            refused("more people than requests") { app("x3", "X", ", requests, requesters, last_requested_at", ", 1, 2, now()") }
            refused("more people than grants") { app("x4", "X", ", grants, granters, last_granted_at", ", 1, 2, now()") }
            refused("more unidentified requests than requests") { app("x6", "X", ", requests, unidentified_requests, last_requested_at", ", 1, 2, now()") }
            refused("more unidentified grants than grants") { app("x7", "X", ", grants, unidentified_grants, last_granted_at", ", 1, 2, now()") }
            refused("a negative removal count") { app("x5", "X", ", revokes, last_revoked_at, requests, last_requested_at", ", -1, now(), 2, now()") }
            refused("an app for another tenant's scan") {
                jdbc.sql("insert into $schema.token_log_app (tenant_id, scan_job_id, client_id, requests, last_requested_at) values (?, ?, 'o', 1, now())").params(other, job).update()
            }

            jdbc.sql("delete from $schema.scan_job where id = ?").param(job).update()
            assertThat(jdbc.sql("select count(*) from $schema.token_log_app").query(Int::class.java).single()).isZero()
        } finally {
            jdbc.sql("drop schema if exists $schema cascade").update()
        }
    }

    @Test
    fun `ruling 832 (review M8) - token_log_app has no index beyond its unique key, and no column that could carry a person or a scope`() {
        val indexes = jdbc.sql("select indexname from pg_indexes where schemaname = 'public' and tablename = 'token_log_app'").query(String::class.java).list()
        assertThat(indexes).containsExactly("token_log_app_key")
        val columns = jdbc.sql(
            "select column_name from information_schema.columns where table_schema = 'public' and table_name in ('token_log_scan', 'token_log_app')",
        ).query(String::class.java).list()
        assertThat(columns).noneMatch { it.contains("email") || it.contains("scope") || it.contains("actor") || it.contains("person") || it.contains("user") }
        assertThat(TokenLogEvents.PARAMETERS).doesNotContain("scope", "scope_data", "requester_email")
    }
}
