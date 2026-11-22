package com.licencereclaim.persistence

import com.licencereclaim.agent.ActionsTestBase
import com.licencereclaim.agent.ApproveOutcome
import com.licencereclaim.agent.DataTransferService
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.google.FixtureDomain
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import java.io.File
import java.util.UUID

/**
 * Data transfer spec §5.3, ruling 1076: `infra/lightsail/rollback-data-transfer.sql` run exactly as written, twice. It removes
 * what an older build cannot read (a TRANSFER_DATA proposal and action) after keeping each row whole, and nothing else.
 */
@TestPropertySource(properties = ["licencereclaim.data-transfer.enabled=true"])
class RollbackDataTransferTest : ActionsTestBase() {
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var service: DataTransferService

    private val sql = File("../infra/lightsail/rollback-data-transfer.sql").readText()

    private fun run() {
        val statements = sql.lines().filterNot { it.trimStart().startsWith("--") }.joinToString("\n").split(";").map { it.trim() }.filter { it.isNotEmpty() }
        assertThat(statements).noneMatch { it.matches(Regex("(?i)(begin|commit|rollback)\\b.*")) }
        statements.forEach { jdbc.sql(it).update() }
    }

    private fun count(sql: String, t: UUID) = jdbc.sql(sql).param(t).query(Int::class.java).single()

    @Test
    fun `every transfer row is kept whole, then removed, everything else stays, and a second run changes nothing`() {
        seedPrices()
        val tenant = tenants.create("C-dt-rollback", "dt-rollback.test")
        credentials.save(tenant.id, "admin@dt-rollback.test", "r", OAuthScopes.SENSITIVE + OAuthScopes.DATA_TRANSFER)
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        val t = tenant.id
        val r = service.request(tenants.find(t)!!, seatIdByEmailPrefix(t, "bs-suspended-0@"), seatIdByEmailPrefix(t, "bs-active-0@"), false, "admin@dt-rollback.test")
        assertThat(r).isInstanceOf(ApproveOutcome.Approved::class.java)
        assertThat(count("select count(*) from action_evidence where tenant_id = ? and kind = 'TRANSFER_DATA'", t)).isOne()
        val others = count("select count(*) from agent_proposal where tenant_id = ? and kind <> 'TRANSFER_DATA'", t)
        assertThat(others).isPositive()

        val held = jdbc.sql("select id from agent_proposal where tenant_id = ? and kind = 'RELEASE_LICENCE' limit 1").param(t).query(UUID::class.java).single()
        jdbc.sql("update agent_proposal set state = 'APPROVED', decided_at = now(), hold_reason = 'TRANSFER_UNFINISHED' where id = ?").param(held).update()

        run()

        assertThat(jdbc.sql("select hold_reason from agent_proposal where id = ?").param(held).query(String::class.java).list().single())
            .describedAs("an older build's HoldReason has no TRANSFER_UNFINISHED").isNull()
        assertThat(count("select count(*) from agent_proposal where tenant_id = ? and kind = 'TRANSFER_DATA'", t)).isZero()
        assertThat(count("select count(*) from action_evidence where tenant_id = ? and kind = 'TRANSFER_DATA'", t)).isZero()
        assertThat(count("select count(*) from data_transfer where tenant_id = ?", t)).isZero()
        assertThat(count("select count(*) from agent_proposal where tenant_id = ?", t)).isEqualTo(others)
        val kept = jdbc.sql("select source from rollback_data_transfer_evidence where tenant_id = ? order by source").param(t).query(String::class.java).list()
        assertThat(kept).containsExactly("action_evidence", "agent_proposal", "data_transfer")
        val write = jdbc.sql("select content ->> 'write_endpoint' from rollback_data_transfer_evidence where tenant_id = ? and source = 'action_evidence'")
            .param(t).query(String::class.java).single()
        assertThat(write).describedAs("Google's call is kept with the row").isEqualTo("datatransfer.transfers.insert")

        run()
        assertThat(count("select count(*) from rollback_data_transfer_evidence where tenant_id = ?", t)).isEqualTo(3)
        assertThat(count("select count(*) from agent_proposal where tenant_id = ?", t)).isEqualTo(others)
        tenants.delete(t)
        assertThat(count("select count(*) from rollback_data_transfer_evidence where tenant_id = ?", t)).describedAs("removed with its tenant").isZero()
    }

    @Test
    fun `final review M-4 - a pending DATA_TRANSFER grant mark goes, another feature's stays, and a second run changes nothing`() {
        val t = tenants.create("C-rb-dt", "rb-dt.test").id
        val ids = listOf("rb-dt-own", "rb-dt-other")
        RollbackGrantMarks.session(jdbc, ids[0], RollbackGrantMarks.serialised(t, com.licencereclaim.auth.GrantFeature.DATA_TRANSFER, "/people?grant=DATA_TRANSFER#leaver-x"))
        RollbackGrantMarks.session(jdbc, ids[1], RollbackGrantMarks.serialised(t, com.licencereclaim.auth.GrantFeature.DIRECTORY_WRITE))

        run()
        assertThat(RollbackGrantMarks.remaining(jdbc, ids)).containsExactly(ids[1])
        run()
        assertThat(RollbackGrantMarks.remaining(jdbc, ids)).containsExactly(ids[1])
        RollbackGrantMarks.drop(jdbc, ids)
    }
}
