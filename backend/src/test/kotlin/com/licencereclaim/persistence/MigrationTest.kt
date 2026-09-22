package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.util.UUID

class MigrationTest(@Autowired val jdbc: JdbcClient) : PostgresTestBase() {

    @Test
    fun `every table in the spec exists`() {
        val tables = jdbc.sql("select table_name from information_schema.tables where table_schema = 'public'")
            .query(String::class.java).list()
        assertThat(tables).contains(
            "tenant", "oauth_credential", "scan_job", "seat", "seat_licence",
            "seat_activity", "dormancy_verdict", "sku_price",
            "tenant_sku_price_override", "savings_line", "scan_evidence",
        )
    }

    @Test
    fun `seat has no scan_job_id, so identity is stable across scans`() {
        val columns = jdbc.sql("select column_name from information_schema.columns where table_name = 'seat'")
            .query(String::class.java).list()
        assertThat(columns).doesNotContain("scan_job_id")
        assertThat(columns).contains("google_user_id", "first_seen_at", "last_seen_at")
    }

    @Test
    fun `money columns are bigint, never floating point`() {
        val types = jdbc.sql(
            """select data_type from information_schema.columns
               where column_name like '%_minor'""",
        ).query(String::class.java).list()
        assertThat(types).isNotEmpty()
        assertThat(types).allMatch { it == "bigint" }
    }

    @Test
    fun `a savings line cannot hold an amount that contradicts its provenance`() {
        val tenant = seedTenant()
        assertThatThrownBy {
            jdbc.sql(
                """insert into savings_line
                   (scan_job_id, seat_id, tenant_id, sku_id, monthly_amount_minor, currency,
                    price_provenance, realisable_now)
                   values (?, ?, ?, 'sku', 0, 'EUR', 'UNPRICED', true)""",
            ).params(UUID.randomUUID(), UUID.randomUUID(), tenant).update()
        }.hasMessageContaining("savings_amount_matches_provenance_ck")
    }

    @Test
    fun `a priced savings line must carry an amount`() {
        val tenant = seedTenant()
        assertThatThrownBy {
            jdbc.sql(
                """insert into savings_line
                   (scan_job_id, seat_id, tenant_id, sku_id, monthly_amount_minor, currency,
                    price_provenance, realisable_now)
                   values (?, ?, ?, 'sku', null, 'EUR', 'ADMIN_DECLARED', true)""",
            ).params(UUID.randomUUID(), UUID.randomUUID(), tenant).update()
        }.hasMessageContaining("savings_amount_matches_provenance_ck")
    }

    private fun seedTenant(): UUID {
        val id = UUID.randomUUID()
        jdbc.sql("insert into tenant (id, google_customer_id, primary_domain) values (?, ?, ?)")
            .params(id, "C$id", "example.test").update()
        return id
    }
}
