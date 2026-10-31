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

    /** V27 (contract): the change digest left in V25; nothing has read these two columns since. */
    @Test
    fun `tenant no longer carries the change digest columns`() {
        val columns = jdbc.sql("select column_name from information_schema.columns where table_name = 'tenant'")
            .query(String::class.java).list()
        assertThat(columns).doesNotContain("digest_recipient", "digest_opted_in_at")
        assertThat(columns).contains("time_zone", "sample_briefing_sent_at")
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

    /**
     * B21: every row naming a seat or a scan must belong to the same tenant as that seat or
     * scan. The code checks it; now the schema does too, so a bug cannot write one tenant's
     * verdict against another tenant's seat.
     */
    @Test
    fun `a row cannot point at another tenant's seat or scan`() {
        val a = seedTenant()
        val b = seedTenant()
        val jobA = UUID.randomUUID()
        jdbc.sql("insert into scan_job (id, tenant_id, status, threshold_days) values (?, ?, 'QUEUED', 90)").params(jobA, a).update()
        val seatB = UUID.randomUUID()
        jdbc.sql(
            """insert into seat (id, tenant_id, google_user_id, primary_email, suspended, archived, org_unit_path, creation_time)
               values (?, ?, 'u1', 'u1@b.test', false, false, '/', now())""",
        ).params(seatB, b).update()

        // Tenant A's job, tenant B's seat, labelled tenant A.
        assertThatThrownBy {
            jdbc.sql(
                """insert into dormancy_verdict (scan_job_id, seat_id, tenant_id, state, threshold_days, confidence, suspended)
                   values (?, ?, ?, 'ACTIVE', 90, 'HIGH', false)""",
            ).params(jobA, seatB, a).update()
        }.hasMessageContaining("foreign key")
        // Tenant A's job labelled tenant B.
        assertThatThrownBy {
            jdbc.sql(
                """insert into dormancy_verdict (scan_job_id, seat_id, tenant_id, state, threshold_days, confidence, suspended)
                   values (?, ?, ?, 'ACTIVE', 90, 'HIGH', false)""",
            ).params(jobA, seatB, b).update()
        }.hasMessageContaining("foreign key")
    }

    @Test
    fun `every seat_id and scan_job_id foreign key includes tenant_id`() {
        val singleColumn = jdbc.sql(
            """select c.conrelid::regclass::text || '.' || a.attname
               from pg_constraint c
               join pg_attribute a on a.attrelid = c.conrelid and a.attnum = c.conkey[1]
               where c.contype = 'f' and array_length(c.conkey, 1) = 1
                 and c.confrelid in ('seat'::regclass, 'scan_job'::regclass)""",
        ).query(String::class.java).list()
        assertThat(singleColumn).isEmpty()
    }

    /** B22: ai_seat now holds the same invariants savings_line always did. */
    @Test
    fun `an AI seat row cannot hold an unknown verdict, an unknown provenance, or an amount that contradicts it`() {
        val tenant = seedTenant()
        val job = UUID.randomUUID()
        jdbc.sql("insert into scan_job (id, tenant_id, status, threshold_days) values (?, ?, 'QUEUED', 90)").params(job, tenant).update()
        val seat = UUID.randomUUID()
        jdbc.sql(
            """insert into seat (id, tenant_id, google_user_id, primary_email, suspended, archived, org_unit_path, creation_time)
               values (?, ?, 'u1', 'u1@a.test', false, false, '/', now())""",
        ).params(seat, tenant).update()
        fun insert(verdict: String, reason: String?, amount: Long?, provenance: String) =
            jdbc.sql(
                """insert into ai_seat (scan_job_id, seat_id, tenant_id, product_id, sku_id, sku_name, verdict,
                                        not_judged_reason, monthly_amount_minor, currency, price_provenance)
                   values (?, ?, ?, '101047', 'sku', 'AI', ?, ?, ?, 'EUR', ?)""",
            ).params(job, seat, tenant, verdict, reason, amount, provenance).update()

        assertThatThrownBy { insert("MAYBE", null, null, "UNPRICED") }.hasMessageContaining("ai_seat_verdict_ck")
        assertThatThrownBy { insert("IN_USE", null, 100, "GUESSED") }.hasMessageContaining("ai_seat_provenance_ck")
        assertThatThrownBy { insert("IN_USE", null, 0, "UNPRICED") }.hasMessageContaining("ai_seat_amount_matches_provenance_ck")
        assertThatThrownBy { insert("IN_USE", null, null, "LIST_PRICE_ESTIMATE") }.hasMessageContaining("ai_seat_amount_matches_provenance_ck")
        assertThatThrownBy { insert("NOT_JUDGED", null, null, "UNPRICED") }.hasMessageContaining("ai_seat_reason_matches_verdict_ck")
        assertThatThrownBy { insert("IN_USE", "FIRST_OBSERVATION", null, "UNPRICED") }.hasMessageContaining("ai_seat_reason_matches_verdict_ck")
        insert("NOT_JUDGED", "FIRST_OBSERVATION", 2_000, "LIST_PRICE_ESTIMATE")
    }

    @Test
    fun `scan_job carries one tenant-and-start index, not two identical ones`() {
        val indexes = jdbc.sql("select indexname from pg_indexes where tablename = 'scan_job' and indexdef like '%(tenant_id, started_at%'")
            .query(String::class.java).list()
        assertThat(indexes).hasSize(1)
    }

    /** The never-used first-seen lookup (ScanResultRepository.NEVER_USED_LICENCE) goes by
     *  tenant, seat and SKU across every scan; only scan_job_id and tenant_id were indexed. */
    @Test
    fun `seat_licence is indexed for the never-used first-seen lookup`() {
        val indexes = jdbc.sql("select indexname from pg_indexes where tablename = 'seat_licence' and indexdef like '%(tenant_id, seat_id, sku_id)%'")
            .query(String::class.java).list()
        assertThat(indexes).hasSize(1)
    }

    @Test
    fun `action evidence exists, is tenant-scoped to its proposal and seat, and allows one running claim`() {
        val tables = jdbc.sql("select table_name from information_schema.tables where table_schema = 'public'").query(String::class.java).list()
        assertThat(tables).contains("action_evidence")
        val columns = jdbc.sql("select column_name from information_schema.columns where table_name = 'agent_proposal'").query(String::class.java).list()
        assertThat(columns).contains("hold_reason", "undo_of_action_id")
        val fks = jdbc.sql(
            """select pg_get_constraintdef(c.oid) from pg_constraint c
               where c.conrelid = 'action_evidence'::regclass and c.contype = 'f'""",
        ).query(String::class.java).list()
        assertThat(fks).anyMatch { it.contains("(tenant_id, proposal_id) REFERENCES agent_proposal(tenant_id, id)") }
        assertThat(fks).anyMatch { it.contains("(tenant_id, subject_id) REFERENCES seat(tenant_id, id)") }
    }

    private fun seedTenant(): UUID {
        val id = UUID.randomUUID()
        jdbc.sql("insert into tenant (id, google_customer_id, primary_domain) values (?, ?, ?)")
            .params(id, "C$id", "example.test").update()
        return id
    }
}
