package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.agent.ActionOutcome
import com.licencereclaim.agent.DecisionChannel
import com.licencereclaim.agent.HoldReason
import com.licencereclaim.agent.ProposalCandidate
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.agent.ProposalState
import com.licencereclaim.agent.Realisable
import com.licencereclaim.agent.RecordedCall
import com.licencereclaim.agent.SubjectType
import com.licencereclaim.money.Currency
import com.licencereclaim.pricing.PriceProvenance
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Duration
import java.time.Instant
import java.util.UUID

class ActionRepositoryTest(
    @Autowired val jdbc: JdbcClient,
    @Autowired val actions: ActionRepository,
    @Autowired val proposals: ProposalRepository,
    @Autowired val tenants: TenantRepository,
) : PostgresTestBase() {
    private val now = Instant.parse("2026-10-31T10:00:00Z")

    private fun seat(tenantId: UUID): UUID {
        val id = UUID.randomUUID()
        jdbc.sql(
            """insert into seat (id, tenant_id, google_user_id, primary_email, suspended, archived, org_unit_path, creation_time, first_seen_at, last_seen_at)
               values (?, ?, ?, ?, false, false, '/', now(), now(), now())""",
        ).params(id, tenantId, "g-$id", "u-$id@t.test").update()
        return id
    }

    private fun approved(tenantId: UUID, seatId: UUID, sku: String = "sku-1"): UUID {
        val c = ProposalCandidate(ProposalKind.RELEASE_LICENCE, SubjectType.SEAT, seatId, sku, emptyList(), 1000, Currency.EUR, PriceProvenance.LIST_PRICE_ESTIMATE, Realisable.NOW, "x")
        val id = proposals.insertAll(tenantId, listOf(c), now, now.plus(Duration.ofDays(14))).single()
        assertThat(proposals.decide(tenantId, id, ProposalState.APPROVED, "admin@t.test", DecisionChannel.APP, null, null, now)).isTrue()
        return id
    }

    @Test
    fun `one claim per proposal, finished with both calls verbatim, counted by the day`() {
        val t = tenants.create("C-act-1", "act1.test").id
        val s = seat(t)
        val p = proposals.find(t, approved(t, s))!!
        val claim = actions.claim(t, p, "Google-Apps", "admin@t.test", p.decidedAt, now)
        assertThat(claim).isNotNull()
        assertThat(actions.claim(t, p, "Google-Apps", "admin@t.test", p.decidedAt, now)).describedAs("a second claim while one runs").isNull()
        assertThat(actions.countSince(t, now.minus(Duration.ofDays(1)))).isEqualTo(1)

        // jsonb keeps the content, not the whitespace: the expected texts are written the way Postgres returns them.
        val pre = RecordedCall("licensing.licenseAssignments.get", "GET", """{"userId": "u@t.test"}""", 200, """{"skuId": "sku-1"}""")
        val write = RecordedCall("licensing.licenseAssignments.delete", "DELETE", """{"userId":"u@t.test"}""", 200, """{"raw":""}""")
        assertThat(actions.finish(t, claim!!, pre, write, ActionOutcome.DONE, null, now.plusSeconds(2))).isTrue()
        val row = actions.find(t, claim)!!
        assertThat(row.outcome).isEqualTo(ActionOutcome.DONE)
        assertThat(row.precheck).isEqualTo(pre)
        assertThat(row.write?.verb).isEqualTo("DELETE")
        assertThat(row.write?.responseJson).isEqualTo("""{"raw": ""}""")
        assertThat(row.approvedBy).isEqualTo("admin@t.test")
        assertThat(row.finishedAt).isEqualTo(now.plusSeconds(2))
        assertThat(actions.finish(t, claim, pre, write, ActionOutcome.DONE, null, now)).describedAs("finishing twice").isFalse()
        assertThat(actions.latestForProposal(t, p.id)?.id).isEqualTo(claim)
        assertThat(actions.recent(t, now.minus(Duration.ofDays(7)), 5)).hasSize(1)
        assertThat(actions.page(t, 0, 10)).hasSize(1)
    }

    @Test
    fun `another tenant's action is not found, and a stale claim is reaped as unknown`() {
        val a = tenants.create("C-act-a", "acta.test").id
        val b = tenants.create("C-act-b", "actb.test").id
        val p = proposals.find(a, approved(a, seat(a)))!!
        val claim = actions.claim(a, p, null, null, null, now.minus(Duration.ofMinutes(11)))!!
        assertThat(actions.find(b, claim)).isNull()
        val reaped = actions.reapStaleClaims(now.minus(Duration.ofMinutes(10)), now)
        assertThat(reaped).containsExactly(a to p.id)
        assertThat(actions.find(a, claim)!!.outcome).isEqualTo(ActionOutcome.UNKNOWN_OUTCOME)
        assertThat(actions.find(a, claim)!!.reason).isEqualTo("CLAIM_TIMED_OUT")
    }

    @Test
    fun `holds, pending approvals, settling unknown outcomes, and an undo row`() {
        val t = tenants.create("C-act-h", "acth.test").id
        val s = seat(t)
        val id = approved(t, s)
        assertThat(proposals.pendingApprovals(t, now).map { it.id }).containsExactly(id)
        assertThat(proposals.tenantsWithPendingApprovals(now)).contains(t)
        assertThat(proposals.setHold(t, id, HoldReason.UNKNOWN_OUTCOME)).isTrue()
        assertThat(proposals.find(t, id)!!.holdReason).isEqualTo(HoldReason.UNKNOWN_OUTCOME)
        assertThat(proposals.pendingApprovals(t, now)).describedAs("an unknown outcome is not re-run").isEmpty()
        assertThat(proposals.tenantsWithPendingApprovals(now)).doesNotContain(t)

        // A finding the proposal rests on: settle both ways.
        val f = UUID.randomUUID()
        jdbc.sql("update agent_proposal set finding_ids = ? where id = ?").params(arrayOf(f), id).update()
        assertThat(proposals.settleUnknown(t, emptyList(), setOf(f), now)).describedAs("a seat the scan could not judge settles nothing").isEqualTo(0 to 0)
        assertThat(proposals.find(t, id)!!.state).isEqualTo(ProposalState.APPROVED)
        assertThat(proposals.settleUnknown(t, listOf(f), emptySet(), now)).isEqualTo(1 to 0)
        assertThat(proposals.find(t, id)!!.state).isEqualTo(ProposalState.EXECUTED)
        assertThat(proposals.find(t, id)!!.holdReason).isNull()

        val id2 = approved(t, s, "sku-2")
        proposals.setHold(t, id2, HoldReason.UNKNOWN_OUTCOME)
        assertThat(proposals.settleUnknown(t, emptyList(), emptySet(), now)).isEqualTo(0 to 1)
        assertThat(proposals.find(t, id2)!!.state).isEqualTo(ProposalState.FAILED)

        val id3 = approved(t, s, "sku-3")
        assertThat(proposals.finishExecution(t, id3, ProposalState.SKIPPED_CHANGED, now)).isTrue()
        assertThat(proposals.finishExecution(t, id3, ProposalState.EXECUTED, now)).describedAs("not APPROVED any more").isFalse()

        val undo = ProposalCandidate(ProposalKind.REASSIGN_LICENCE, SubjectType.SEAT, s, "sku-1", emptyList(), null, null, null, Realisable.NONE, "undo")
        val actionId = UUID.randomUUID()
        val undoId = proposals.insertUndo(t, undo, actionId, "admin@t.test", now, now.plus(Duration.ofDays(14)))
        val row = proposals.find(t, undoId!!)!!
        assertThat(row.state).isEqualTo(ProposalState.APPROVED)
        assertThat(row.undoOfActionId).isEqualTo(actionId)
        assertThat(row.decidedBy).isEqualTo("admin@t.test")
        assertThat(proposals.insertUndo(t, undo, actionId, null, now, now.plus(Duration.ofDays(14)))).describedAs("same key open").isNull()
    }
}
