package com.licencereclaim.agent

import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.billing.Entitlement
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.write.GoogleWriterFactory
import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.ActionRepository
import com.licencereclaim.persistence.AddOnRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.SeatRecord
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.savings.PlanType
import com.licencereclaim.scan.SavingsRecomputeService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.never
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.test.util.AopTestUtils
import org.springframework.test.util.ReflectionTestUtils
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit

/** A clock a test moves by hand, as the e2e harness's `MutableClock` does. */
class MovableClock(private var at: Instant) : Clock() {
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId): Clock = this
    override fun instant(): Instant = at
    fun moveTo(instant: Instant) { at = instant }
}

/** A scheduled approval at the due time (scheduled actions spec §3.1, §3.2, §3.4; spec §10.1's third bullet). */
class ActionExecutorScheduleTest : ActionsTestBase() {
    @Autowired lateinit var proposals: ProposalRepository
    @Autowired lateinit var actions: ActionRepository
    @Autowired lateinit var findings: FindingRepository
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var agentProps: AgentProperties
    @Autowired lateinit var writerFactory: GoogleWriterFactory
    @Autowired lateinit var proposalContexts: ProposalContexts
    @Autowired lateinit var addOnRepository: AddOnRepository
    @Autowired lateinit var recompute: SavingsRecomputeService
    @Autowired lateinit var entitlement: Entitlement
    @Autowired lateinit var jdbcTemplate: JdbcTemplate
    @Autowired lateinit var txManager: PlatformTransactionManager

    private val start: Instant = Instant.now().truncatedTo(ChronoUnit.MICROS)
    private val clock = MovableClock(start)

    private fun executor(paid: Boolean = true) = ActionExecutor(
        agentProps, tenants, jobs, proposals, findings, seats, results, addOnRepository, credentials, actions, writerFactory, proposalContexts, clock,
        entitlement = if (paid) entitlement else Entitlement { false },
    )

    private fun scanned(tag: String, plan: PlanType = PlanType.FLEXIBLE, renewal: LocalDate? = null): UUID {
        seedPrices(alsoFlexible = true)
        val tenant = tenants.create("C-sched-exec-$tag", "sched-exec-$tag.test")
        tenants.updatePlan(tenant.id, plan, renewal)
        credentials.save(tenant.id, "admin@sched-exec-$tag.test", "refresh-$tag", OAuthScopes.SENSITIVE)
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        return tenant.id
    }

    private fun release(t: UUID, prefix: String = "bs-dormant-0@"): Proposal {
        val seat = seatIdByEmailPrefix(t, prefix)
        return proposals.open(t, start, FixtureDomain.TODAY).first { it.subjectId == seat && it.kind == ProposalKind.RELEASE_LICENCE }
    }

    private fun tomorrow(t: UUID): LocalDate = ScheduleRules.today(tenants.find(t)!!, start).plusDays(1)

    /** Approved for [date] at [start], as the decision service stores it. */
    private fun schedule(t: UUID, p: Proposal, date: LocalDate = tomorrow(t)): Schedule {
        val s = ScheduleRules.schedule(date, tenants.find(t)!!, start)
        assertThat(proposals.approveScheduled(t, p.id, "admin@x.test", DecisionChannel.APP, start, s, ScheduleRules.expiresAt(s))).isTrue()
        return s
    }

    private fun immediate(t: UUID, p: Proposal): Proposal {
        assertThat(proposals.decide(t, p.id, ProposalState.APPROVED, "admin@x.test", DecisionChannel.APP, null, null, start)).isTrue()
        return proposals.find(t, p.id)!!
    }

    @Test
    fun `the Spring executor asks the billing entitlement, not the default that says everyone is paid`() {
        val target = AopTestUtils.getUltimateTargetObject<ActionExecutor>(executor)
        assertThat(ReflectionTestUtils.getField(target, "entitlement")).isSameAs(entitlement).isNotSameAs(Entitlement.EVERYONE)
        assertThat(ReflectionTestUtils.getField(target, "txManager")).describedAs("the preflight's savepoints (ruling 658)").isSameAs(txManager)
    }

    @Test
    fun `nothing runs before six in the morning on the date, and at six it runs with both reads and the write, the evidence carrying the schedule`() {
        val t = scanned("due")
        val p = release(t)
        val s = schedule(t, p)
        val ex = executor()
        val tenant = tenants.find(t)!!

        assertThat(ex.runPending(t)).describedAs("approved, not due").isEmpty()
        clock.moveTo(s.dueAt.minusMillis(1))
        assertThat(proposals.pendingApprovals(t, clock.instant())).isEmpty()
        assertThat(ex.execute(tenant, p.id)).describedAs("the claim's own guard, called directly").isNull()
        assertThat(writer.calls).describedAs("nothing reaches Google before due_at").isEmpty()
        assertThat(proposals.find(t, p.id)!!.holdReason).isNull()

        clock.moveTo(s.dueAt)
        val ran = ex.runPending(t)
        assertThat(ran.map { it.outcome }).containsExactly(ActionOutcome.DONE)
        assertThat(writer.calls.map { it.verb to it.endpoint }).containsExactly(
            "GET" to "directory.users.get", "GET" to "licensing.licenseAssignments.get", "DELETE" to "licensing.licenseAssignments.delete",
        )
        val row = ran.single()
        assertThat(row.scheduled).isEqualTo(ActionSchedule(s.scheduledFor, s.zone, s.dueAt, s.scheduledAt))
        assertThat(row.approvedAt).isEqualTo(start)
        assertThat(row.startedAt).isEqualTo(s.dueAt)
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.EXECUTED)
    }

    @Test
    fun `past its window it is held SCHEDULE_MISSED, before a stale scan is even looked at, and never runs late`() {
        val t = scanned("missed")
        val p = release(t)
        val s = schedule(t, p)
        val ex = executor()
        val tenant = tenants.find(t)!!
        jobs.backdateStartedAt(jobs.latestFinished(t)!!.id, start.minus(ActionRules.MAX_SCAN_AGE).minusSeconds(60))

        clock.moveTo(s.dueAt)
        assertThat(ex.execute(tenant, p.id)).isNull()
        assertThat(proposals.find(t, p.id)!!.holdReason).describedAs("inside the window").isEqualTo(HoldReason.SCAN_STALE)
        clock.moveTo(s.runBy.minusMillis(1))
        assertThat(ex.execute(tenant, p.id)).isNull()
        assertThat(proposals.find(t, p.id)!!.holdReason).isEqualTo(HoldReason.SCAN_STALE)

        clock.moveTo(s.runBy)
        assertThat(ex.execute(tenant, p.id)).isNull()
        assertThat(proposals.find(t, p.id)!!.holdReason).describedAs("missed, not waiting for a scan (ruling 612)").isEqualTo(HoldReason.SCHEDULE_MISSED)
        assertThat(proposals.pendingApprovals(t, clock.instant())).isEmpty()
        assertThat(t in proposals.tenantsWithPendingApprovals(clock.instant())).describedAs("a missed row does not queue its tenant").isFalse()

        // A fresh scan lands: still missed, nothing runs by itself.
        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        assertThat(ex.runPending(t)).isEmpty()
        assertThat(ex.execute(tenant, p.id)).isNull()
        assertThat(writer.calls).isEmpty()
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.APPROVED)
        assertThat(actions.latestForProposal(t, p.id)).isNull()
    }

    @Test
    fun `a plan type change or an annual renewal change written behind the app's back holds it at the claim, and a currency change does not`() {
        val renewal = ScheduleRules.today(tenants.find(scanned("seed-plan"))!!, start).plusDays(60)
        val t = scanned("plan", PlanType.ANNUAL_COMMITMENT, renewal)
        val ex = executor()
        val byType = release(t, "bs-dormant-0@")
        val byDate = release(t, "bs-dormant-2@")
        val s = schedule(t, byType)
        schedule(t, byDate)
        clock.moveTo(s.dueAt)

        tenants.updatePlan(t, PlanType.FLEXIBLE, renewal)
        assertThat(ex.execute(tenants.find(t)!!, byType.id)).isNull()
        assertThat(proposals.find(t, byType.id)!!.holdReason).isEqualTo(HoldReason.PLAN_CHANGED)

        tenants.updatePlan(t, PlanType.ANNUAL_COMMITMENT, renewal.plusDays(1))
        assertThat(ex.execute(tenants.find(t)!!, byDate.id)).isNull()
        assertThat(proposals.find(t, byDate.id)!!.holdReason).isEqualTo(HoldReason.PLAN_CHANGED)

        tenants.updatePlan(t, PlanType.ANNUAL_COMMITMENT, renewal)
        assertThat(ex.runPending(t)).describedAs("plan-changed rows wait for the admin even once the plan is back").isEmpty()
        assertThat(ex.execute(tenants.find(t)!!, byType.id)).isNull()
        assertThat(t in proposals.tenantsWithPendingApprovals(clock.instant())).isFalse()
        assertThat(writer.calls).isEmpty()

        val u = scanned("currency", PlanType.ANNUAL_COMMITMENT, renewal)
        val q = release(u)
        val su = schedule(u, q)
        tenants.updateCurrency(u, Currency.USD)
        clock.moveTo(su.dueAt)
        assertThat(executor().execute(tenants.find(u)!!, q.id)!!.outcome).describedAs("ruling 609").isEqualTo(ActionOutcome.DONE)
    }

    @Test
    fun `a plan change in Settings holds a waiting schedule at once, and a currency change does not`() {
        val t = scanned("settings")
        val p = release(t)
        schedule(t, p)
        recompute.changeCurrency(t, Currency.USD)
        assertThat(proposals.find(t, p.id)!!.holdReason).isNull()
        recompute.changePlan(t, PlanType.FLEXIBLE, LocalDate.of(2027, 1, 1))
        assertThat(proposals.find(t, p.id)!!.holdReason).describedAs("a Flexible renewal date changes nothing").isNull()
        recompute.changePlan(t, PlanType.UNKNOWN, null)
        assertThat(proposals.find(t, p.id)!!.holdReason).describedAs("spec §3.4").isEqualTo(HoldReason.PLAN_CHANGED)
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.APPROVED)
    }

    @Test
    fun `an unpaid plan holds every approval but an undo, scheduled or not, and a renewed plan lets it run`() {
        val t = scanned("unpaid")
        val scheduled = release(t, "bs-dormant-0@")
        val s = schedule(t, scheduled)
        val now = immediate(t, release(t, "bs-dormant-2@"))
        clock.moveTo(s.dueAt)
        val free = executor(paid = false)
        val tenant = tenants.find(t)!!
        assertThat(free.runPending(t)).isEmpty()
        assertThat(proposals.find(t, scheduled.id)!!.holdReason).isEqualTo(HoldReason.NOT_PAID)
        assertThat(proposals.find(t, now.id)!!.holdReason).describedAs("an immediate approval too (ruling 610)").isEqualTo(HoldReason.NOT_PAID)
        assertThat(writer.calls).isEmpty()
        assertThat(proposals.pendingApprovals(t, clock.instant()).map { it.id }).describedAs("re-judged each sweep").contains(scheduled.id, now.id)

        val ran = executor(paid = true).runPending(t)
        assertThat(ran.map { it.outcome }).containsOnly(ActionOutcome.DONE).hasSize(2)
        assertThat(proposals.find(t, scheduled.id)!!.state).isEqualTo(ProposalState.EXECUTED)

        // An undo of what ran is never paid-gated (ruling 16).
        val done = actions.latestForProposal(t, scheduled.id)!!
        val seat = seats.find(t, done.subjectId!!)!!
        val undo = proposals.insertUndo(
            t, ProposalCandidate(ProposalKind.REASSIGN_LICENCE, SubjectType.SEAT, seat.id, done.skuId, emptyList(), null, null, null, Realisable.NONE, "undo"),
            done.id, "admin@x.test", clock.instant(), clock.instant().plus(Duration.ofDays(14)),
        )!!
        writer.answer("GET", "licensing.licenseAssignments.get", com.licencereclaim.google.write.FakeGoogleWorkspaceWriter.Scripted(404, "{}"))
        assertThat(free.execute(tenant, undo)!!.outcome).isEqualTo(ActionOutcome.DONE)
        assertThat(actions.latestForProposal(t, undo)!!.scheduled).isNull()
    }

    @Test
    fun `two runners at the due time claim a scheduled row once, and write it once`() {
        val t = scanned("race")
        val p = release(t)
        val s = schedule(t, p)
        clock.moveTo(s.dueAt)
        val ex = executor()
        val startLine = CyclicBarrier(2)
        val runs = List(2) { CompletableFuture.supplyAsync { startLine.await(); ex.runPending(t) } }
        val ran = runs.flatMap { it.get(120, TimeUnit.SECONDS) }
        assertThat(ran.map { it.proposalId }).containsExactly(p.id)
        assertThat(writer.writes).hasSize(1)
        assertThat(jdbc.sql("select count(*) from action_evidence where tenant_id = ? and proposal_id = ?").params(t, p.id).query(Int::class.java).single()).isEqualTo(1)
    }

    @Test
    fun `preflight skips on a resolved finding, a gone seat or an admin seat, with evidence and no Google call, and leaves a valid row alone`() {
        val t = scanned("preflight")
        val ex = executor()
        val tenant = tenants.find(t)!!
        val resolved = release(t, "bs-dormant-0@")
        val admin = release(t, "bs-dormant-2@")
        val valid = proposals.open(t, start, FixtureDomain.TODAY).first {
            it.kind == ProposalKind.RELEASE_LICENCE && it.subjectId != resolved.subjectId && it.subjectId != admin.subjectId
        }
        val gone = proposals.open(t, start, FixtureDomain.TODAY).first {
            it.kind == ProposalKind.RELEASE_LICENCE && it.subjectId !in setOf(resolved.subjectId, admin.subjectId, valid.subjectId)
        }
        listOf(resolved, admin, valid, gone).forEach { schedule(t, it) }
        findings.byIds(t, resolved.findingIds).forEach { f ->
            jdbc.sql("update agent_finding set resolved_at = now() where tenant_id = ? and id = ?").params(t, f.id).update()
        }
        jdbc.sql("update seat set is_admin = true where tenant_id = ? and id = ?").params(t, admin.subjectId).update()
        // A seat the app no longer has: the judgement alone, on a copy naming no stored seat.
        val scheduledGone = proposals.find(t, gone.id)!!.copy(subjectId = UUID.randomUUID())

        val job = jobs.latestFinished(t)!!
        assertThat(ex.skipReason(tenant, scheduledGone, job, null, clock.instant())).describedAs("one judgement, the claim's").isEqualTo("SEAT_GONE")
        val skipped = jobs.inTenantLock(t) { ex.preflightScheduled(tenant, job, clock.instant()) }
        assertThat(skipped).isEqualTo(2)
        assertThat(actions.latestForProposal(t, resolved.id)!!.let { it.outcome to it.reason }).isEqualTo(ActionOutcome.SKIPPED_CHANGED to "FINDING_RESOLVED")
        val adminRow = actions.latestForProposal(t, admin.id)!!
        assertThat(adminRow.outcome to adminRow.reason).isEqualTo(ActionOutcome.SKIPPED_CHANGED to "SEAT_IS_ADMIN")
        assertThat(adminRow.precheck).isNull()
        assertThat(adminRow.write).isNull()
        assertThat(adminRow.identity).isNull()
        assertThat(adminRow.scheduled?.scheduledFor).isEqualTo(tomorrow(t))
        assertThat(proposals.find(t, resolved.id)!!.state).isEqualTo(ProposalState.SKIPPED_CHANGED)
        assertThat(proposals.find(t, admin.id)!!.state).isEqualTo(ProposalState.SKIPPED_CHANGED)
        assertThat(proposals.find(t, valid.id)!!.state).isEqualTo(ProposalState.APPROVED)
        assertThat(proposals.find(t, gone.id)!!.state).isEqualTo(ProposalState.APPROVED)
        assertThat(actions.latestForProposal(t, valid.id)).isNull()
        assertThat(writer.calls).describedAs("not even a read").isEmpty()
        assertThat(actions.countSince(t, start.minus(Duration.ofDays(1)))).describedAs("a skip does not count toward the daily rate").isZero()
    }

    /**
     * Review fix (ruling 644): before the date only a definite change ends a schedule. A seat the newest scan could not judge, or
     * a licence product it could not read, may read fine on the next scan, so the row waits and the claim on the day judges it.
     */
    @Test
    fun `preflight leaves a not-judgeable seat or an unread product for the day, when the claim still judges it`() {
        val t = scanned("preflight-unsure")
        val ex = executor()
        val tenant = tenants.find(t)!!
        val degraded = release(t, "bs-dormant-0@")
        val unread = release(t, "bs-dormant-2@")
        val s = schedule(t, degraded)
        schedule(t, unread)
        val job = jobs.latestFinished(t)!!
        jdbc.sql("update dormancy_verdict set confidence = 'DEGRADED' where tenant_id = ? and scan_job_id = ? and seat_id = ?").params(t, job.id, degraded.subjectId).update()
        jdbc.sql("update agent_proposal set sku_id = 'no-such-sku' where tenant_id = ? and id = ?").params(t, unread.id).update()
        assertThat(ex.skipReason(tenant, proposals.find(t, degraded.id)!!, job, null, clock.instant())).isEqualTo("SEAT_NOT_JUDGED")
        assertThat(ex.skipReason(tenant, proposals.find(t, unread.id)!!, job, null, clock.instant())).isEqualTo("PRODUCT_UNKNOWN")

        assertThat(jobs.inTenantLock(t) { ex.preflightScheduled(tenant, job, clock.instant()) }).isZero()
        listOf(degraded, unread).forEach {
            assertThat(proposals.find(t, it.id)!!.state).isEqualTo(ProposalState.APPROVED)
            assertThat(actions.latestForProposal(t, it.id)).describedAs("no evidence row before the day").isNull()
        }

        // On the day the claim's judgement is unchanged: nothing is written on a seat it cannot judge.
        clock.moveTo(s.dueAt)
        val ran = ex.runPending(t)
        assertThat(ran.map { it.outcome to it.reason }).contains(ActionOutcome.SKIPPED_CHANGED to "SEAT_NOT_JUDGED", ActionOutcome.SKIPPED_CHANGED to "PRODUCT_UNKNOWN")
        assertThat(writer.calls).isEmpty()
    }

    /** Final review item 3 (ruling 655): a lapsed plan on the day says NOT_PAID, the hold the admin can act on, not "run a scan". */
    @Test
    fun `a lapsed plan on the day holds NOT_PAID before the scan's age is looked at`() {
        val t = scanned("unpaid-stale")
        val p = release(t)
        val s = schedule(t, p)
        jobs.backdateStartedAt(jobs.latestFinished(t)!!.id, start.minus(ActionRules.MAX_SCAN_AGE).minusSeconds(60))
        clock.moveTo(s.dueAt)
        assertThat(executor(paid = false).execute(tenants.find(t)!!, p.id)).isNull()
        assertThat(proposals.find(t, p.id)!!.holdReason).describedAs("the payment first: a lapsed plan has no rescans").isEqualTo(HoldReason.NOT_PAID)
        assertThat(executor(paid = true).execute(tenants.find(t)!!, p.id)).isNull()
        assertThat(proposals.find(t, p.id)!!.holdReason).describedAs("paid again: now the scan").isEqualTo(HoldReason.SCAN_STALE)
        assertThat(writer.calls).isEmpty()
    }

    /** Final review item 5 (ruling 656): one entitlement read per sweep, and a row held for payment builds no write-check context. */
    @Test
    fun `a sweep of a lapsed domain reads the entitlement once and builds no context`() {
        val t = scanned("unpaid-sweep")
        val rows = listOf("bs-dormant-0@", "bs-dormant-2@").map { immediate(t, release(t, it)) }
        var reads = 0
        val contexts = spy(proposalContexts)
        val ex = ActionExecutor(
            agentProps, tenants, jobs, proposals, findings, seats, results, addOnRepository, credentials, actions, writerFactory, contexts, clock,
            entitlement = Entitlement { reads++; false },
        )
        assertThat(ex.runPending(t)).isEmpty()
        assertThat(rows.map { proposals.find(t, it.id)!!.holdReason }).containsOnly(HoldReason.NOT_PAID)
        assertThat(reads).describedAs("once per sweep, not once per row").isEqualTo(1)
        verify(contexts, never()).forWriteCheck(any(), any(), any(), any())
        assertThat(ex.runPending(t)).isEmpty()
        assertThat(reads).describedAs("the next sweep reads it again").isEqualTo(2)
    }

    /**
     * Final review item 7 (ruling 658): the preflight runs inside the scan hook's reconcile transaction, so a row whose judgement
     * throws (here a real SQL error, which aborts a Postgres transaction) costs only that row: the others are judged, and the
     * transaction's later writes (the hook's marker) still commit.
     */
    @Test
    fun `a preflight row that throws is rolled back to its savepoint, and the other rows and the transaction's later writes commit`() {
        val t = scanned("preflight-throws")
        val tenant = tenants.find(t)!!
        val broken = release(t, "bs-dormant-0@")
        val resolved = release(t, "bs-dormant-2@")
        schedule(t, broken, tomorrow(t))
        schedule(t, resolved, tomorrow(t).plusDays(1))
        findings.byIds(t, resolved.findingIds).forEach { f ->
            jdbc.sql("update agent_finding set resolved_at = now() where tenant_id = ? and id = ?").params(t, f.id).update()
        }
        val failing = object : SeatRepository(jdbc, jdbcTemplate) {
            override fun find(tenantId: UUID, seatId: UUID): SeatRecord? {
                if (seatId == broken.subjectId) jdbc.sql("select 1 / 0").query(Int::class.java).single()
                return super.find(tenantId, seatId)
            }
        }
        val ex = ActionExecutor(
            agentProps, tenants, jobs, proposals, findings, failing, results, addOnRepository, credentials, actions, writerFactory, proposalContexts, clock,
            entitlement = entitlement, txManager = txManager,
        )
        val job = jobs.latestFinished(t)!!
        val skipped = jobs.inTenantLock(t) {
            val n = ex.preflightScheduled(tenant, job, clock.instant())
            jobs.markAgentReconciled(t, job.id)
            n
        }
        assertThat(skipped).isEqualTo(1)
        assertThat(proposals.find(t, broken.id)!!.state).describedAs("left for the next scan or the day").isEqualTo(ProposalState.APPROVED)
        assertThat(actions.latestForProposal(t, broken.id)).isNull()
        assertThat(proposals.find(t, resolved.id)!!.state).isEqualTo(ProposalState.SKIPPED_CHANGED)
        assertThat(jobs.latestFinished(t)!!.agentReconciledAt).describedAs("the reconcile's marker committed").isNotNull()
    }
}
