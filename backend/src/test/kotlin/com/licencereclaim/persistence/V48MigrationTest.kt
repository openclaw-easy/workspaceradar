package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.simple.JdbcClient
import java.util.UUID
import javax.sql.DataSource

/**
 * V48 (drive sharing spec §4.4) on a V47 database that already holds a tenant, a seat and a scan, in a schema of its own: the
 * existing rows are untouched, and each check refuses what it is there to refuse.
 */
class V48MigrationTest : PostgresTestBase() {
    @Autowired lateinit var dataSource: DataSource
    @Autowired lateinit var shared: JdbcClient

    private val schema = "v48_drive_sharing"

    private fun flyway(target: String) = Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema)
        .locations("classpath:db/migration").target(target).load()

    @Test
    fun `applies on a V47 database with rows, and its checks refuse what they guard`() {
        shared.sql("drop schema if exists $schema cascade").update()
        try {
            flyway("47").migrate()
            val tenant = UUID.randomUUID()
            val seat = UUID.randomUUID()
            val job = UUID.randomUUID()
            val otherTenant = UUID.randomUUID()
            shared.sql("insert into $schema.tenant (id, google_customer_id, primary_domain) values (?, 'C-v48', 'v48.test'), (?, 'C-v48b', 'v48b.test')")
                .params(tenant, otherTenant).update()
            shared.sql("insert into $schema.seat (id, tenant_id, google_user_id, primary_email, suspended, archived, org_unit_path, creation_time) values (?, ?, 'g-a', 'a@v48.test', false, false, '/', now())")
                .params(seat, tenant).update()
            shared.sql("insert into $schema.scan_job (id, tenant_id, status, threshold_days) values (?, ?, 'COMPLETE', 90)").params(job, tenant).update()

            flyway("48").migrate()

            assertThat(shared.sql("select count(*) from $schema.scan_job").query(Int::class.java).single()).isOne()
            fun scanRow(extra: String = "", values: String = "", vararg params: Any) = shared.sql(
                "insert into $schema.drive_sharing_scan (scan_job_id, tenant_id, fetched, window_start, window_end$extra) values (?, ?, true, now() - interval '30 days', now()$values)",
            ).params(job, tenant, *params).update()
            fun owner(kind: String, seatId: UUID?, extra: String = "", values: String = "", vararg params: Any) = shared.sql(
                "insert into $schema.drive_sharing_owner (tenant_id, scan_job_id, owner_kind, seat_id, first_at, last_at$extra) values (?, ?, ?, ?, now() - interval '1 day', now()$values)",
            ).params(tenant, job, kind, seatId, *params).update()
            fun refused(what: String, block: () -> Unit) =
                assertThatThrownBy { block() }.describedAs(what).isInstanceOf(DataIntegrityViolationException::class.java)

            scanRow()
            refused("a second row for the scan") { scanRow() }
            shared.sql("delete from $schema.drive_sharing_scan").update()
            refused("negative events") { scanRow(", events_seen", ", ?", -1) }
            refused("a boundary over a thousand keys") { scanRow(", boundary_keys", ", ?::text[]", (1..1001).map { "k$it" }.toTypedArray()) }
            refused("coverage over 2000 bytes") { scanRow(", coverage", ", ?::jsonb", "{\"x\":\"${"y".repeat(2100)}\"}") }
            refused("negative uncovered seats") { scanRow(", uncovered_seats", ", ?", -1) }
            refused("news over 1000 bytes") { scanRow(", news", ", ?::jsonb", "{\"x\":\"${"y".repeat(1100)}\"}") }
            refused("another tenant's scan") {
                shared.sql("insert into $schema.drive_sharing_scan (scan_job_id, tenant_id, fetched, window_start, window_end) values (?, ?, true, now(), now())")
                    .params(job, otherTenant).update()
            }

            owner("SEAT", seat)
            owner("UNMATCHED", null)
            owner("SHARED_DRIVE", null)
            owner("SHARED_DRIVE", seat)
            refused("a second unmatched row: nulls are not distinct") { owner("UNMATCHED", null) }
            refused("a second shared drive row without a seat") { owner("SHARED_DRIVE", null) }
            shared.sql("delete from $schema.drive_sharing_owner").update()
            refused("SEAT without a seat") { owner("SEAT", null) }
            refused("UNMATCHED with a seat") { owner("UNMATCHED", seat) }
            refused("an unknown kind") { owner("FOLDER", null) }
            refused("a negative count") { owner("SEAT", seat, ", public_files", ", ?", -1) }
            refused("a negative open-file count") { owner("SEAT", seat, ", open_files", ", ?", -1) }
            refused("a negative open folder count") { owner("SEAT", seat, ", open_via_folder", ", ?", -1) }
            refused("a negative open folders count") { owner("SEAT", seat, ", open_folders", ", ?", -1) }
            refused("an open first date without its last") { owner("SEAT", seat, ", open_first_at", ", now()") }
            refused("an open last date without its first") { owner("SEAT", seat, ", open_last_at", ", now()") }
            refused("open first after open last") { owner("SEAT", seat, ", open_first_at, open_last_at", ", now(), now() - interval '1 day'") }
            refused("eleven member domains") { owner("SEAT", seat, ", member_domains", ", ?::text[]", (1..11).map { "d$it.example" }.toTypedArray()) }
            refused("a member domain over 253 characters") { owner("SEAT", seat, ", member_domains", ", ?::text[]", arrayOf("${"a".repeat(250)}.com")) }
            refused("a negative member domain count") { owner("SEAT", seat, ", more_member_domains", ", ?", -1) }
            refused("eleven domains") { owner("SEAT", seat, ", outside_file_domains", ", ?::text[]", (1..11).map { "d$it.example" }.toTypedArray()) }
            refused("a domain over 253 characters") { owner("SEAT", seat, ", outside_file_domains", ", ?::text[]", arrayOf("${"a".repeat(250)}.com")) }
            owner("SEAT", seat, ", outside_file_domains", ", ?::text[]", arrayOf("${"a".repeat(249)}.com", "b.example"))
            owner("SHARED_DRIVE", seat, ", open_first_at, open_last_at", ", now() - interval '2 days', now()")
            refused("a seat of another tenant") {
                shared.sql("insert into $schema.drive_sharing_owner (tenant_id, scan_job_id, owner_kind, seat_id, first_at, last_at) values (?, ?, 'SEAT', ?, now(), now())")
                    .params(otherTenant, job, seat).update()
            }
            refused("first after last") {
                shared.sql("insert into $schema.drive_sharing_owner (tenant_id, scan_job_id, owner_kind, seat_id, first_at, last_at) values (?, ?, 'UNMATCHED', null, now(), now() - interval '1 day')")
                    .params(tenant, job).update()
            }

            // Deleting the seat takes its rows; deleting the scan takes the rest.
            shared.sql("delete from $schema.seat where id = ?").param(seat).update()
            assertThat(shared.sql("select count(*) from $schema.drive_sharing_owner").query(Int::class.java).single()).isZero()
            scanRow()
            owner("UNMATCHED", null)
            shared.sql("delete from $schema.scan_job where id = ?").param(job).update()
            assertThat(shared.sql("select count(*) from $schema.drive_sharing_owner").query(Int::class.java).single()).isZero()
            assertThat(shared.sql("select count(*) from $schema.drive_sharing_scan").query(Int::class.java).single()).isZero()
        } finally {
            shared.sql("drop schema if exists $schema cascade").update()
        }
    }
}
