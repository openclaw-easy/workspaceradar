package com.licencereclaim.agent

import com.licencereclaim.billing.Entitlement
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.ActionRepository
import com.licencereclaim.persistence.AgentPreferenceRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.task.SyncTaskExecutor
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

/** Approving with a date, approve-all with a date, changing the date and Run now (scheduled actions spec §1.3, §4.1, §6; spec §10.1). */
class ProposalDecisionServiceTest : ActionsTestBase() {
    @Autowired lateinit var props: AgentProperties
    @Autowired lateinit var proposals: ProposalRepository
    @Autowired lateinit var findings: FindingRepository
    @Autowired lateinit var prefs: AgentPreferenceRepository
    @Autowired lateinit var contexts: ProposalContexts
    @Autowired lateinit var actions: ActionRepository
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var runner: ActionRunner

    private val now: Instant = Instant.now().truncatedTo(ChronoUnit.MICROS)
    private val admin = "admin@agent.test"

    /** Counts the hand-offs to the action thread, and runs nothing. */
    private inner class CountingRunner : ActionRunner(props, executor, proposals, actions, jobs, SyncTaskExecutor()) {
        var woken = 0
        override fun runSoon(tenantId: UUID) { woken++ }
    }

    private fun service(entitlement: Entitlement = Entitlement.EVERYONE, run: ActionRunner = CountingRunner(), clock: Clock = Clock.fixed(now, ZoneOffset.UTC)) =
        ProposalDecisionService(
            props, jobs, proposals, findings, prefs, seats, results, contexts, entitlement, run, actions, executor, credentials, clock, tenants = tenants,
        )

    private fun scanned(tag: String, plan: PlanType = PlanType.FLEXIBLE, renewal: LocalDate? = null): UUID {
        seedPrices(alsoFlexible = true)
        val tenant = tenants.create("C-pds-$tag", "pds-$tag.test")
        tenants.updatePlan(tenant.id, plan, renewal)
        credentials.save(tenant.id, admin, "refresh-$tag", listOf("scope"))
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        return tenant.id
    }

    private fun release(t: UUID, prefix: String = "bs-dormant-0@"): Proposal {
        val seat = seatIdByEmailPrefix(t, prefix)
        return proposals.open(t, now, today(t)).first { it.subjectId == seat && it.kind == ProposalKind.RELEASE_LICENCE }
    }

    private fun today(t: UUID) = ScheduleRules.today(tenants.find(t)!!, now)
    private fun tenant(t: UUID) = tenants.find(t)!!

    /** [n] more scheduled approvals on [date], straight through the repository, on synthetic SKUs of one seat. */
    private fun fill(t: UUID, date: LocalDate, n: Int) {
        val seat = seatIdByEmailPrefix(t, "bs-dormant-2@")
        val s = ScheduleRules.schedule(date, tenant(t), now)
        repeat(n) {
            val c = ProposalCandidate(
                ProposalKind.RELEASE_LICENCE, SubjectType.SEAT, seat, "fill-$date-$it-${UUID.randomUUID()}", emptyList(), 100, Currency.EUR,
                PriceProvenance.LIST_PRICE_ESTIMATE, Realisable.NOW, "x",
            )
            val id = proposals.insertAll(t, listOf(c), now, now.plus(Duration.ofDays(14))).single()
            assertThat(proposals.approveScheduled(t, id, admin, DecisionChannel.APP, now, s, ScheduleRules.expiresAt(s))).isTrue()
        }
    }

    /** Review fix (ruling 643): a declared annual renewal past or tomorrow refuses every date; Run now still works. */
    @Test
    fun `an annual renewal date that has passed or is tomorrow refuses a date, for one, for a list and for a change, and Run now still runs`() {
        val t = scanned("renewal-passed")
        val svc = service()
        val p = release(t)
        val q = release(t, "bs-dormant-2@")
        val date = today(t).plusDays(5)
        assertThat(svc.approve(tenant(t), p.id, admin, scheduledFor = date)).isInstanceOf(ApproveOutcome.Approved::class.java)
        for (renewal in listOf(today(t).plusDays(1), today(t), today(t).minusDays(10))) {
            tenants.updatePlan(t, PlanType.ANNUAL_COMMITMENT, renewal)
            assertThat(svc.approve(tenant(t), q.id, admin, scheduledFor = date)).describedAs("$renewal").isEqualTo(ApproveOutcome.Refused(ProposalDecisionService.RENEWAL_DATE_PASSED))
            assertThat(svc.approveAll(tenant(t), listOf(q.id), admin, scheduledFor = date)!!.callRefused).isEqualTo(ProposalDecisionService.RENEWAL_DATE_PASSED)
            assertThat(svc.reschedule(tenant(t), p.id, date, admin)).isEqualTo(ApproveOutcome.Refused(ProposalDecisionService.RENEWAL_DATE_PASSED))
        }
        assertThat(proposals.find(t, q.id)!!.state).isEqualTo(ProposalState.PROPOSED)
        assertThat(svc.reschedule(tenant(t), p.id, null, admin)).describedAs("Run now needs no window").isInstanceOf(ApproveOutcome.Approved::class.java)
        assertThat(proposals.find(t, p.id)!!.schedule).isNull()
    }

    /** Review fix (ruling 645): the gates answer for themselves before the window, in approve-all as in approve. */
    @Test
    fun `a replaced admin is told to sign in again, not that the date is out of range`() {
        val t = scanned("gates-first")
        val svc = service()
        val p = release(t)
        val all = svc.approveAll(tenant(t), listOf(p.id), "someone-else@pds.test", scheduledFor = today(t))!!
        assertThat(all.callRefused).isNull()
        assertThat(all.refused).containsExactly(p.id to ProposalDecisionService.SIGN_IN_AGAIN)
        assertThat(svc.approve(tenant(t), p.id, "someone-else@pds.test", scheduledFor = today(t))).isEqualTo(ApproveOutcome.Refused(ProposalDecisionService.SIGN_IN_AGAIN))
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.PROPOSED)
    }

    @Test
    fun `an approval with a date stores the schedule, reaches nobody, and does not wake the runner`() {
        val t = scanned("store")
        val run = CountingRunner()
        val p = release(t)
        val date = today(t).plusDays(10)
        val outcome = service(run = run).approve(tenant(t), p.id, admin, scheduledFor = date)
        assertThat(outcome).isEqualTo(ApproveOutcome.Approved(p.id, needsGrant = false))
        val stored = proposals.find(t, p.id)!!
        assertThat(stored.state).isEqualTo(ProposalState.APPROVED)
        assertThat(stored.schedule).isEqualTo(ScheduleRules.schedule(date, tenant(t), now))
        assertThat(stored.expiresAt).isEqualTo(ScheduleRules.expiresAt(stored.schedule!!))
        assertThat(stored.decidedAt).isEqualTo(now)
        assertThat(stored.decidedBy).isEqualTo(admin)
        assertThat(run.woken).describedAs("nothing to run before its date").isZero()
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `parity - an approval without a date is stored as before and wakes the runner once`() {
        val t = scanned("parity")
        val run = CountingRunner()
        val p = release(t)
        assertThat(service(run = run).approve(tenant(t), p.id, admin)).isEqualTo(ApproveOutcome.Approved(p.id, needsGrant = false))
        val stored = proposals.find(t, p.id)!!
        assertThat(stored.state).isEqualTo(ProposalState.APPROVED)
        assertThat(stored.schedule).isNull()
        assertThat(stored.expiresAt).describedAs("an immediate approval keeps the proposal's expiry").isEqualTo(p.expiresAt)
        assertThat(run.woken).isEqualTo(1)
        val all = service(run = run).approveAll(tenant(t), listOf(release(t, "bs-dormant-2@").id), admin)!!
        assertThat(all.approved).hasSize(1)
        assertThat(all.callRefused).isNull()
        assertThat(proposals.find(t, all.approved.single())!!.schedule).isNull()
        assertThat(run.woken).isEqualTo(2)
    }

    @Test
    fun `a date outside the window is refused and nothing is approved`() {
        val t = scanned("range")
        val p = release(t)
        val svc = service()
        listOf(today(t), today(t).minusDays(1), today(t).plusDays(91), today(t).plusDays(400)).forEach { date ->
            assertThat(svc.approve(tenant(t), p.id, admin, scheduledFor = date)).describedAs("$date").isEqualTo(ApproveOutcome.Refused(ProposalDecisionService.DATE_OUT_OF_RANGE))
        }
        assertThat(svc.approve(tenant(t), p.id, admin, scheduledFor = today(t).plusDays(90))).isInstanceOf(ApproveOutcome.Approved::class.java)

        val renewal = today(t).plusDays(30)
        val u = scanned("range-annual", PlanType.ANNUAL_COMMITMENT, renewal)
        val q = release(u)
        assertThat(svc.approve(tenant(u), q.id, admin, scheduledFor = renewal)).describedAs("on the renewal date")
            .isEqualTo(ApproveOutcome.Refused(ProposalDecisionService.DATE_OUT_OF_RANGE))
        assertThat(proposals.find(u, q.id)!!.state).isEqualTo(ProposalState.PROPOSED)
        assertThat(svc.approve(tenant(u), q.id, admin, scheduledFor = renewal.minusDays(1))).isInstanceOf(ApproveOutcome.Approved::class.java)
        assertThat(proposals.find(u, q.id)!!.schedule!!.runBy).describedAs("cut at the renewal (ruling 606)")
            .isEqualTo(renewal.atStartOfDay(tenant(u).timeZone).toInstant())

        val all = svc.approveAll(tenant(t), listOf(release(t, "bs-dormant-2@").id), admin, scheduledFor = today(t))!!
        assertThat(all.callRefused).isEqualTo(ProposalDecisionService.DATE_OUT_OF_RANGE)
        assertThat(all.approved).isEmpty()
        assertThat(release(t, "bs-dormant-2@").state).isEqualTo(ProposalState.PROPOSED)
    }

    @Test
    fun `the 51st on one date and the 201st waiting are refused as full`() {
        val t = scanned("full")
        val date = today(t).plusDays(5)
        fill(t, date, ScheduleRules.MAX_PER_DATE)
        val p = release(t)
        val svc = service()
        assertThat(svc.approve(tenant(t), p.id, admin, scheduledFor = date)).isEqualTo(ApproveOutcome.Refused(ProposalDecisionService.SCHEDULE_FULL))
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.PROPOSED)
        assertThat(svc.approve(tenant(t), p.id, admin)).describedAs("Now is not capped by the schedule").isInstanceOf(ApproveOutcome.Approved::class.java)

        (6L..8L).forEach { fill(t, today(t).plusDays(it), ScheduleRules.MAX_PER_DATE) }
        assertThat(proposals.countScheduled(t, null)).isEqualTo(ScheduleRules.MAX_WAITING)
        val q = release(t, "bs-dormant-2@")
        assertThat(svc.approve(tenant(t), q.id, admin, scheduledFor = today(t).plusDays(20))).isEqualTo(ApproveOutcome.Refused(ProposalDecisionService.SCHEDULE_FULL))
        val all = svc.approveAll(tenant(t), listOf(q.id), admin, scheduledFor = today(t).plusDays(20))!!
        assertThat(all.refused).containsExactly(q.id to ProposalDecisionService.SCHEDULE_FULL)
    }

    @Test
    fun `approve-all with a date approves in list order up to the date's cap, and refuses what cannot be scheduled`() {
        val t = scanned("all")
        val date = today(t).plusDays(3)
        fill(t, date, ScheduleRules.MAX_PER_DATE - 1)
        val first = release(t, "bs-dormant-2@")
        val second = release(t, "bs-dormant-0@")
        val review = proposals.open(t, now, today(t)).first { it.kind == ProposalKind.REVIEW }
        val run = CountingRunner()
        val all = service(run = run).approveAll(tenant(t), listOf(review.id, first.id, second.id), admin, scheduledFor = date)!!
        assertThat(all.approved).containsExactly(first.id)
        assertThat(all.refused).containsExactly(
            review.id to ProposalDecisionService.NOT_SCHEDULABLE, second.id to ProposalDecisionService.SCHEDULE_FULL,
        )
        assertThat(proposals.find(t, first.id)!!.schedule!!.scheduledFor).isEqualTo(date)
        assertThat(run.woken).isZero()

        val more = scanned("all-order")
        val a = release(more, "bs-dormant-2@")
        val b = release(more, "bs-dormant-0@")
        val ok = service().approveAll(tenant(more), listOf(a.id, b.id), admin, scheduledFor = date)!!
        assertThat(ok.approved).containsExactly(a.id, b.id)
        val due = ScheduleRules.schedule(date, tenant(more), now).dueAt
        assertThat(proposals.pendingApprovals(more, due).map { it.id }).describedAs("run on the day as listed (ruling 10)").containsExactly(a.id, b.id)
        assertThat(proposals.find(more, b.id)!!.decidedAt).isEqualTo(now.plus(1, ChronoUnit.MICROS))
    }

    @Test
    fun `an undo and a review cannot be scheduled`() {
        val t = scanned("kinds")
        val svc = service(run = runner)
        val p = release(t)
        assertThat(svc.approve(tenant(t), p.id, admin)).isInstanceOf(ApproveOutcome.Approved::class.java)
        val done = actions.latestForProposal(t, p.id)!!
        assertThat(done.outcome).isEqualTo(ActionOutcome.DONE)
        val undo = (service().undo(tenant(t), done.id, admin) as ApproveOutcome.Approved).proposalId
        val date = today(t).plusDays(2)
        assertThat(service().approve(tenant(t), undo, admin, scheduledFor = date)).isEqualTo(ApproveOutcome.Refused(ProposalDecisionService.NOT_SCHEDULABLE))
        assertThat(service().reschedule(tenant(t), undo, date, admin)).isEqualTo(ApproveOutcome.Refused(ProposalDecisionService.NOT_SCHEDULABLE))
        val review = proposals.open(t, now, today(t)).first { it.kind == ProposalKind.REVIEW }
        assertThat(service().approve(tenant(t), review.id, admin, scheduledFor = date)).isEqualTo(ApproveOutcome.Refused(ProposalDecisionService.NOT_SCHEDULABLE))
        assertThat(service().approve(tenant(t), review.id, admin)).describedAs("parity").isEqualTo(ApproveOutcome.Refused(ProposalDecisionService.NOT_APPROVABLE))
    }

    @Test
    fun `a free domain cannot schedule or change a date, and withdrawing stays free`() {
        val t = scanned("free")
        val p = release(t)
        val date = today(t).plusDays(4)
        val free = service(entitlement = { false })
        assertThat(free.approve(tenant(t), p.id, admin, scheduledFor = date)).isEqualTo(ApproveOutcome.PaidFeature)
        assertThat(free.approveAll(tenant(t), listOf(p.id), admin, scheduledFor = date)).isNull()
        assertThat(service().approve(tenant(t), p.id, admin, scheduledFor = date)).isInstanceOf(ApproveOutcome.Approved::class.java)
        assertThat(free.reschedule(tenant(t), p.id, date.plusDays(1), admin)).isEqualTo(ApproveOutcome.PaidFeature)
        assertThat(free.reschedule(tenant(t), p.id, null, admin)).describedAs("Run now is a decision too").isEqualTo(ApproveOutcome.PaidFeature)
        assertThat(free.decide(tenant(t), p.id, ProposalDecision.DECLINE, null, 0, false, admin)).isEqualTo(ProposalOutcome.Done)
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.DECLINED)
    }

    @Test
    fun `changing the date re-snapshots the schedule under the plan now and clears the holds, keeping the first approval`() {
        val t = scanned("move")
        val p = release(t)
        val svc = service()
        val first = today(t).plusDays(6)
        assertThat(svc.approve(tenant(t), p.id, admin, scheduledFor = first)).isInstanceOf(ApproveOutcome.Approved::class.java)
        val renewal = today(t).plusDays(40)
        tenants.updatePlan(t, PlanType.ANNUAL_COMMITMENT, renewal)
        assertThat(proposals.holdPlanChanged(t, PlanType.ANNUAL_COMMITMENT, renewal)).isEqualTo(1)

        val later = Clock.fixed(now.plusSeconds(90), ZoneOffset.UTC)
        val run = CountingRunner()
        assertThat(service(run = run, clock = later).reschedule(tenant(t), p.id, first, admin)).describedAs("confirming its own date")
            .isEqualTo(ApproveOutcome.Approved(p.id, needsGrant = false))
        val moved = proposals.find(t, p.id)!!
        assertThat(moved.holdReason).isNull()
        assertThat(moved.schedule).isEqualTo(ScheduleRules.schedule(first, tenant(t), now.plusSeconds(90)))
        assertThat(moved.schedule!!.plan).isEqualTo(PlanType.ANNUAL_COMMITMENT)
        assertThat(moved.schedule!!.renewal).isEqualTo(renewal)
        assertThat(moved.decidedAt).describedAs("the first approval's (ruling 613)").isEqualTo(now)
        assertThat(run.woken).isZero()

        assertThat(svc.reschedule(tenant(t), p.id, renewal, admin)).describedAs("on the renewal now").isEqualTo(ApproveOutcome.Refused(ProposalDecisionService.DATE_OUT_OF_RANGE))
        assertThat(proposals.find(t, p.id)!!.schedule!!.scheduledFor).isEqualTo(first)
    }

    @Test
    fun `a full date refuses a move to it, but not the row confirming the date it already has`() {
        val t = scanned("move-full")
        val date = today(t).plusDays(9)
        fill(t, date, ScheduleRules.MAX_PER_DATE - 1)
        val p = release(t)
        val svc = service()
        assertThat(svc.approve(tenant(t), p.id, admin, scheduledFor = date)).isInstanceOf(ApproveOutcome.Approved::class.java)
        assertThat(svc.reschedule(tenant(t), p.id, date, admin)).isInstanceOf(ApproveOutcome.Approved::class.java)
        val q = release(t, "bs-dormant-2@")
        assertThat(svc.approve(tenant(t), q.id, admin, scheduledFor = date.plusDays(1))).isInstanceOf(ApproveOutcome.Approved::class.java)
        assertThat(svc.reschedule(tenant(t), q.id, date, admin)).isEqualTo(ApproveOutcome.Refused(ProposalDecisionService.SCHEDULE_FULL))
    }

    @Test
    fun `Run now clears the schedule and runs it at once, and the evidence carries no schedule`() {
        val t = scanned("runnow")
        val p = release(t)
        assertThat(service().approve(tenant(t), p.id, admin, scheduledFor = today(t).plusDays(12))).isInstanceOf(ApproveOutcome.Approved::class.java)
        proposals.setHold(t, p.id, HoldReason.SCHEDULE_MISSED)
        assertThat(service(run = runner).reschedule(tenant(t), p.id, null, admin)).isEqualTo(ApproveOutcome.Approved(p.id, needsGrant = false))
        val ran = proposals.find(t, p.id)!!
        assertThat(ran.state).isEqualTo(ProposalState.EXECUTED)
        assertThat(ran.schedule).isNull()
        assertThat(writer.writes).hasSize(1)
        assertThat(actions.latestForProposal(t, p.id)!!.scheduled).describedAs("ruling 617").isNull()
    }

    @Test
    fun `only a waiting scheduled approval is moved - not an immediate one, a running one, a replaced admin's, or a closed one`() {
        val t = scanned("refusals")
        val svc = service()
        val immediate = release(t, "bs-dormant-2@")
        assertThat(svc.approve(tenant(t), immediate.id, admin)).isInstanceOf(ApproveOutcome.Approved::class.java)
        assertThat(svc.reschedule(tenant(t), immediate.id, today(t).plusDays(3), admin)).describedAs("ruling 618")
            .isEqualTo(ApproveOutcome.Refused(ProposalDecisionService.NOT_SCHEDULED))

        val p = release(t)
        val date = today(t).plusDays(3)
        assertThat(svc.approve(tenant(t), p.id, "someone@else.test", scheduledFor = date)).isEqualTo(ApproveOutcome.Refused(ProposalDecisionService.SIGN_IN_AGAIN))
        assertThat(svc.approve(tenant(t), p.id, admin, scheduledFor = date)).isInstanceOf(ApproveOutcome.Approved::class.java)
        assertThat(svc.reschedule(tenant(t), p.id, date.plusDays(1), "someone@else.test")).isEqualTo(ApproveOutcome.Refused(ProposalDecisionService.SIGN_IN_AGAIN))
        assertThat(svc.approve(tenant(t), p.id, admin, scheduledFor = date)).isEqualTo(ApproveOutcome.Refused(ProposalDecisionService.ALREADY_DECIDED))

        val claimed = actions.claim(t, proposals.find(t, p.id)!!, "Google-Apps", admin, now, now)
        assertThat(claimed).isNotNull()
        assertThat(svc.reschedule(tenant(t), p.id, null, admin)).describedAs("a RUNNING claim").isEqualTo(ApproveOutcome.Refused(ProposalDecisionService.ALREADY_DECIDED))
        assertThat(proposals.find(t, p.id)!!.schedule!!.scheduledFor).isEqualTo(date)
        actions.finish(t, claimed!!, null, null, ActionOutcome.DONE, null, now)
        proposals.finishExecution(t, p.id, ProposalState.EXECUTED, now)
        assertThat(svc.reschedule(tenant(t), p.id, date, admin)).isEqualTo(ApproveOutcome.Refused(ProposalDecisionService.ALREADY_DECIDED))
        assertThat(svc.reschedule(tenant(t), UUID.randomUUID(), date, admin)).isEqualTo(ApproveOutcome.NotFound)
    }
}
