package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.agent.ActionSchedule
import com.licencereclaim.agent.DecisionChannel
import com.licencereclaim.agent.HoldReason
import com.licencereclaim.agent.ProposalCandidate
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.agent.ProposalState
import com.licencereclaim.agent.Realisable
import com.licencereclaim.agent.Schedule
import com.licencereclaim.agent.SubjectType
import com.licencereclaim.money.Currency
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.simple.JdbcClient
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** Scheduled approvals in `agent_proposal` (scheduled actions spec §3.1, §4, §7; V47). */
class ProposalRepositoryTest(
    @Autowired val jdbc: JdbcClient,
    @Autowired val proposals: ProposalRepository,
    @Autowired val actions: ActionRepository,
    @Autowired val tenants: TenantRepository,
) : PostgresTestBase() {
    private val now = Instant.parse("2026-11-21T10:00:00Z")
    private val berlin = ZoneId.of("Europe/Berlin")

    private fun seat(tenantId: UUID): UUID {
        val id = UUID.randomUUID()
        jdbc.sql(
            """insert into seat (id, tenant_id, google_user_id, primary_email, suspended, archived, org_unit_path, creation_time, first_seen_at, last_seen_at)
               values (?, ?, ?, ?, false, false, '/', now(), now(), now())""",
        ).params(id, tenantId, "g-$id", "u-$id@t.test").update()
        return id
    }

    private fun proposed(tenantId: UUID, findings: List<UUID> = emptyList(), seat: UUID = seat(tenantId)): UUID {
        val c = ProposalCandidate(ProposalKind.RELEASE_LICENCE, SubjectType.SEAT, seat, "sku-1", findings, 1000, Currency.EUR, PriceProvenance.LIST_PRICE_ESTIMATE, Realisable.NOW, "x")
        return proposals.insertAll(tenantId, listOf(c), now, now.plus(Duration.ofDays(14))).single()
    }

    private fun approved(tenantId: UUID, at: Instant = now, findings: List<UUID> = emptyList()): UUID {
        val id = proposed(tenantId, findings)
        assertThat(proposals.decide(tenantId, id, ProposalState.APPROVED, "admin@t.test", DecisionChannel.APP, null, null, at)).isTrue()
        return id
    }

    /** A schedule due on [date] at 06:00 Berlin, its window 72 hours. */
    private fun schedule(date: LocalDate, plan: PlanType = PlanType.FLEXIBLE, renewal: LocalDate? = null): Schedule {
        val due = date.atTime(6, 0).atZone(berlin).toInstant()
        return Schedule(date, berlin, due, due.plus(Duration.ofHours(72)), plan, renewal, now)
    }

    private fun scheduled(tenantId: UUID, s: Schedule, at: Instant = now, findings: List<UUID> = emptyList()): UUID {
        val id = proposed(tenantId, findings)
        assertThat(proposals.approveScheduled(tenantId, id, "admin@t.test", DecisionChannel.APP, at, s, s.runBy.plus(Duration.ofDays(14)))).isTrue()
        return id
    }

    @Test
    fun `an approval with a date is stored whole, in one statement, only from PROPOSED`() {
        val t = tenants.create("C-sched-store", "sched-store.test").id
        val s = schedule(LocalDate.of(2026, 12, 15), PlanType.ANNUAL_COMMITMENT, LocalDate.of(2027, 6, 1))
        val id = scheduled(t, s)
        val p = proposals.find(t, id)!!
        assertThat(p.state).isEqualTo(ProposalState.APPROVED)
        assertThat(p.decidedAt).isEqualTo(now)
        assertThat(p.decidedBy).isEqualTo("admin@t.test")
        assertThat(p.schedule).isEqualTo(s)
        assertThat(p.expiresAt).describedAs("14 days after its window ends (spec §1.4)").isEqualTo(s.runBy.plus(Duration.ofDays(14)))
        assertThat(proposals.approveScheduled(t, id, "admin@t.test", DecisionChannel.APP, now, s, now.plus(Duration.ofDays(30)))).describedAs("already approved").isFalse()

        val expired = proposed(t)
        assertThat(proposals.approveScheduled(t, expired, "a@t.test", DecisionChannel.APP, now.plus(Duration.ofDays(15)), s, now.plus(Duration.ofDays(30))))
            .describedAs("past its expiry").isFalse()
        assertThat(proposals.find(t, expired)!!.state).isEqualTo(ProposalState.PROPOSED)
        assertThat(proposals.find(t, approved(t))!!.schedule).describedAs("an immediate approval has none").isNull()
    }

    @Test
    fun `a scheduled row is invisible to both runner queries until it is due, and a held one for the admin never shows`() {
        val t = tenants.create("C-sched-due", "sched-due.test").id
        val s = schedule(LocalDate.of(2026, 12, 15))
        val id = scheduled(t, s)
        val immediate = approved(t)

        fun pending(at: Instant) = proposals.pendingApprovals(t, at).map { it.id }
        fun queued(at: Instant) = t in proposals.tenantsWithPendingApprovals(at)

        assertThat(pending(now)).containsExactly(immediate)
        assertThat(proposals.finishExecution(t, immediate, ProposalState.EXECUTED, now)).isTrue()
        assertThat(pending(s.dueAt.minusMillis(1))).describedAs("a millisecond before 06:00").isEmpty()
        assertThat(pending(s.dueAt)).describedAs("due at 06:00 sharp").containsExactly(id)
        assertThat(queued(s.dueAt.minusMillis(1))).describedAs("not queued for a row that is not due").isFalse()
        assertThat(queued(s.dueAt)).isTrue()

        HoldReason.NOT_RUN_AGAIN.forEach { hold ->
            assertThat(proposals.setHold(t, id, hold)).isTrue()
            assertThat(pending(s.dueAt)).describedAs("held $hold").isEmpty()
            assertThat(queued(s.dueAt)).describedAs("held $hold queues nothing (ruling 612)").isFalse()
        }
        listOf(HoldReason.NOT_PAID, HoldReason.SCAN_STALE, HoldReason.RATE_LIMITED, HoldReason.SCOPE_REQUIRED).forEach { hold ->
            assertThat(proposals.setHold(t, id, hold)).isTrue()
            assertThat(pending(s.dueAt)).describedAs("held $hold is judged again each sweep").containsExactly(id)
            assertThat(queued(s.dueAt)).isTrue()
        }
    }

    @Test
    fun `rows run in the order they fall due, then the order approved`() {
        val t = tenants.create("C-sched-order", "sched-order.test").id
        val late = scheduled(t, schedule(LocalDate.of(2026, 12, 16)), at = now)
        val early = scheduled(t, schedule(LocalDate.of(2026, 12, 15)), at = now.plusSeconds(5))
        val sameDayLater = scheduled(t, schedule(LocalDate.of(2026, 12, 15)), at = now.plusSeconds(10))
        val immediateOld = approved(t, at = now.minusSeconds(60))
        val immediateNew = approved(t, at = now.plusSeconds(1))
        // Every row still unexpired when the last is due.
        jdbc.sql("update agent_proposal set expires_at = timestamptz '2027-06-01 00:00:00+00' where tenant_id = ?").param(t).update()
        val at = Instant.parse("2026-12-17T06:00:00Z")
        assertThat(proposals.pendingApprovals(t, at).map { it.id })
            .describedAs("unscheduled rows keep their own order; scheduled ones sit at their due time")
            .containsExactly(immediateOld, immediateNew, early, sameDayLater, late)
    }

    @Test
    fun `the scan's two skips leave a scheduled row, which ends only through the executor`() {
        val t = tenants.create("C-sched-skips", "sched-skips.test").id
        val finding = UUID.randomUUID()
        val s = scheduled(t, schedule(LocalDate.of(2026, 12, 15)), findings = listOf(finding))
        val immediate = approved(t, findings = listOf(finding))
        val seatOfS = proposals.find(t, s)!!.subjectId!!

        assertThat(proposals.skipWhoseFindingResolved(t, listOf(finding), now)).isEqualTo(1)
        assertThat(proposals.find(t, immediate)!!.state).describedAs("today's behaviour, unchanged").isEqualTo(ProposalState.SKIPPED_CHANGED)
        assertThat(proposals.find(t, s)!!.state).isEqualTo(ProposalState.APPROVED)
        assertThat(proposals.skipProposedOnSeats(t, setOf(seatOfS), now)).isZero()
        assertThat(proposals.find(t, s)!!.state).isEqualTo(ProposalState.APPROVED)
    }

    @Test
    fun `a returned approval loses its schedule and lives 14 days from the return, while an immediate one keeps its expiry`() {
        val t = tenants.create("C-sched-return", "sched-return.test").id
        val s = scheduled(t, schedule(LocalDate.of(2027, 2, 10)))
        val immediate = approved(t)
        val expiryBefore = proposals.find(t, immediate)!!.expiresAt
        val returnedAt = now.plus(Duration.ofDays(2))
        assertThat(proposals.returnApprovalsOfReplacedAdmin(t, "new@t.test", returnedAt)).isEqualTo(2)
        val back = proposals.find(t, s)!!
        assertThat(back.state).isEqualTo(ProposalState.PROPOSED)
        assertThat(back.schedule).isNull()
        assertThat(back.expiresAt).isEqualTo(returnedAt.plus(Duration.ofDays(14)))
        assertThat(columns(t, s)).describedAs("all seven columns null").containsOnlyNulls()
        assertThat(proposals.find(t, immediate)!!.expiresAt).describedAs("unchanged (parity)").isEqualTo(expiryBefore)
    }

    @Test
    fun `a reschedule re-snapshots a waiting scheduled row and clears its hold, and Run now clears the schedule`() {
        val t = tenants.create("C-sched-move", "sched-move.test").id
        val first = schedule(LocalDate.of(2026, 12, 15))
        val id = scheduled(t, first)
        assertThat(proposals.setHold(t, id, HoldReason.PLAN_CHANGED)).isTrue()
        val moved = schedule(LocalDate.of(2026, 12, 20), PlanType.ANNUAL_COMMITMENT, LocalDate.of(2027, 3, 1)).copy(scheduledAt = now.plusSeconds(60))
        assertThat(proposals.reschedule(t, id, moved, moved.runBy.plus(Duration.ofDays(14)), now)).isTrue()
        val p = proposals.find(t, id)!!
        assertThat(p.schedule).isEqualTo(moved)
        assertThat(p.holdReason).isNull()
        assertThat(p.decidedAt).describedAs("the first approval's (ruling 613)").isEqualTo(now)
        assertThat(p.expiresAt).isEqualTo(moved.runBy.plus(Duration.ofDays(14)))

        assertThat(proposals.setHold(t, id, HoldReason.SCHEDULE_MISSED)).isTrue()
        assertThat(proposals.reschedule(t, id, null, now.plus(Duration.ofDays(14)), now)).isTrue()
        val runNow = proposals.find(t, id)!!
        assertThat(runNow.schedule).isNull()
        assertThat(runNow.holdReason).isNull()
        assertThat(runNow.state).isEqualTo(ProposalState.APPROVED)
        assertThat(proposals.pendingApprovals(t, now).map { it.id }).contains(id)
        assertThat(proposals.reschedule(t, id, moved, now.plus(Duration.ofDays(30)), now)).describedAs("no schedule left to change (ruling 618)").isFalse()
        assertThat(proposals.reschedule(t, approved(t), moved, now.plus(Duration.ofDays(30)), now)).describedAs("an immediate approval").isFalse()
    }

    @Test
    fun `an immediate approval never carries an old Run-now moment (ruling 662)`() {
        val t = tenants.create("C-sched-runnow-left", "sched-runnow-left.test").id
        val id = proposed(t)
        // As a proposal can be left by hand or by an older file: PROPOSED with a Run-now moment from an earlier approval.
        jdbc.sql("update agent_proposal set run_now_at = ? where tenant_id = ? and id = ?").params(java.sql.Timestamp.from(now.minus(Duration.ofDays(3))), t, id).update()
        assertThat(proposals.find(t, id)!!.runNowAt).isNotNull()
        assertThat(proposals.decide(t, id, ProposalState.APPROVED, "admin@t.test", DecisionChannel.APP, null, null, now)).isTrue()
        assertThat(proposals.find(t, id)!!.runNowAt).isNull()
        assertThat(actions.claim(t, proposals.find(t, id)!!, "Google-Apps", "admin@t.test", now, now)!!.let { actions.find(t, it)!!.runNowAt }).describedAs("the evidence row says nothing of a Run now").isNull()
    }

    @Test
    fun `a row with a call in flight or an unknown outcome, or past its expiry, is never rescheduled`() {
        val t = tenants.create("C-sched-flight", "sched-flight.test").id
        val s = schedule(LocalDate.of(2026, 12, 15))
        val running = scheduled(t, s)
        assertThat(actions.claim(t, proposals.find(t, running)!!, "Google-Apps", "admin@t.test", now, now)).isNotNull()
        assertThat(proposals.reschedule(t, running, null, now.plus(Duration.ofDays(14)), now)).describedAs("RUNNING").isFalse()
        assertThat(proposals.find(t, running)!!.schedule).isEqualTo(s)

        val unknown = scheduled(t, s)
        val claim = actions.claim(t, proposals.find(t, unknown)!!, "Google-Apps", "admin@t.test", now, now)!!
        actions.finish(t, claim, null, null, com.licencereclaim.agent.ActionOutcome.UNKNOWN_OUTCOME, "x", now)
        assertThat(proposals.reschedule(t, unknown, null, now.plus(Duration.ofDays(14)), now)).describedAs("unknown outcome").isFalse()

        val old = scheduled(t, s)
        assertThat(proposals.reschedule(t, old, null, now.plus(Duration.ofDays(99)), s.runBy.plus(Duration.ofDays(14)))).describedAs("expired").isFalse()
    }

    @Test
    fun `the caps count scheduled approvals by date and in all, and the waiting list is soonest first`() {
        val t = tenants.create("C-sched-count", "sched-count.test").id
        val d15 = LocalDate.of(2026, 12, 15)
        val a = scheduled(t, schedule(d15))
        val b = scheduled(t, schedule(d15), at = now.plusSeconds(1))
        val c = scheduled(t, schedule(LocalDate.of(2026, 12, 10)))
        approved(t)
        assertThat(proposals.countScheduled(t, d15)).isEqualTo(2)
        assertThat(proposals.countScheduled(t, LocalDate.of(2026, 12, 10))).isEqualTo(1)
        assertThat(proposals.countScheduled(t, null)).isEqualTo(3)
        assertThat(proposals.scheduledWaiting(t).map { it.id }).containsExactly(c, a, b)
        assertThat(proposals.finishExecution(t, c, ProposalState.EXECUTED, now)).isTrue()
        assertThat(proposals.countScheduled(t, null)).describedAs("a row that ran no longer waits").isEqualTo(2)
        assertThat(actions.claim(t, proposals.find(t, a)!!, "Google-Apps", "admin@t.test", now, now)).isNotNull()
        assertThat(proposals.scheduledWaiting(t).map { it.id }).describedAs("not one with a call in flight").containsExactly(b)
    }

    @Test
    fun `a plan type change, or an annual renewal change, holds the scheduled rows, and nothing else does`() {
        val t = tenants.create("C-sched-plan", "sched-plan.test").id
        val renewal = LocalDate.of(2027, 3, 1)
        val annual = scheduled(t, schedule(LocalDate.of(2026, 12, 15), PlanType.ANNUAL_COMMITMENT, renewal))
        val flexible = scheduled(t, schedule(LocalDate.of(2026, 12, 15), PlanType.FLEXIBLE, renewal))
        val missed = scheduled(t, schedule(LocalDate.of(2026, 12, 15), PlanType.ANNUAL_COMMITMENT, renewal))
        proposals.setHold(t, missed, HoldReason.SCHEDULE_MISSED)
        val immediate = approved(t)

        assertThat(proposals.holdPlanChanged(t, PlanType.ANNUAL_COMMITMENT, renewal)).describedAs("the annual one matches").isEqualTo(1)
        assertThat(proposals.find(t, flexible)!!.holdReason).isEqualTo(HoldReason.PLAN_CHANGED)
        assertThat(proposals.find(t, annual)!!.holdReason).isNull()
        proposals.setHold(t, flexible, null)
        assertThat(proposals.holdPlanChanged(t, PlanType.FLEXIBLE, LocalDate.of(2027, 4, 1)))
            .describedAs("a Flexible tenant's renewal date is not what the saving waits for").isEqualTo(1)
        assertThat(proposals.find(t, annual)!!.holdReason).isEqualTo(HoldReason.PLAN_CHANGED)
        assertThat(proposals.find(t, flexible)!!.holdReason).isNull()
        proposals.setHold(t, annual, null)
        assertThat(proposals.holdPlanChanged(t, PlanType.ANNUAL_COMMITMENT, LocalDate.of(2027, 3, 2))).isEqualTo(2)
        assertThat(proposals.find(t, annual)!!.holdReason).isEqualTo(HoldReason.PLAN_CHANGED)
        assertThat(proposals.find(t, missed)!!.holdReason).describedAs("already waits for the admin").isEqualTo(HoldReason.SCHEDULE_MISSED)
        assertThat(proposals.find(t, immediate)!!.holdReason).isNull()
    }

    @Test
    fun `the claim copies the schedule onto the evidence row, and an immediate claim carries none`() {
        val t = tenants.create("C-sched-claim", "sched-claim.test").id
        val s = schedule(LocalDate.of(2026, 12, 15))
        val p = proposals.find(t, scheduled(t, s))!!
        val row = actions.find(t, actions.claim(t, p, "Google-Apps", p.decidedBy, p.decidedAt, s.dueAt)!!)!!
        assertThat(row.scheduled).isEqualTo(ActionSchedule(s.scheduledFor, s.zone, s.dueAt, s.scheduledAt))
        val q = proposals.find(t, approved(t))!!
        assertThat(actions.find(t, actions.claim(t, q, "Google-Apps", q.decidedBy, q.decidedAt, now)!!)!!.scheduled).isNull()
    }

    @Test
    fun `V47 refuses a half-written schedule and a window that ends before it is due, and takes a row with none`() {
        val t = tenants.create("C-sched-ck", "sched-ck.test").id
        val id = approved(t)
        fun set(sql: String, vararg params: Any?) = jdbc.sql("update agent_proposal set $sql where tenant_id = ? and id = ?").params(*params, t, id).update()
        val due = Timestamp.from(Instant.parse("2026-12-15T05:00:00Z"))
        assertThatThrownBy { set("scheduled_for = date '2026-12-15'") }.isInstanceOf(DataIntegrityViolationException::class.java)
        assertThatThrownBy {
            set("scheduled_for = date '2026-12-15', scheduled_zone = 'Europe/Berlin', due_at = ?, run_by = ?, scheduled_at = now()", due, Timestamp.from(due.toInstant().plusSeconds(60)))
        }.describedAs("no plan").isInstanceOf(DataIntegrityViolationException::class.java)
        assertThatThrownBy {
            set("scheduled_for = date '2026-12-15', scheduled_zone = 'Europe/Berlin', due_at = ?, run_by = ?, scheduled_plan = 'FLEXIBLE', scheduled_at = now()", due, due)
        }.describedAs("run_by = due_at").isInstanceOf(DataIntegrityViolationException::class.java)
        assertThat(set("scheduled_for = date '2026-12-15', scheduled_zone = 'Europe/Berlin', due_at = ?, run_by = ?, scheduled_plan = 'FLEXIBLE', scheduled_at = now()",
            due, Timestamp.from(due.toInstant().plusSeconds(1)))).describedAs("whole, renewal left null").isEqualTo(1)
        // What the release still running during a deploy writes: none of the new columns (ruling 623).
        assertThat(proposed(t)).isNotNull()
    }

    private fun columns(t: UUID, id: UUID): List<Any?> =
        jdbc.sql("select scheduled_for, scheduled_zone, due_at, run_by, scheduled_plan, scheduled_renewal, scheduled_at from agent_proposal where tenant_id = ? and id = ?")
            .params(t, id).query { rs, _ -> (1..7).map { rs.getObject(it) } }.single()
}
