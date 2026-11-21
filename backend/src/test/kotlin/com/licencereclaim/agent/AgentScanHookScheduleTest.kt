package com.licencereclaim.agent

import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.ActionRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.ProposalRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** A scan between the approval and the date (scheduled actions spec §3.3, ruling 611; spec §10.1's fourth bullet). */
class AgentScanHookScheduleTest : ActionsTestBase() {
    @Autowired lateinit var proposals: ProposalRepository
    @Autowired lateinit var actions: ActionRepository
    @Autowired lateinit var credentials: CredentialRepository

    private val now: Instant = Instant.now()

    private fun scanned(tag: String): UUID {
        seedPrices()
        val tenant = tenants.create("C-sched-hook-$tag", "sched-hook-$tag.test")
        credentials.save(tenant.id, "admin@sched-hook-$tag.test", "refresh-$tag", OAuthScopes.SENSITIVE)
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        return tenant.id
    }

    private fun scheduled(t: UUID, prefix: String, days: Long = 20): Proposal {
        val seat = seatIdByEmailPrefix(t, prefix)
        val p = proposals.open(t, now, FixtureDomain.TODAY).first { it.subjectId == seat && it.kind == ProposalKind.RELEASE_LICENCE }
        val tenant = tenants.find(t)!!
        val s = ScheduleRules.schedule(ScheduleRules.today(tenant, now).plusDays(days), tenant, now)
        assertThat(proposals.approveScheduled(t, p.id, "admin@x.test", DecisionChannel.APP, now, s, ScheduleRules.expiresAt(s))).isTrue()
        return proposals.find(t, p.id)!!
    }

    private fun immediate(t: UUID, prefix: String): Proposal {
        val seat = seatIdByEmailPrefix(t, prefix)
        val p = proposals.open(t, now, FixtureDomain.TODAY).first { it.subjectId == seat && it.kind == ProposalKind.RELEASE_LICENCE }
        assertThat(proposals.decide(t, p.id, ProposalState.APPROVED, "admin@x.test", DecisionChannel.APP, null, null, now)).isTrue()
        return p
    }

    @Test
    fun `a scheduled row survives skipWhoseFindingResolved and is ended by the preflight instead, with an evidence row and no Google call`() {
        val t = scanned("resolved")
        val s = scheduled(t, "bs-dormant-0@")
        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.clientWithout("bs-dormant-0"), FixtureDomain.TODAY)
        val ended = proposals.find(t, s.id)!!
        assertThat(ended.state).isEqualTo(ProposalState.SKIPPED_CHANGED)
        val row = actions.latestForProposal(t, s.id)
        assertThat(row).describedAs("ended through the executor, so it has an evidence row (ruling 611)").isNotNull()
        assertThat(row!!.outcome to row.reason).isEqualTo(ActionOutcome.SKIPPED_CHANGED to "FINDING_RESOLVED")
        assertThat(row.scheduled?.scheduledFor).isEqualTo(s.schedule!!.scheduledFor)
        assertThat(row.approvedBy).isEqualTo("admin@x.test")
        assertThat(listOf(row.identity, row.precheck, row.write)).containsOnlyNulls()
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `parity - an immediate approval whose finding resolved is still skipped by the scan, with no evidence row`() {
        val t = scanned("parity")
        // Stored, not yet run: the decision service would have woken the runner; this test wants it waiting when the scan lands.
        val p = immediate(t, "bs-dormant-0@")
        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.clientWithout("bs-dormant-0"), FixtureDomain.TODAY)
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.SKIPPED_CHANGED)
        assertThat(actions.latestForProposal(t, p.id)).describedAs("skipWhoseFindingResolved, as before").isNull()
    }

    @Test
    fun `a scan that shows the seat is now an admin ends its schedule, and a scan with nothing new leaves one alone`() {
        val t = scanned("admin")
        val admin = scheduled(t, "bs-dormant-0@")
        val kept = scheduled(t, "bs-dormant-2@")
        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.clientWith(admins = setOf("bs-dormant-0")), FixtureDomain.TODAY)
        assertThat(actions.latestForProposal(t, admin.id)!!.reason).isEqualTo("SEAT_IS_ADMIN")
        assertThat(proposals.find(t, admin.id)!!.state).isEqualTo(ProposalState.SKIPPED_CHANGED)
        val still = proposals.find(t, kept.id)!!
        assertThat(still.state).isEqualTo(ProposalState.APPROVED)
        assertThat(still.schedule).isEqualTo(kept.schedule)
        assertThat(still.holdReason).isNull()
        assertThat(actions.latestForProposal(t, kept.id)).isNull()
        assertThat(writer.calls).describedAs("the scan's run finds nothing due").isEmpty()
        assertThat(LocalDate.now()).isBefore(kept.schedule!!.scheduledFor)
    }
}
