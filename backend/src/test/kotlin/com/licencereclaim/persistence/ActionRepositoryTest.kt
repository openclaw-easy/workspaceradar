package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.agent.ActionOutcome
import com.licencereclaim.agent.ActionRules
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
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID

class ActionRepositoryTest(
    @Autowired val jdbc: JdbcClient,
    @Autowired val actions: ActionRepository,
    @Autowired val proposals: ProposalRepository,
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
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

    private fun approved(tenantId: UUID, seatId: UUID, sku: String = "sku-1", kind: ProposalKind = ProposalKind.RELEASE_LICENCE): UUID {
        val c = if (kind == ProposalKind.RELEASE_LICENCE) {
            ProposalCandidate(kind, SubjectType.SEAT, seatId, sku, emptyList(), 1000, Currency.EUR, PriceProvenance.LIST_PRICE_ESTIMATE, Realisable.NOW, "x")
        } else {
            ProposalCandidate(kind, SubjectType.SEAT, seatId, null, emptyList(), null, null, null, Realisable.NONE, "x")
        }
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
    fun `finishedBetween windows on the finish, however early the action started, and has no limit`() {
        val t = tenants.create("C-act-fb", "actfb.test").id
        val from = now
        fun run(startedAt: Instant, finishedAt: Instant): UUID {
            val p = proposals.find(t, approved(t, seat(t)))!!
            val id = actions.claim(t, p, "Google-Apps", "admin@t.test", p.decidedAt, startedAt)!!
            actions.finish(t, id, null, null, ActionOutcome.DONE, null, finishedAt)
            return id
        }
        val across = run(from.minusSeconds(60), from.plusSeconds(60))
        run(from.minusSeconds(300), from.minusSeconds(120))
        val running = proposals.find(t, approved(t, seat(t)))!!.also { actions.claim(t, it, null, null, null, from.plusSeconds(10)) }
        assertThat(running).isNotNull()
        assertThat(actions.finishedBetween(t, from, from.plus(Duration.ofDays(7))).map { it.id }).containsExactly(across)
    }

    @Test
    fun `finishedBetween includes an action finishing exactly at either bound`() {
        val t = tenants.create("C-act-fb-edge", "actfbedge.test").id
        val from = now
        val to = now.plus(Duration.ofDays(7))
        fun run(finishedAt: Instant): UUID {
            val p = proposals.find(t, approved(t, seat(t)))!!
            val id = actions.claim(t, p, "Google-Apps", "admin@t.test", p.decidedAt, from.minusSeconds(600))!!
            actions.finish(t, id, null, null, ActionOutcome.DONE, null, finishedAt)
            return id
        }
        val atFrom = run(from)
        val atTo = run(to)
        run(from.minusMillis(1))
        run(to.plusMillis(1))
        assertThat(actions.finishedBetween(t, from, to).map { it.id }).containsExactly(atFrom, atTo)
    }

    @Test
    fun `another tenant's action is not found, and a stale claim is reaped as unknown`() {
        val a = tenants.create("C-act-a", "acta.test").id
        val b = tenants.create("C-act-b", "actb.test").id
        val p = proposals.find(a, approved(a, seat(a)))!!
        val claim = actions.claim(a, p, null, null, null, now.minus(Duration.ofMinutes(11)))!!
        assertThat(actions.find(b, claim)).isNull()
        assertThat(actions.tenantsWithStaleClaims(now.minus(Duration.ofMinutes(10)))).containsExactly(a)
        assertThat(actions.reapStaleClaims(b, now.minus(Duration.ofMinutes(10)), now)).describedAs("another tenant's reap touches nothing here").isEmpty()
        val reaped = actions.reapStaleClaims(a, now.minus(Duration.ofMinutes(10)), now)
        assertThat(reaped).containsExactly(ReapedClaim(a, p.id, held = true))
        assertThat(actions.find(a, claim)!!.outcome).isEqualTo(ActionOutcome.UNKNOWN_OUTCOME)
        assertThat(actions.find(a, claim)!!.reason).isEqualTo("CLAIM_TIMED_OUT")
    }

    @Test
    fun `reap holds in the same transaction`() {
        val t = tenants.create("C-act-reaphold", "actreaphold.test").id
        val stale = proposals.find(t, approved(t, seat(t)))!!
        val fresh = proposals.find(t, approved(t, seat(t)))!!
        val moved = proposals.find(t, approved(t, seat(t)))!!
        actions.claim(t, stale, null, null, null, now.minus(Duration.ofMinutes(11)))!!
        actions.claim(t, fresh, null, null, null, now)!!
        actions.claim(t, moved, null, null, null, now.minus(Duration.ofMinutes(11)))!!
        // A proposal no longer APPROVED keeps its state and gains no hold; its row is still reaped.
        jdbc.sql("update agent_proposal set state = 'SKIPPED_CHANGED' where id = ?").param(moved.id).update()

        val reaped = actions.reapStaleClaims(t, now.minus(Duration.ofMinutes(10)), now)

        assertThat(reaped).describedAs("only a proposal still APPROVED is held, and the result says which")
            .containsExactlyInAnyOrder(ReapedClaim(t, stale.id, held = true), ReapedClaim(t, moved.id, held = false))
        assertThat(proposals.find(t, stale.id)!!.holdReason).describedAs("held by the reap itself, not by a later statement").isEqualTo(HoldReason.UNKNOWN_OUTCOME)
        assertThat(proposals.find(t, stale.id)!!.state).isEqualTo(ProposalState.APPROVED)
        assertThat(proposals.find(t, fresh.id)!!.holdReason).describedAs("a live claim is not reaped").isNull()
        assertThat(proposals.find(t, moved.id)!!.state).isEqualTo(ProposalState.SKIPPED_CHANGED)
        assertThat(proposals.find(t, moved.id)!!.holdReason).isNull()
        assertThat(actions.hasUnknownOutcome(t, stale.id)).isTrue()
        assertThat(actions.hasUnknownOutcome(t, fresh.id)).isFalse()
    }

    /** A scan job of the tenant: the one whose `seat_licence` and `dormancy_verdict` a settlement reads. */
    private fun job(tenantId: UUID): UUID = jobs.create(tenantId, 90).id

    /** [sku] assigned to [seatId] in [jobId]. */
    private fun licensed(tenantId: UUID, jobId: UUID, seatId: UUID, sku: String) {
        jdbc.sql("insert into seat_licence (id, tenant_id, scan_job_id, seat_id, product_id, sku_id, sku_name) values (?, ?, ?, ?, 'Google-Apps', ?, ?)")
            .params(UUID.randomUUID(), tenantId, jobId, seatId, sku, sku).update()
    }

    /** [seatId]'s verdict in [jobId], with the Directory's suspended flag as that scan read it. */
    private fun verdict(tenantId: UUID, jobId: UUID, seatId: UUID, suspended: Boolean) {
        jdbc.sql("insert into dormancy_verdict (scan_job_id, seat_id, tenant_id, state, threshold_days, confidence, suspended) values (?, ?, ?, 'DORMANT', 90, 'HIGH', ?)")
            .params(jobId, seatId, tenantId, suspended).update()
    }

    private fun finding(tenantId: UUID, seatId: UUID, key: String, resolvedAt: Instant?): UUID {
        val id = UUID.randomUUID()
        val job = UUID.randomUUID()
        jdbc.sql(
            """insert into agent_finding (id, tenant_id, kind, subject_type, subject_id, finding_key, confidence, first_seen_at, last_seen_at,
                                          first_scan_job_id, last_scan_job_id, resolved_at)
               values (?, ?, 'DORMANT_SEAT', 'SEAT', ?, ?, 'HIGH', ?, ?, ?, ?, ?)""",
        ).params(id, tenantId, seatId, key, Timestamp.from(now), Timestamp.from(now), job, job, resolvedAt?.let(Timestamp::from)).update()
        return id
    }

    @Test
    fun `deferred unknown whose key reappears open in the eligible scan is FAILED, not EXECUTED`() {
        // Settled by its findings: a suspension on a seat this scan has no verdict for (the finding rule is the fallback, ruling 23).
        val t = tenants.create("C-act-reopen", "actreopen.test").id
        val eligible = job(t)
        fun deferredUnknown(seatId: UUID, oldFinding: UUID): UUID {
            val id = approved(t, seatId, kind = ProposalKind.SUSPEND_USER)
            jdbc.sql("update agent_proposal set finding_ids = ? where id = ?").params(arrayOf(oldFinding), id).update()
            val a = actions.claim(t, proposals.find(t, id)!!, "Google-Apps", "admin@t.test", now, now)!!
            assertThat(actions.finish(t, a, null, null, ActionOutcome.UNKNOWN_OUTCOME, "NO_ANSWER", now.plusSeconds(5))).isTrue()
            assertThat(proposals.setHold(t, id, HoldReason.UNKNOWN_OUTCOME)).isTrue()
            return id
        }
        // Resolved by the scan that deferred them; each key but the control's is open again under a new id.
        val sReopened = seat(t)
        val reopened = deferredUnknown(sReopened, finding(t, sReopened, "DORMANT|$sReopened", now.plusSeconds(3)))
        finding(t, sReopened, "DORMANT|$sReopened", null)
        val sKept = seat(t)
        val kept = deferredUnknown(sKept, finding(t, sKept, "DORMANT|$sKept", now.plusSeconds(3)))
        val keptNew = finding(t, sKept, "DORMANT|$sKept", null)
        val sLanded = seat(t)
        val landed = deferredUnknown(sLanded, finding(t, sLanded, "DORMANT|$sLanded", now.plusSeconds(3)))

        val started = now.plusSeconds(10)
        assertThat(proposals.settleUnknown(t, eligible, emptyList(), setOf(keptNew), started, now.plusSeconds(600))).isEqualTo(1 to 1)
        assertThat(proposals.find(t, reopened)!!.state).describedAs("the user is still dormant under the same key: the write did not land").isEqualTo(ProposalState.FAILED)
        assertThat(proposals.find(t, kept)!!.state).describedAs("its reopened key could not be judged by this scan: settles nothing").isEqualTo(ProposalState.APPROVED)
        assertThat(proposals.find(t, kept)!!.holdReason).isEqualTo(HoldReason.UNKNOWN_OUTCOME)
        assertThat(proposals.find(t, landed)!!.state).describedAs("ruling 20: resolved, and nothing reopened").isEqualTo(ProposalState.EXECUTED)
    }

    @Test
    fun `an unknown outcome settles from what the eligible scan measured, the licence for a release or re-assign and the suspended flag for a suspension`() {
        val t = tenants.create("C-act-kinds", "actkinds.test").id
        val scan = job(t)
        fun held(id: UUID) = id.also { assertThat(proposals.setHold(t, it, HoldReason.UNKNOWN_OUTCOME)).isTrue() }
        fun undo(seatId: UUID): UUID {
            val c = ProposalCandidate(ProposalKind.REASSIGN_LICENCE, SubjectType.SEAT, seatId, "sku-1", emptyList(), null, null, null, Realisable.NONE, "undo")
            return held(proposals.insertUndo(t, c, UUID.randomUUID(), "admin@t.test", now, now.plus(Duration.ofDays(14)))!!)
        }
        // Every one rests on a finding that is still open, as the per-user dormancy finding stays open after a release.
        fun onOpenFinding(seatId: UUID, id: UUID) = id.also {
            jdbc.sql("update agent_proposal set finding_ids = ? where id = ?").params(arrayOf(finding(t, seatId, "DORMANT|$seatId|$id", null)), id).update()
        }
        val releaseGone = seat(t).let { s -> held(onOpenFinding(s, approved(t, s))) }
        val releaseKept = seat(t).let { s -> licensed(t, scan, s, "sku-1"); held(onOpenFinding(s, approved(t, s))) }
        val undoBack = seat(t).let { s -> licensed(t, scan, s, "sku-1"); undo(s) }
        val undoMissing = undo(seat(t))
        val suspended = seat(t).let { s -> verdict(t, scan, s, suspended = true); held(onOpenFinding(s, approved(t, s, kind = ProposalKind.SUSPEND_USER))) }
        val notSuspended = seat(t).let { s -> verdict(t, scan, s, suspended = false); held(onOpenFinding(s, approved(t, s, kind = ProposalKind.SUSPEND_USER))) }
        val unsuspendLanded = seat(t).let { s ->
            verdict(t, scan, s, suspended = false)
            held(proposals.insertUndo(t, ProposalCandidate(ProposalKind.UNSUSPEND_USER, SubjectType.SEAT, s, null, emptyList(), null, null, null, Realisable.NONE, "undo"),
                UUID.randomUUID(), "admin@t.test", now, now.plus(Duration.ofDays(14)))!!)
        }

        // Every finding kept open, as on a DEGRADED seat: a measured kind settles all the same (ruling 25).
        val allFindings = proposals.byIds(t, listOf(releaseGone, releaseKept, suspended, notSuspended)).flatMap { it.findingIds }.toSet()
        assertThat(proposals.settleUnknown(t, scan, emptyList(), allFindings, now, now)).isEqualTo(4 to 3)
        fun state(id: UUID) = proposals.find(t, id)!!.state
        assertThat(state(releaseGone)).describedAs("the SKU is no longer assigned").isEqualTo(ProposalState.EXECUTED)
        assertThat(state(releaseKept)).isEqualTo(ProposalState.FAILED)
        assertThat(state(undoBack)).describedAs("a re-assign landed when the SKU is assigned again").isEqualTo(ProposalState.EXECUTED)
        assertThat(state(undoMissing)).isEqualTo(ProposalState.FAILED)
        assertThat(state(suspended)).describedAs("the Directory says suspended, whatever the finding").isEqualTo(ProposalState.EXECUTED)
        assertThat(state(notSuspended)).isEqualTo(ProposalState.FAILED)
        assertThat(state(unsuspendLanded)).isEqualTo(ProposalState.EXECUTED)
        assertThat(proposals.find(t, releaseGone)!!.doneDeclaredAt).isEqualTo(now)
        assertThat(proposals.find(t, releaseKept)!!.holdReason).isNull()
    }

    /**
     * The queries that gate undo, count the daily rate, list recent work and delete evidence, over
     * rows in every outcome on three seats. Rows are placed in time with the `now` the repository
     * takes; a row is finished one second after it started. The null-call rows also exercise the
     * null `?::jsonb` path of [ActionRepository.finish].
     */
    @Test
    fun `later-action, rate, recent and retention queries respect outcome, seat, time and the excluded row`() {
        val t = tenants.create("C-act-q", "actq.test").id
        val s1 = seat(t)
        val s2 = seat(t)
        val s3 = seat(t)
        var n = 0
        fun row(seat: UUID, daysAgo: Long, outcome: ActionOutcome, finishedAt: Instant? = null): UUID {
            val started = now.minus(Duration.ofDays(daysAgo))
            val p = proposals.find(t, approved(t, seat, "sku-q-${n++}"))!!
            val id = actions.claim(t, p, "Google-Apps", "admin@t.test", p.decidedAt, started)!!
            if (outcome != ActionOutcome.RUNNING) {
                val calls = outcome == ActionOutcome.DONE
                val pre = if (calls) RecordedCall("licensing.licenseAssignments.get", "GET", """{"userId": "u@t.test"}""", 200, """{"skuId": "x"}""") else null
                val write = if (calls) RecordedCall("licensing.licenseAssignments.delete", "DELETE", """{"userId": "u@t.test"}""", 200, """{"raw": ""}""") else null
                assertThat(actions.finish(t, id, pre, write, outcome, null, finishedAt ?: started.plusSeconds(1))).isTrue()
            }
            return id
        }

        val d1 = row(s1, 10, ActionOutcome.DONE)
        row(s1, 5, ActionOutcome.FAILED)
        row(s1, 4, ActionOutcome.SKIPPED_CHANGED)
        val u1 = row(s1, 3, ActionOutcome.UNKNOWN_OUTCOME)
        val r1 = row(s1, 1, ActionOutcome.RUNNING)
        val d2 = row(s2, 2, ActionOutcome.DONE)
        val d3 = row(s3, 9, ActionOutcome.DONE)
        row(s3, 7, ActionOutcome.FAILED)
        // Started well before the prune cutoff (6 days ago) and finished just after it: only finished_at keeps it.
        val k3 = row(s3, 8, ActionOutcome.SKIPPED_CHANGED, finishedAt = now.minus(Duration.ofDays(6)).plusSeconds(1))
        val r3 = row(s3, 20, ActionOutcome.RUNNING)
        // An old RUNNING claim whose finished_at is nevertheless older than the cutoff, so only the outcome clause can keep it.
        jdbc.sql("update action_evidence set finished_at = ? where id = ?").params(java.sql.Timestamp.from(now.minus(Duration.ofDays(19))), r3).update()
        val startOf = { id: UUID -> actions.find(t, id)!!.startedAt }

        // laterActionOnSeat: by seat, by the "after" instant (strictly), by the excluded row, and only DONE / UNKNOWN / RUNNING count.
        assertThat(actions.laterActionOnSeat(t, s1, startOf(d1), d1)).describedAs("unknown and running rows came later").isTrue()
        assertThat(actions.laterActionOnSeat(t, s1, startOf(r1), UUID.randomUUID())).describedAs("nothing started after the newest row").isFalse()
        assertThat(actions.laterActionOnSeat(t, s2, now.minus(Duration.ofDays(10)), UUID.randomUUID())).isTrue()
        assertThat(actions.laterActionOnSeat(t, s2, now.minus(Duration.ofDays(1)), UUID.randomUUID())).describedAs("s1's running row is not s2's").isFalse()
        assertThat(actions.laterActionOnSeat(t, s2, now.minus(Duration.ofDays(10)), d2)).describedAs("the excluded row itself").isFalse()
        assertThat(actions.laterActionOnSeat(t, s2, startOf(d2), UUID.randomUUID())).describedAs("strictly after").isFalse()
        assertThat(actions.laterActionOnSeat(t, s3, startOf(d3), d3)).describedAs("only FAILED and SKIPPED_CHANGED came later").isFalse()
        assertThat(actions.laterActionOnSeat(t, s1, startOf(u1), u1)).describedAs("the running row still counts").isTrue()
        assertThat(actions.laterActionOnSeat(t, s1, startOf(d1), r1)).describedAs("the unknown row alone qualifies").isTrue()

        // laterActionOnLicence: the same rows, on that one SKU only (each row here has its own).
        val skuOf = { id: UUID -> actions.find(t, id)!!.skuId }
        assertThat(actions.laterActionOnLicence(t, s1, skuOf(u1), startOf(d1), d1)).describedAs("the unknown row, on its own SKU").isTrue()
        assertThat(actions.laterActionOnLicence(t, s1, skuOf(d1), startOf(d1), d1)).describedAs("later rows are on other SKUs").isFalse()
        assertThat(actions.laterActionBlocksUndo(t, actions.find(t, d1)!!)).describedAs("a release counts only its own licence").isFalse()

        // countSince: DONE, FAILED, UNKNOWN and RUNNING attempts, never SKIPPED_CHANGED.
        assertThat(actions.countSince(t, now.minus(Duration.ofDays(30)))).isEqualTo(8)
        assertThat(actions.countSince(t, startOf(u1))).describedAs("u1, r1 and d2; the bound is inclusive").isEqualTo(3)

        // recent: finished rows only, newest first, limited.
        val recent = actions.recent(t, now.minus(Duration.ofDays(30)), 100)
        assertThat(recent).hasSize(8)
        assertThat(recent.map { it.id }).doesNotContain(r1, r3)
        assertThat(recent.map { it.startedAt }).isSortedAccordingTo(Comparator.reverseOrder())
        assertThat(actions.recent(t, now.minus(Duration.ofDays(5)).minusSeconds(60), 100).map { it.id }.size).describedAs("rows started before the bound are left out").isEqualTo(4)
        assertThat(actions.recent(t, now.minus(Duration.ofDays(30)), 2).map { it.id }).containsExactly(d2, u1)
        assertThat(actions.find(t, d2)!!.precheck?.verb).isEqualTo("GET")
        assertThat(actions.find(t, u1)!!.write).describedAs("a row finished without calls").isNull()

        // pruneFinishedBefore: finished rows older than the cutoff only; a RUNNING row and newer rows stay.
        assertThat(actions.pruneFinishedBefore(now.minus(Duration.ofDays(6)))).isEqualTo(3)
        assertThat(actions.find(t, d1)).isNull()
        assertThat(actions.find(t, d3)).isNull()
        assertThat(actions.find(t, r3)).describedAs("an old RUNNING claim is never pruned").isNotNull()
        assertThat(actions.find(t, k3)).describedAs("finished just after the cutoff").isNotNull()
        assertThat(actions.find(t, d2)).isNotNull()
        assertThat(actions.page(t, 0, 100)).hasSize(7)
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

        // A finding the proposal rests on, and a scan in which its licence is still assigned: settle both ways.
        val f = UUID.randomUUID()
        jdbc.sql("update agent_proposal set finding_ids = ? where id = ?").params(arrayOf(f), id).update()
        val stillLicensed = job(t)
        licensed(t, stillLicensed, s, "sku-1")
        // Its finding kept open (a DEGRADED seat) does not matter: the licence list is Licensing's, not the Reports' (ruling 25).
        assertThat(proposals.settleUnknown(t, stillLicensed, emptyList(), setOf(f), now, now)).describedAs("the licence is still assigned").isEqualTo(0 to 1)
        assertThat(proposals.find(t, id)!!.state).isEqualTo(ProposalState.FAILED)
        assertThat(proposals.find(t, id)!!.holdReason).isNull()

        val id2 = approved(t, s, "sku-2")
        proposals.setHold(t, id2, HoldReason.UNKNOWN_OUTCOME)
        jdbc.sql("update agent_proposal set finding_ids = ? where id = ?").params(arrayOf(f), id2).update()
        assertThat(proposals.settleUnknown(t, job(t), emptyList(), setOf(f), now, now)).describedAs("the licence is gone: landed, whatever the finding").isEqualTo(1 to 0)
        assertThat(proposals.find(t, id2)!!.state).isEqualTo(ProposalState.EXECUTED)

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

    @Test
    fun `an unknown outcome settles only from a scan that started after the action finished`() {
        val t = tenants.create("C-act-settle", "actsettle.test").id
        val s = seat(t)
        val resolved = UUID.randomUUID()
        val stillOpen = UUID.randomUUID()
        fun unknownAt(sku: String, finding: UUID, finishedAt: Instant): UUID {
            val id = approved(t, s, sku)
            jdbc.sql("update agent_proposal set finding_ids = ? where id = ?").params(arrayOf(finding), id).update()
            val a = actions.claim(t, proposals.find(t, id)!!, "Google-Apps", "admin@t.test", now, now)!!
            assertThat(actions.finish(t, a, null, null, ActionOutcome.UNKNOWN_OUTCOME, "NO_ANSWER", finishedAt)).isTrue()
            assertThat(proposals.setHold(t, id, HoldReason.UNKNOWN_OUTCOME)).isTrue()
            return id
        }
        val landed = unknownAt("sku-l", resolved, now.plusSeconds(5))
        val notLanded = unknownAt("sku-n", stillOpen, now.plusSeconds(5))
        val scan = job(t)
        licensed(t, scan, s, "sku-n")
        verdict(t, scan, s, suspended = false)
        val landedRow = actions.latestForProposal(t, landed)!!
        val notLandedRow = actions.latestForProposal(t, notLanded)!!

        // A scan that started before the write finished may have read the domain before it: it settles neither.
        assertThat(proposals.settleUnknown(t, scan, listOf(resolved), emptySet(), now.plusSeconds(2), now.plusSeconds(600))).isEqualTo(0 to 0)
        assertThat(proposals.find(t, landed)!!.holdReason).isEqualTo(HoldReason.UNKNOWN_OUTCOME)
        assertThat(proposals.find(t, notLanded)!!.state).isEqualTo(ProposalState.APPROVED)
        // Started at the very instant it finished: still not after it.
        assertThat(proposals.settleUnknown(t, scan, listOf(resolved), emptySet(), now.plusSeconds(5), now.plusSeconds(600))).isEqualTo(0 to 0)
        assertThat(actions.find(t, landedRow.id)!!.outcome).describedAs("a deferred row keeps its outcome").isEqualTo(ActionOutcome.UNKNOWN_OUTCOME)
        assertThat(actions.hasUnknownOutcome(t, landed)).describedAs("so the claim still refuses it").isTrue()

        // The next scan, started after the write finished, settles both ways.
        assertThat(proposals.settleUnknown(t, scan, listOf(resolved), emptySet(), now.plusSeconds(10), now.plusSeconds(600))).isEqualTo(1 to 1)
        assertThat(proposals.find(t, landed)!!.state).isEqualTo(ProposalState.EXECUTED)
        assertThat(proposals.find(t, notLanded)!!.state).isEqualTo(ProposalState.FAILED)

        // Ruling 24: the evidence row's conclusion is relabelled with the proposal, in the same statement; Google's calls and the times are not.
        val done = actions.find(t, landedRow.id)!!
        assertThat(done.outcome to done.reason).isEqualTo(ActionOutcome.DONE to "SETTLED_BY_SCAN")
        val failed = actions.find(t, notLandedRow.id)!!
        assertThat(failed.outcome to failed.reason).isEqualTo(ActionOutcome.FAILED to "UNKNOWN_OUTCOME_UNSETTLED")
        assertThat(listOf(done, failed).map { it.copy(outcome = ActionOutcome.UNKNOWN_OUTCOME, reason = "NO_ANSWER") }).containsExactly(landedRow, notLandedRow)
        assertThat(actions.hasUnknownOutcome(t, landed)).isFalse()
    }

    @Test
    fun `a resolved finding never skips a proposal whose call is in flight, nor one held for an unknown outcome`() {
        val t = tenants.create("C-act-skip", "actskip.test").id
        val f = UUID.randomUUID()
        fun onFinding(id: UUID) = jdbc.sql("update agent_proposal set finding_ids = ? where id = ?").params(arrayOf(f), id).update()
        val running = approved(t, seat(t)).also(::onFinding)
        actions.claim(t, proposals.find(t, running)!!, "Google-Apps", "admin@t.test", now, now)
        val waiting = approved(t, seat(t)).also(::onFinding)
        val unknown = approved(t, seat(t)).also(::onFinding)
        proposals.setHold(t, unknown, HoldReason.UNKNOWN_OUTCOME)

        assertThat(proposals.skipWhoseFindingResolved(t, listOf(f), now)).isEqualTo(1)
        assertThat(proposals.find(t, unknown)!!.state).describedAs("only settleUnknown ends an unknown outcome").isEqualTo(ProposalState.APPROVED)
        assertThat(proposals.find(t, waiting)!!.state).isEqualTo(ProposalState.SKIPPED_CHANGED)
        assertThat(proposals.find(t, running)!!.state).describedAs("the executor finishes it from Google's answer").isEqualTo(ProposalState.APPROVED)
    }

    /** What RosterStage records when Licensing names addresses no Directory user has: one assignment per SKU in [skus]. */
    private fun unmatched(tenantId: UUID, jobId: UUID, vararg skus: String) {
        val assignments = skus.joinToString(",") { """{"userId":"old@t.test","productId":"Google-Apps","skuId":"$it","skuName":"$it"}""" }
        jdbc.sql(
            """insert into scan_evidence (id, tenant_id, scan_job_id, api, endpoint, request_params, response_body, http_status)
               values (?, ?, ?, 'licensing', 'licenseAssignments.unmatched', '{}'::jsonb, ?::jsonb, 200)""",
        ).params(UUID.randomUUID(), tenantId, jobId, """{"excludedCount":${skus.size},"reason":"x","assignments":[$assignments]}""").update()
    }

    @Test
    fun `a missing licence settles nothing while the scan left one of its SKU unmatched, and a seat gone from the scan is DONE as seat gone`() {
        val t = tenants.create("C-act-unmatched", "actunmatched.test").id
        val scan = job(t)
        unmatched(t, scan, "sku-1")
        fun unknownRelease(seatId: UUID, sku: String, inScan: Boolean): Pair<UUID, UUID> {
            if (inScan) verdict(t, scan, seatId, suspended = false)
            val id = approved(t, seatId, sku)
            val a = actions.claim(t, proposals.find(t, id)!!, "Google-Apps", "admin@t.test", now, now)!!
            assertThat(actions.finish(t, a, null, null, ActionOutcome.UNKNOWN_OUTCOME, "NO_ANSWER", now)).isTrue()
            assertThat(proposals.setHold(t, id, HoldReason.UNKNOWN_OUTCOME)).isTrue()
            return id to a
        }
        val (ambiguous, ambiguousRow) = unknownRelease(seat(t), "sku-1", inScan = true)
        val (otherSku, otherSkuRow) = unknownRelease(seat(t), "sku-2", inScan = true)
        val (gone, goneRow) = unknownRelease(seat(t), "sku-2", inScan = false)

        assertThat(proposals.settleUnknown(t, scan, emptyList(), emptySet(), now.plusSeconds(10), now.plusSeconds(600))).isEqualTo(2 to 0)
        assertThat(proposals.find(t, ambiguous)!!.holdReason).describedAs("its SKU may be the unmatched one, under an old address").isEqualTo(HoldReason.UNKNOWN_OUTCOME)
        assertThat(actions.find(t, ambiguousRow)!!.outcome).isEqualTo(ActionOutcome.UNKNOWN_OUTCOME)
        assertThat(proposals.find(t, otherSku)!!.state).isEqualTo(ProposalState.EXECUTED)
        assertThat(actions.find(t, otherSkuRow)!!.reason).isEqualTo("SETTLED_BY_SCAN")
        assertThat(proposals.find(t, gone)!!.state).isEqualTo(ProposalState.EXECUTED)
        val goneAction = actions.find(t, goneRow)!!
        assertThat(goneAction.outcome to goneAction.reason).isEqualTo(ActionOutcome.DONE to ActionRules.SETTLED_SEAT_GONE)
    }

    @Test
    fun `an archived seat is not gone, and the unmatched hold lapses once the scan starts 14 days after the action`() {
        val t = tenants.create("C-act-archived", "actarchived.test").id
        val scan = job(t)
        unmatched(t, scan, "sku-1")
        fun unknownRelease(seatId: UUID, sku: String): Pair<UUID, UUID> {
            val id = approved(t, seatId, sku)
            val a = actions.claim(t, proposals.find(t, id)!!, "Google-Apps", "admin@t.test", now, now)!!
            assertThat(actions.finish(t, a, null, null, ActionOutcome.UNKNOWN_OUTCOME, "NO_ANSWER", now)).isTrue()
            assertThat(proposals.setHold(t, id, HoldReason.UNKNOWN_OUTCOME)).isTrue()
            return id to a
        }
        // Archived after the release: still in the Directory (no verdict, as the calculator skips archived users), its licence measured absent.
        val archivedSeat = seat(t)
        jdbc.sql("update seat set archived = true where id = ?").param(archivedSeat).update()
        val (archived, archivedRow) = unknownRelease(archivedSeat, "sku-2")
        val held = seat(t).also { verdict(t, scan, it, suspended = false) }
        val (ambiguous, ambiguousRow) = unknownRelease(held, "sku-1")

        val bound = ActionRules.UNMATCHED_SKU_WAIT
        assertThat(proposals.settleUnknown(t, scan, emptyList(), emptySet(), now.plus(bound).minusSeconds(1), now.plus(bound))).isEqualTo(1 to 0)
        val archivedAction = actions.find(t, archivedRow)!!
        assertThat(archivedAction.outcome to archivedAction.reason).describedAs("archived is not gone").isEqualTo(ActionOutcome.DONE to "SETTLED_BY_SCAN")
        assertThat(ActionRules.undoable(archivedAction, laterAction = false, now = now)).isTrue()
        assertThat(proposals.find(t, archived)!!.state).isEqualTo(ProposalState.EXECUTED)
        assertThat(proposals.find(t, ambiguous)!!.holdReason).describedAs("still inside the bound").isEqualTo(HoldReason.UNKNOWN_OUTCOME)

        // A scan started past the bound, the unmatched evidence still there: settled from the measurement.
        assertThat(proposals.settleUnknown(t, scan, emptyList(), emptySet(), now.plus(bound).plusSeconds(1), now.plus(Duration.ofDays(15)))).isEqualTo(1 to 0)
        assertThat(proposals.find(t, ambiguous)!!.state).isEqualTo(ProposalState.EXECUTED)
        assertThat(actions.find(t, ambiguousRow)!!.reason).isEqualTo("SETTLED_BY_SCAN")
    }

    @Test
    fun `expire never lapses an APPROVED row with an unknown outcome, and holds one whose hold was lost so the scan settles it`() {
        val t = tenants.create("C-act-exp-unk", "actexpunk.test").id
        val lost = approved(t, seat(t))
        val a = actions.claim(t, proposals.find(t, lost)!!, "Google-Apps", "admin@t.test", now, now)!!
        assertThat(actions.finish(t, a, null, null, ActionOutcome.UNKNOWN_OUTCOME, "CLAIM_TIMED_OUT", now)).isTrue()
        assertThat(proposals.find(t, lost)!!.holdReason).describedAs("as a reap from an older release could leave it").isNull()
        jdbc.sql("update agent_proposal set expires_at = ? where id = ?").params(Timestamp.from(now.minusSeconds(60)), lost).update()

        assertThat(proposals.expire(t, now)).isEqualTo(0)
        assertThat(proposals.expireApproved(t, lost, now)).isFalse()
        val after = proposals.find(t, lost)!!
        assertThat(after.state).isEqualTo(ProposalState.APPROVED)
        assertThat(after.holdReason).describedAs("held, so settleUnknown ends it; pendingApprovals never lists an expired row").isEqualTo(HoldReason.UNKNOWN_OUTCOME)
        assertThat(proposals.settleUnknown(t, job(t), emptyList(), emptySet(), now.plusSeconds(10), now.plusSeconds(600))).isEqualTo(1 to 0)
    }

    @Test
    fun `expire also lapses an APPROVED row that only waits, never an unknown outcome or a call in flight`() {
        val t = tenants.create("C-act-exp", "actexp.test").id
        val held = approved(t, seat(t)); proposals.setHold(t, held, HoldReason.SCOPE_REQUIRED)
        val plain = approved(t, seat(t))
        val unknown = approved(t, seat(t)); proposals.setHold(t, unknown, HoldReason.UNKNOWN_OUTCOME)
        val running = approved(t, seat(t))
        actions.claim(t, proposals.find(t, running)!!, "Google-Apps", "admin@t.test", now, now)
        val fresh = approved(t, seat(t))
        jdbc.sql("update agent_proposal set expires_at = ? where tenant_id = ? and id in (?, ?, ?, ?)")
            .params(java.sql.Timestamp.from(now.minusSeconds(60)), t, held, plain, unknown, running).update()

        assertThat(proposals.expire(t, now)).isEqualTo(2)

        assertThat(proposals.find(t, held)!!.state).isEqualTo(ProposalState.EXPIRED)
        assertThat(proposals.find(t, plain)!!.state).isEqualTo(ProposalState.EXPIRED)
        assertThat(proposals.find(t, unknown)!!.state).isEqualTo(ProposalState.APPROVED)
        assertThat(proposals.find(t, running)!!.state).isEqualTo(ProposalState.APPROVED)
        assertThat(proposals.find(t, fresh)!!.state).isEqualTo(ProposalState.APPROVED)
        assertThat(proposals.expireApproved(t, unknown, now)).isFalse()
        assertThat(proposals.expireApproved(t, running, now)).isFalse()
        assertThat(proposals.expireApproved(t, fresh, now)).describedAs("not yet past its time").isFalse()
    }

    @Test
    fun `the newest action per proposal and the action that undid each, for the tenant asked`() {
        val t = tenants.create("C-act-lu", "actlu.test").id
        val other = tenants.create("C-act-lu2", "actlu2.test").id
        val s = seat(t)
        val p1 = proposals.find(t, approved(t, s, "sku-a"))!!
        val p2 = proposals.find(t, approved(t, s, "sku-b"))!!
        val p3 = proposals.find(t, approved(t, s, "sku-c"))!!
        val release = actions.claim(t, p1, "Google-Apps", "admin@t.test", now, now)!!
        actions.finish(t, release, null, null, ActionOutcome.DONE, null, now.plusSeconds(1))
        val failedUndo = actions.claim(t, p2.copy(undoOfActionId = release), "Google-Apps", "admin@t.test", now, now.plusSeconds(10))!!
        actions.finish(t, failedUndo, null, null, ActionOutcome.FAILED, "HTTP_403", now.plusSeconds(11))
        val doneUndo = actions.claim(t, p3.copy(undoOfActionId = release), "Google-Apps", "admin@t.test", now, now.plusSeconds(20))!!
        actions.finish(t, doneUndo, null, null, ActionOutcome.DONE, null, now.plusSeconds(21))

        val latest = actions.latestForProposals(t, listOf(p1.id, p2.id, p3.id, UUID.randomUUID()))
        assertThat(latest.mapValues { it.value.id }).isEqualTo(mapOf(p1.id to release, p2.id to failedUndo, p3.id to doneUndo))
        assertThat(actions.latestForProposals(other, listOf(p1.id))).describedAs("another tenant's").isEmpty()
        assertThat(actions.latestForProposals(t, emptyList())).isEmpty()

        assertThat(actions.undoneBy(t, listOf(release, failedUndo))).describedAs("only a DONE undo counts").isEqualTo(mapOf(release to doneUndo))
        assertThat(actions.undoneBy(other, listOf(release))).isEmpty()
        assertThat(actions.undoneBy(t, emptyList())).isEmpty()
    }
}
