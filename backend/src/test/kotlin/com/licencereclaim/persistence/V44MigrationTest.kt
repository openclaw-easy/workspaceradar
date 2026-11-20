package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.util.UUID
import javax.sql.DataSource

/**
 * V44 on a V43 database that holds rows, in a schema of its own: old hygiene rows read as unknown, the widened admin-log
 * group check takes `GOOGLE_FLAGGED` and still refuses a group nobody defined.
 */
class V44MigrationTest : PostgresTestBase() {
    @Autowired lateinit var dataSource: DataSource
    @Autowired lateinit var shared: JdbcClient

    private val schema = "v44_hygiene_extras"

    private fun flyway(target: String) = Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema)
        .locations("classpath:db/migration").target(target).load()

    private fun event(tenant: UUID, job: UUID, key: String, group: String) = shared.sql(
        """insert into $schema.admin_log_event (tenant_id, event_key, event_name, event_group, occurred_at, actor_kind, target_kind,
                                                first_scan_job_id, first_seen_at)
           values (?, ?, 'suspicious_login', ?, now(), 'UNKNOWN', 'UNMATCHED', ?, now())""",
    ).params(tenant, key, group, job).update()

    @Test
    fun `applies over V43 rows, which read as unknown, and the group check is wider by exactly one`() {
        shared.sql("drop schema if exists $schema cascade").update()
        try {
            flyway("43").migrate()
            val tenant = UUID.randomUUID()
            val job = UUID.randomUUID()
            val seat = UUID.randomUUID()
            shared.sql("insert into $schema.tenant (id, google_customer_id, primary_domain) values (?, 'C-v44', 'v44.test')").param(tenant).update()
            shared.sql("insert into $schema.scan_job (id, tenant_id, status, threshold_days) values (?, ?, 'COMPLETE', 90)").params(job, tenant).update()
            shared.sql(
                """insert into $schema.seat (id, tenant_id, google_user_id, primary_email, suspended, archived, org_unit_path, creation_time)
                   values (?, ?, 'g-1', 'a@v44.test', false, false, '/', now())""",
            ).params(seat, tenant).update()
            shared.sql("insert into $schema.hygiene_scan (scan_job_id, tenant_id, fetched) values (?, ?, true)").params(job, tenant).update()
            shared.sql("insert into $schema.seat_hygiene (scan_job_id, seat_id, tenant_id, in_report, two_sv_enrolled) values (?, ?, ?, true, true)")
                .params(job, seat, tenant).update()
            assertThatThrownBy { event(tenant, job, "before", "GOOGLE_FLAGGED") }.hasMessageContaining("admin_log_event_group_ck")

            flyway("44").migrate()

            val old = shared.sql("select two_sv_protected, passkeys_enrolled, security_keys from $schema.seat_hygiene where seat_id = ?").param(seat)
                .query { rs, _ -> listOf(rs.getObject(1), rs.getObject(2), rs.getObject(3)) }.single()
            assertThat(old).containsOnlyNulls()
            assertThat(shared.sql("select strength_read from $schema.hygiene_scan where scan_job_id = ?").param(job)
                .query { rs, _ -> rs.getObject(1) }.single()).isNull()
            event(tenant, job, "flagged", "GOOGLE_FLAGGED")
            event(tenant, job, "accounts", "ACCOUNTS")
            assertThatThrownBy { event(tenant, job, "nobody", "SOMETHING_ELSE") }.hasMessageContaining("admin_log_event_group_ck")
            assertThatThrownBy {
                shared.sql("update $schema.seat_hygiene set passkeys_enrolled = -1 where seat_id = ?").param(seat).update()
            }.hasMessageContaining("passkeys_enrolled")
            listOf("admin_account_scan", "admin_account_fact", "mail_dns_scan", "customer_report_scan", "authorized_app").forEach { table ->
                assertThat(shared.sql("select count(*) from $schema.$table").query(Int::class.java).single()).describedAs(table).isZero()
            }
        } finally {
            shared.sql("drop schema if exists $schema cascade").update()
        }
    }
}
