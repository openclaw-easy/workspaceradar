package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.ZoneId

class AgentSchemaTest : PostgresTestBase() {
    @Autowired lateinit var jdbc: JdbcClient
    @Autowired lateinit var tenants: TenantRepository

    @Test
    fun `every agent table is tenant-scoped and indexed on tenant_id`() {
        val tables = listOf("agent_finding", "agent_proposal", "agent_preference", "agent_routine", "agent_message", "agent_briefing")
        for (t in tables) {
            val hasTenant = jdbc.sql(
                "select count(*) from information_schema.columns where table_name = ? and column_name = 'tenant_id' and is_nullable = 'NO'",
            ).param(t).query(Int::class.java).single()
            assertThat(hasTenant).describedAs("$t.tenant_id not null").isEqualTo(1)
            val indexed = jdbc.sql("select count(*) from pg_indexes where tablename = ? and indexdef like '%(tenant_id%'")
                .param(t).query(Int::class.java).single()
            assertThat(indexed).describedAs("$t indexed on tenant_id").isGreaterThan(0)
        }
    }

    @Test
    fun `the tenant carries a zone, a sample flag and the names-in-email switch`() {
        val t = tenants.create("C-agent-schema", "agent-schema.test")
        assertThat(t.timeZone).isEqualTo(ZoneId.of("Europe/Berlin"))
        assertThat(t.sampleBriefingSentAt).isNull()
        assertThat(t.namesInEmail).isFalse()
        tenants.setTimeZone(t.id, ZoneId.of("Europe/Dublin"))
        tenants.setNamesInEmail(t.id, true, "admin@agent-schema.test")
        assertThat(tenants.markSampleBriefingSent(t.id)).isTrue()
        assertThat(tenants.markSampleBriefingSent(t.id)).describedAs("second mark is a no-op").isFalse()
        val again = tenants.find(t.id)!!
        assertThat(again.timeZone).isEqualTo(ZoneId.of("Europe/Dublin"))
        assertThat(again.namesInEmail).isTrue()
        assertThat(again.sampleBriefingSentAt).isNotNull()
    }

    @Test
    fun `deleting the tenant removes its agent rows`() {
        val t = tenants.create("C-agent-cascade", "agent-cascade.test")
        jdbc.sql(
            """insert into agent_finding (id, tenant_id, kind, subject_type, finding_key, confidence, first_seen_at, last_seen_at, first_scan_job_id, last_scan_job_id)
               values (gen_random_uuid(), ?, 'NO_2SV', 'DOMAIN', 'k', 'HIGH', now(), now(), gen_random_uuid(), gen_random_uuid())""",
        ).param(t.id).update()
        tenants.delete(t.id)
        assertThat(jdbc.sql("select count(*) from agent_finding where tenant_id = ?").param(t.id).query(Int::class.java).single()).isZero()
    }

    @Test
    fun `a finding cannot point at another tenant's seat`() {
        val owner = tenants.create("C-agent-fk-owner", "agent-fk-owner.test")
        val other = tenants.create("C-agent-fk-other", "agent-fk-other.test")
        val seat = java.util.UUID.randomUUID()
        jdbc.sql(
            """insert into seat (id, tenant_id, google_user_id, primary_email, suspended, archived, org_unit_path, creation_time)
               values (?, ?, 'u1', 'u1@agent-fk-owner.test', false, false, '/', now())""",
        ).params(seat, owner.id).update()
        assertThatThrownBy {
            jdbc.sql(
                """insert into agent_finding (id, tenant_id, kind, subject_type, subject_id, finding_key, confidence, first_seen_at, last_seen_at, first_scan_job_id, last_scan_job_id)
                   values (gen_random_uuid(), ?, 'X', 'SEAT', ?, 'k', 'HIGH', now(), now(), gen_random_uuid(), gen_random_uuid())""",
            ).params(other.id, seat).update()
        }.isInstanceOf(DataIntegrityViolationException::class.java)
    }
}
