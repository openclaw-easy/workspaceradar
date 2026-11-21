package com.licencereclaim.agent

import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.write.FakeGoogleWorkspaceWriter.Scripted
import com.licencereclaim.google.write.user
import com.licencereclaim.persistence.ActionRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit

class ActionExecutorTest : ActionsTestBase() {
    @Autowired lateinit var proposals: ProposalRepository
    @Autowired lateinit var actions: ActionRepository
    @Autowired lateinit var findings: FindingRepository
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var runner: ActionRunner
    @Autowired lateinit var decisions: ProposalDecisionService
    @Autowired lateinit var agentProps: AgentProperties
    @Autowired lateinit var writerFactory: com.licencereclaim.google.write.GoogleWriterFactory
    @Autowired lateinit var proposalContexts: ProposalContexts
    @Autowired lateinit var addOnRepository: com.licencereclaim.persistence.AddOnRepository
    @Autowired lateinit var entitlement: com.licencereclaim.billing.Entitlement

    private fun scanned(tag: String, scopes: List<String> = OAuthScopes.SENSITIVE): Pair<UUID, UUID> {
        seedPrices()
        val tenant = tenants.create("C-exec-$tag", "exec-$tag.test")
        credentials.save(tenant.id, "admin@exec-$tag.test", "refresh-$tag", scopes)
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        return tenant.id to job.id
    }

    private fun approve(tenantId: UUID, p: Proposal): Proposal {
        assertThat(proposals.decide(tenantId, p.id, ProposalState.APPROVED, "admin@x.test", DecisionChannel.APP, null, null, Instant.now())).isTrue()
        return proposals.find(tenantId, p.id)!!
    }

    private fun openRelease(tenantId: UUID, prefix: String = "bs-dormant-0@"): Proposal {
        val seat = seatIdByEmailPrefix(tenantId, prefix)
        return proposals.open(tenantId, Instant.now(), FixtureDomain.TODAY).first { it.subjectId == seat && it.kind == ProposalKind.RELEASE_LICENCE }
    }

    private fun openSuspend(tenantId: UUID, prefix: String = "bs-dormant-1@"): Proposal {
        val seat = seatIdByEmailPrefix(tenantId, prefix)
        return proposals.open(tenantId, Instant.now(), FixtureDomain.TODAY).first { it.subjectId == seat && it.kind == ProposalKind.SUSPEND_USER }
    }

    @Test
    fun `an approved release is read, then deleted, and the evidence names the approval and Google's answer`() {
        val (t, job) = scanned("ok")
        val p = approve(t, openRelease(t))
        val email = emailOf(t, p.subjectId!!)
        val record = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(record.outcome).isEqualTo(ActionOutcome.DONE)
        assertThat(writer.calls.map { it.verb to it.endpoint }).containsExactly(
            "GET" to "directory.users.get", "GET" to "licensing.licenseAssignments.get", "DELETE" to "licensing.licenseAssignments.delete",
        )
        assertThat(writer.calls[0].requestJson).contains("\"userId\":\"${googleIdOf(t, p.subjectId!!)}\"")
        assertThat(writer.calls[2].requestJson).contains("\"userId\":\"$email\"").contains("\"skuId\":\"${p.skuId}\"")
        assertThat(record.productId).isEqualTo(results.licenceProductId(t, job, p.subjectId, p.skuId!!))
        assertThat(record.approvedBy).isEqualTo("admin@x.test")
        assertThat(record.approvedAt).isEqualTo(p.decidedAt)
        assertThat(record.write?.status).isEqualTo(200)
        assertThat(record.identity?.endpoint).describedAs("both reads are on the row").isEqualTo("directory.users.get")
        assertThat(record.identity?.responseJson).contains(email)
        assertThat(record.precheck?.endpoint).isEqualTo("licensing.licenseAssignments.get")
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.EXECUTED)
        assertThat(findings.byIds(t, p.findingIds).all { it.open }).describedAs("an action never touches a finding; the next scan does").isTrue()
    }

    @Test
    fun `a claim reaped while its call was still live keeps CLAIM_TIMED_OUT, and the proposal is not moved by the late answer`() {
        val (t, _) = scanned("reaped")
        val p = approve(t, openRelease(t))
        // The sweep runs while the DELETE is in flight, as if the call had outlived the claim timeout.
        writer.onCall = { call -> if (call.verb == "DELETE") runner.reap(Instant.now().plus(ActionRules.CLAIM_TIMEOUT).plusSeconds(1)) }
        val record = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(writer.writes).describedAs("Google was called once and answered 200").hasSize(1)
        assertThat(record.outcome).isEqualTo(ActionOutcome.UNKNOWN_OUTCOME)
        assertThat(record.reason).isEqualTo("CLAIM_TIMED_OUT")
        assertThat(record.write).describedAs("the reaped row is never overwritten").isNull()
        val after = proposals.find(t, p.id)!!
        assertThat(after.state).describedAs("the late answer does not flip the proposal").isEqualTo(ProposalState.APPROVED)
        assertThat(after.holdReason).isEqualTo(HoldReason.UNKNOWN_OUTCOME)
    }

    @Test
    fun `a reaper that died after marking the row still leaves the proposal held, never APPROVED without a hold`() {
        val (t, _) = scanned("halfreaped")
        val p = approve(t, openRelease(t))
        // Only the row was marked (as a reaper from before the reap held its proposal in the same statement left it): never held.
        writer.onCall = { call -> if (call.verb == "DELETE") markReapedWithoutHold(t, p.id) }
        val record = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(record.reason).isEqualTo("CLAIM_TIMED_OUT")
        val after = proposals.find(t, p.id)!!
        assertThat(after.state).isEqualTo(ProposalState.APPROVED)
        assertThat(after.holdReason).isEqualTo(HoldReason.UNKNOWN_OUTCOME)
    }

    /** What a reap that died before holding the proposal leaves: the RUNNING row timed out, the proposal APPROVED and unheld. */
    private fun markReapedWithoutHold(tenantId: UUID, proposalId: UUID) {
        jdbc.sql("update action_evidence set outcome = 'UNKNOWN_OUTCOME', reason = 'CLAIM_TIMED_OUT', finished_at = now() where tenant_id = ? and proposal_id = ? and outcome = 'RUNNING'")
            .params(tenantId, proposalId).update()
    }

    @Test
    fun `a proposal with an UNKNOWN_OUTCOME row and no hold is not claimed again and is re-held`() {
        val (t, _) = scanned("unheld")
        val p = approve(t, openRelease(t))
        val claimed = actions.claim(t, p, "Google-Apps", "admin@x.test", p.decidedAt, Instant.now())!!
        markReapedWithoutHold(t, p.id)
        val unheld = proposals.find(t, p.id)!!
        assertThat(unheld.state).isEqualTo(ProposalState.APPROVED)
        assertThat(unheld.holdReason).describedAs("the half-done reap").isNull()
        assertThat(proposals.pendingApprovals(t, Instant.now()).map { it.id }).contains(p.id)

        assertThat(executor.execute(tenants.find(t)!!, p.id)).describedAs("nothing claimed").isNull()
        runner.runDue()
        assertThat(executor.runPending(t)).isEmpty()
        assertThat(writer.calls).describedAs("a write that may have left is never sent again").isEmpty()
        assertThat(jdbc.sql("select id from action_evidence where tenant_id = ? and proposal_id = ?").params(t, p.id).query(UUID::class.java).list())
            .describedAs("no second RUNNING or DONE row").containsExactly(claimed)
        val held = proposals.find(t, p.id)!!
        assertThat(held.state).isEqualTo(ProposalState.APPROVED)
        assertThat(held.holdReason).isEqualTo(HoldReason.UNKNOWN_OUTCOME)
        assertThat(proposals.pendingApprovals(t, Instant.now()).map { it.id }).doesNotContain(p.id)
    }

    /** An unknown outcome (a 502 on the write) for each of [ps], in order. */
    private fun unknownReleases(t: UUID, vararg ps: Proposal) {
        writer.answer("DELETE", "licensing.licenseAssignments.delete", *Array(ps.size) { Scripted(502, "{}") })
        ps.forEach { assertThat(executor.execute(tenants.find(t)!!, it.id)!!.outcome).isEqualTo(ActionOutcome.UNKNOWN_OUTCOME) }
    }

    private fun rescan(t: UUID, client: com.licencereclaim.google.FakeGoogleWorkspaceClient) =
        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)

    @Test
    fun `an unknown release on a user who stays in the directory, dormant and unsuspended, settles from the licence, not the finding`() {
        val (t, _) = scanned("stays")
        val landed = approve(t, openRelease(t, "bs-dormant-0@"))
        val notLanded = approve(t, openRelease(t, "bs-dormant-2@"))
        unknownReleases(t, landed, notLanded)
        // Only bs-dormant-0's licence is gone; both users are still there, dormant and not suspended.
        rescan(t, FixtureDomain.clientWithLicences(withoutLicence = setOf("bs-dormant-0" to FixtureDomain.SKU_STANDARD)))
        assertThat(findings.byIds(t, landed.findingIds).map { it.open }).describedAs("the per-user finding stays open under its id").containsExactly(true)
        assertThat(proposals.find(t, landed.id)!!.state).describedAs("the licence is gone from the scan: the release landed").isEqualTo(ProposalState.EXECUTED)
        assertThat(proposals.find(t, landed.id)!!.holdReason).isNull()
        assertThat(proposals.find(t, notLanded.id)!!.state).describedAs("the licence is still assigned: it did not land").isEqualTo(ProposalState.FAILED)
        assertSettledRow(t, landed.id, ActionOutcome.DONE, "SETTLED_BY_SCAN")
        assertSettledRow(t, notLanded.id, ActionOutcome.FAILED, "UNKNOWN_OUTCOME_UNSETTLED")
    }

    /**
     * "Finished before the scan started" compares `finished_at` with `scan_job.started_at`, which is Postgres's `now()`. Taken from the
     * JVM's clock it failed 6 runs in 240 under load: the database a few milliseconds behind, the write read as finishing after the
     * scan that followed it, and the approval stayed held. Here the JVM's clock is an hour out, which must make no difference.
     */
    @Test
    fun `a write's end and a scan's start are read from one clock, however far out the JVM's is`() {
        val (t, _) = scanned("clock")
        val p = approve(t, openRelease(t))
        val skewed = ActionExecutor(
            agentProps, tenants, jobs, proposals, findings, seats, results, addOnRepository, credentials, actions, writerFactory, proposalContexts,
            Clock.offset(Clock.systemUTC(), Duration.ofHours(1)), entitlement = entitlement,
        )
        writer.answer("DELETE", "licensing.licenseAssignments.delete", Scripted(502, "{}"))
        assertThat(skewed.execute(tenants.find(t)!!, p.id)!!.outcome).isEqualTo(ActionOutcome.UNKNOWN_OUTCOME)
        rescan(t, FixtureDomain.client)
        assertThat(proposals.find(t, p.id)!!.state).describedAs("a scan that started after the write settles it").isEqualTo(ProposalState.FAILED)
    }

    /** Ruling 24: the action row's conclusion follows the settlement; Google's 502 and the time it ended are left as recorded. */
    private fun assertSettledRow(t: UUID, proposalId: UUID, outcome: ActionOutcome, reason: String) {
        val row = actions.latestForProposal(t, proposalId)!!
        assertThat(row.outcome to row.reason).isEqualTo(outcome to reason)
        assertThat(row.write?.status).describedAs("the stored call is Google's, untouched").isEqualTo(502)
        assertThat(row.finishedAt).isNotNull()
        assertThat(actions.hasUnknownOutcome(t, proposalId)).isFalse()
    }

    @Test
    fun `a DEGRADED seat settles from the licence all the same, FAILED while it is assigned and EXECUTED once it is gone`() {
        val (t, _) = scanned("degraded")
        val waits = approve(t, openRelease(t, "bs-dormant-0@"))
        val landed = approve(t, openRelease(t, "bs-dormant-2@"))
        unknownReleases(t, waits, landed)
        val job = rescan(t, FixtureDomain.clientWithLicences(
            withoutLicence = setOf("bs-dormant-2" to FixtureDomain.SKU_STANDARD), partialDates = FixtureDomain.sampleDates.toSet(),
        ))
        assertThat(results.verdicts(t, job.id).first { it.seatId == waits.subjectId }.confidence).isEqualTo(com.licencereclaim.dormancy.Confidence.DEGRADED)
        // Ruling 25: DEGRADED is about the Reports; the licence list is Licensing's, read in full by every finished scan.
        assertThat(proposals.find(t, waits.id)!!.state).describedAs("the licence is still assigned").isEqualTo(ProposalState.FAILED)
        assertThat(proposals.find(t, landed.id)!!.state).describedAs("the licence is gone").isEqualTo(ProposalState.EXECUTED)
        assertSettledRow(t, waits.id, ActionOutcome.FAILED, "UNKNOWN_OUTCOME_UNSETTLED")
    }

    @Test
    fun `an unknown release on a user renamed while Licensing still names the old address waits, and settles once Licensing catches up`() {
        val (t, _) = scanned("renamed")
        val p = approve(t, openRelease(t, "bs-dormant-0@"))
        unknownReleases(t, p)
        // The licence is still assigned, under the old address: the scan records it as unmatched and gives the seat no seat_licence row.
        rescan(t, FixtureDomain.clientWithLicences(renamedInLicensing = setOf("bs-dormant-0")))
        assertThat(jdbc.sql("select count(*) from scan_evidence where tenant_id = ? and endpoint = 'licenseAssignments.unmatched'").param(t).query(Int::class.java).single())
            .isEqualTo(1)
        val held = proposals.find(t, p.id)!!
        assertThat(held.state).describedAs("a licence missing from the matched list is not proof it was released").isEqualTo(ProposalState.APPROVED)
        assertThat(held.holdReason).isEqualTo(HoldReason.UNKNOWN_OUTCOME)
        assertThat(actions.latestForProposal(t, p.id)!!.outcome).isEqualTo(ActionOutcome.UNKNOWN_OUTCOME)
        // Licensing caught up with the rename: the licence is listed under the seat again, so the release did not land.
        rescan(t, FixtureDomain.client)
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.FAILED)
        assertSettledRow(t, p.id, ActionOutcome.FAILED, "UNKNOWN_OUTCOME_UNSETTLED")
    }

    @Test
    fun `an unknown release on a user gone from the directory is DONE as seat gone, and is not offered for undo`() {
        val (t, _) = scanned("seatgone")
        val p = approve(t, openRelease(t, "bs-dormant-0@"))
        unknownReleases(t, p)
        rescan(t, FixtureDomain.clientWithout("bs-dormant-0"))
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.EXECUTED)
        val row = actions.latestForProposal(t, p.id)!!
        assertThat(row.outcome to row.reason).isEqualTo(ActionOutcome.DONE to ActionRules.SETTLED_SEAT_GONE)
        assertThat(ActionRules.undoable(row, laterAction = false, now = Instant.now())).isFalse()
    }

    @Test
    fun `on a seat with two SKUs, an unknown release of one that landed is EXECUTED while the other licence remains`() {
        seedPrices()
        val tenant = tenants.create("C-exec-twosku", "exec-twosku.test")
        credentials.save(tenant.id, "admin@exec-twosku.test", "refresh-twosku", OAuthScopes.SENSITIVE)
        val t = tenant.id
        rescan(t, FixtureDomain.clientWithLicences(extraSkus = mapOf("bs-dormant-0" to FixtureDomain.SKU_PLUS)))
        val seat = seatIdByEmailPrefix(t, "bs-dormant-0@")
        val releases = proposals.open(t, Instant.now(), FixtureDomain.TODAY).filter { it.subjectId == seat && it.kind == ProposalKind.RELEASE_LICENCE }
        assertThat(releases.map { it.skuId }).containsExactlyInAnyOrder(FixtureDomain.SKU_STANDARD, FixtureDomain.SKU_PLUS)
        assertThat(releases.map { it.findingIds }.distinct()).describedAs("both rest on the one per-seat finding").hasSize(1)
        val plus = approve(t, releases.first { it.skuId == FixtureDomain.SKU_PLUS })
        unknownReleases(t, plus)
        // The second licence is gone; the first is still assigned, so the seat stays dormant and licensed.
        rescan(t, FixtureDomain.client)
        assertThat(findings.byIds(t, plus.findingIds).map { it.open }).containsExactly(true)
        assertThat(proposals.find(t, plus.id)!!.state).isEqualTo(ProposalState.EXECUTED)
        assertThat(proposals.find(t, releases.first { it.skuId == FixtureDomain.SKU_STANDARD }.id)!!.state).isEqualTo(ProposalState.PROPOSED)
    }

    @Test
    fun `a deferred unknown release whose finding reappears open in the eligible scan is FAILED, not EXECUTED`() {
        val (t, _) = scanned("reappears")
        val p = approve(t, openRelease(t))
        writer.answer("DELETE", "licensing.licenseAssignments.delete", Scripted(502, "{}"))
        val record = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(record.outcome).isEqualTo(ActionOutcome.UNKNOWN_OUTCOME)
        // A scan already reading while the call ended: the seat is missing from it, so its finding resolves; the proposal is deferred.
        jdbc.sql("update action_evidence set finished_at = now() + interval '1 hour' where id = ?").param(record.id).update()
        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.clientWithout("bs-dormant-0"), FixtureDomain.TODAY)
        assertThat(findings.byIds(t, p.findingIds).none { it.open }).isTrue()
        assertThat(proposals.find(t, p.id)!!.holdReason).isEqualTo(HoldReason.UNKNOWN_OUTCOME)

        // The eligible scan sees the seat again, still licensed and dormant: the release did not land.
        jdbc.sql("update action_evidence set finished_at = now() - interval '1 minute' where id = ?").param(record.id).update()
        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        val oldKeys = findings.byIds(t, p.findingIds).map { it.key }.toSet()
        assertThat(findings.open(t).filter { it.key in oldKeys }).describedAs("the same key, open under a new id").isNotEmpty()
        val settled = proposals.find(t, p.id)!!
        assertThat(settled.state).isEqualTo(ProposalState.FAILED)
        assertThat(settled.holdReason).isNull()
    }

    @Test
    fun `a scan that started before an unknown write finished leaves it held, and the next scan settles it from the finding that resolved`() {
        val (t, _) = scanned("late")
        val p = approve(t, openRelease(t))
        writer.answer("DELETE", "licensing.licenseAssignments.delete", Scripted(502, "{}"))
        val record = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(record.outcome).isEqualTo(ActionOutcome.UNKNOWN_OUTCOME)
        // The call ended while the rescan was already reading the domain.
        jdbc.sql("update action_evidence set finished_at = now() + interval '1 hour' where id = ?").param(record.id).update()
        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.clientWithout("bs-dormant-0"), FixtureDomain.TODAY)
        assertThat(findings.byIds(t, p.findingIds).none { it.open }).describedAs("that scan resolved the finding").isTrue()
        val held = proposals.find(t, p.id)!!
        assertThat(held.state).describedAs("neither settled nor skipped by a scan that may not have seen the write").isEqualTo(ProposalState.APPROVED)
        assertThat(held.holdReason).isEqualTo(HoldReason.UNKNOWN_OUTCOME)

        // The next scan started after the write finished: the finding it rests on has resolved, so the release landed.
        jdbc.sql("update action_evidence set finished_at = now() - interval '1 minute' where id = ?").param(record.id).update()
        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.clientWithout("bs-dormant-0"), FixtureDomain.TODAY)
        val settled = proposals.find(t, p.id)!!
        assertThat(settled.state).isEqualTo(ProposalState.EXECUTED)
        assertThat(settled.holdReason).isNull()
    }

    @Test
    fun `a proposal moved out of APPROVED mid-call keeps its state, and the action still records Google's answer`() {
        val (t, _) = scanned("moved")
        val p = approve(t, openRelease(t))
        writer.onCall = { call ->
            if (call.verb == "DELETE") jdbc.sql("update agent_proposal set state = 'SKIPPED_CHANGED' where tenant_id = ? and id = ?").params(t, p.id).update()
        }
        val record = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(record.outcome).isEqualTo(ActionOutcome.DONE)
        assertThat(record.write?.status).isEqualTo(200)
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.SKIPPED_CHANGED)
    }

    @Test
    fun `a licence already gone is skipped, nothing is written`() {
        val (t, _) = scanned("gone")
        val p = approve(t, openRelease(t))
        writer.answer("GET", "licensing.licenseAssignments.get", Scripted(404, """{"error":{"code":404}}"""))
        val record = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(record.outcome).isEqualTo(ActionOutcome.SKIPPED_CHANGED)
        assertThat(record.reason).isEqualTo("LICENCE_NOT_ASSIGNED")
        assertThat(record.precheck?.status).isEqualTo(404)
        assertThat(record.write).isNull()
        assertThat(writer.writes).isEmpty()
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.SKIPPED_CHANGED)
    }

    @Test
    fun `a 5xx is UNKNOWN_OUTCOME and the runner leaves it alone`() {
        val (t, _) = scanned("unknown")
        val p = approve(t, openRelease(t))
        writer.answer("DELETE", "licensing.licenseAssignments.delete", Scripted(503, """{"raw":"<html>"}"""))
        val record = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(record.outcome).isEqualTo(ActionOutcome.UNKNOWN_OUTCOME)
        assertThat(record.reason).isEqualTo("HTTP_503")
        val after = proposals.find(t, p.id)!!
        assertThat(after.state).isEqualTo(ProposalState.APPROVED)
        assertThat(after.holdReason).isEqualTo(HoldReason.UNKNOWN_OUTCOME)
        writer.reset()
        assertThat(executor.runPending(t)).isEmpty()
        assertThat(executor.execute(tenants.find(t)!!, p.id)).isNull()
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `the next scan settles an unknown outcome both ways`() {
        val (t, _) = scanned("settle")
        val gone = approve(t, openRelease(t, "bs-dormant-0@"))
        val stays = approve(t, openRelease(t, "bs-dormant-2@"))
        writer.answer("DELETE", "licensing.licenseAssignments.delete", Scripted(502, "{}"), Scripted(502, "{}"))
        executor.execute(tenants.find(t)!!, gone.id); executor.execute(tenants.find(t)!!, stays.id)
        // The rescan no longer lists bs-dormant-0: its finding resolves, so its release landed; bs-dormant-2 is still there.
        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.clientWithout("bs-dormant-0"), FixtureDomain.TODAY)
        assertThat(proposals.find(t, gone.id)!!.state).isEqualTo(ProposalState.EXECUTED)
        assertThat(proposals.find(t, stays.id)!!.state).isEqualTo(ProposalState.FAILED)
        assertSettledRow(t, gone.id, ActionOutcome.DONE, ActionRules.SETTLED_SEAT_GONE)
        assertSettledRow(t, stays.id, ActionOutcome.FAILED, "UNKNOWN_OUTCOME_UNSETTLED")
        assertThat(proposals.open(t, Instant.now(), FixtureDomain.TODAY).any { it.subjectId == stays.subjectId && it.kind == ProposalKind.RELEASE_LICENCE })
            .describedAs("the rules propose it again on that scan").isTrue()
    }

    @Test
    fun `a suspension without the directory write scope waits for the grant and calls nothing`() {
        val (t, _) = scanned("scope")
        val p = approve(t, openSuspend(t))
        assertThat(executor.execute(tenants.find(t)!!, p.id)).isNull()
        assertThat(proposals.find(t, p.id)!!.holdReason).isEqualTo(HoldReason.SCOPE_REQUIRED)
        assertThat(writer.calls).isEmpty()
        // The grant arrives: the same run now suspends.
        credentials.addScopes(t, listOf(OAuthScopes.DIRECTORY_WRITE))
        val record = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(record.outcome).isEqualTo(ActionOutcome.DONE)
        assertThat(writer.calls.map { it.verb to it.endpoint }).containsExactly("GET" to "directory.users.get", "PUT" to "directory.users.update")
        assertThat(writer.calls[1].requestJson).isEqualTo("""{"userId":"${googleIdOf(t, p.subjectId!!)}","suspended":true}""")
        assertThat(proposals.find(t, p.id)!!.holdReason).isNull()
    }

    @Test
    fun `a user already suspended is skipped`() {
        val (t, _) = scanned("susp", OAuthScopes.WITH_ACTIONS)
        val p = approve(t, openSuspend(t))
        writer.answer("GET", "directory.users.get", Scripted(200, user("x", suspended = true)))
        val record = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(record.outcome).isEqualTo(ActionOutcome.SKIPPED_CHANGED)
        assertThat(record.reason).isEqualTo("ALREADY_SUSPENDED")
        assertThat(writer.writes).isEmpty()
    }

    @Test
    fun `a stale scan holds the approval until a fresh one, then it runs`() {
        val (t, job) = scanned("stale")
        val p = approve(t, openRelease(t))
        jobs.backdateStartedAt(job, Instant.now().minus(ActionRules.MAX_SCAN_AGE).minusSeconds(60))
        assertThat(executor.execute(tenants.find(t)!!, p.id)).isNull()
        assertThat(proposals.find(t, p.id)!!.holdReason).isEqualTo(HoldReason.SCAN_STALE)
        assertThat(writer.calls).isEmpty()
        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        // The hook runs pending approvals after a scan (the sync executor ran it inline).
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.EXECUTED)
    }

    @Test
    fun `the 51st action in a day waits as rate limited`() {
        val (t, _) = scanned("rate")
        val open = proposals.open(t, Instant.now(), FixtureDomain.TODAY).filter { it.kind == ProposalKind.RELEASE_LICENCE }
        assertThat(open.size).isGreaterThan(ActionRules.MAX_PER_DAY)
        open.forEach { approve(t, it) }
        val ran = executor.runPending(t)
        assertThat(ran).hasSize(ActionRules.MAX_PER_DAY)
        assertThat(ran.map { it.outcome }).containsOnly(ActionOutcome.DONE)
        val waiting = proposals.find(t, open[ActionRules.MAX_PER_DAY].id)!!
        assertThat(waiting.state).isEqualTo(ProposalState.APPROVED)
        assertThat(waiting.holdReason).isEqualTo(HoldReason.RATE_LIMITED)
    }

    @Test
    fun `two runners at once share the 50, stop at exactly 50, and write no seat twice`() {
        val (t, _) = scanned("rate2")
        val open = proposals.open(t, Instant.now(), FixtureDomain.TODAY).filter { it.kind == ProposalKind.RELEASE_LICENCE }
        assertThat(open.size).isGreaterThan(ActionRules.MAX_PER_DAY)
        open.forEach { approve(t, it) }
        val start = CyclicBarrier(2)
        val runners = List(2) { CompletableFuture.supplyAsync { start.await(); executor.runPending(t) } }
        val ran = runners.flatMap { it.get(120, TimeUnit.SECONDS) }
        assertThat(ran).describedAs("each runner sees only its share; together they do the 50").hasSize(ActionRules.MAX_PER_DAY)
        assertThat(ran.map { it.outcome }).containsOnly(ActionOutcome.DONE)
        assertThat(actions.countSince(t, Instant.now().minusSeconds(3600))).isEqualTo(ActionRules.MAX_PER_DAY)
        assertThat(ran.map { it.proposalId }).doesNotHaveDuplicates()
        assertThat(writer.writes).hasSize(ActionRules.MAX_PER_DAY)
        assertThat(writer.writes.map { it.requestJson }).doesNotHaveDuplicates()
        val rest = open.map { proposals.find(t, it.id)!! }.filter { it.state == ProposalState.APPROVED }
        assertThat(rest).hasSize(open.size - ActionRules.MAX_PER_DAY)
        assertThat(rest.map { it.holdReason }).containsOnly(HoldReason.RATE_LIMITED)
    }

    @Test
    fun `a bulk run stops at the first failure and leaves the rest approved`() {
        val (t, _) = scanned("bulk")
        val three = proposals.open(t, Instant.now(), FixtureDomain.TODAY).filter { it.kind == ProposalKind.RELEASE_LICENCE }.take(3).map { approve(t, it) }
        writer.answer("DELETE", "licensing.licenseAssignments.delete", Scripted(200, "{}"), Scripted(403, """{"error":{"code":403}}"""))
        val ran = executor.runPending(t)
        assertThat(ran.map { it.outcome }).containsExactly(ActionOutcome.DONE, ActionOutcome.FAILED)
        assertThat(ran[1].reason).isEqualTo("HTTP_403")
        assertThat(proposals.find(t, three[2].id)!!.state).isEqualTo(ProposalState.APPROVED)
        assertThat(proposals.find(t, three[2].id)!!.holdReason).isNull()
    }

    @Test
    fun `a release refused because automatic licensing is on fails with that reason, and Google's answer is kept`() {
        val (t, _) = scanned("autolicence")
        val p = approve(t, openRelease(t))
        val refusal = """{"error":{"code":400,"message":"Combination of product and sku is invalid or the product has auto-assigned feature enabled"}}"""
        writer.answer("DELETE", "licensing.licenseAssignments.delete", Scripted(400, refusal))
        val ran = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(ran.outcome).isEqualTo(ActionOutcome.FAILED)
        assertThat(ran.reason).isEqualTo("AUTO_LICENSING_ON")
    }

    @Test
    fun `a second runner finds the claim and makes no second call`() {
        val (t, _) = scanned("claim")
        val p = approve(t, openRelease(t))
        // A claim left by another runner mid-call.
        assertThat(actions.claim(t, p, "Google-Apps", "admin@x.test", p.decidedAt, Instant.now())).isNotNull()
        assertThat(executor.execute(tenants.find(t)!!, p.id)).isNull()
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `a precondition read that does not answer fails the action without a write`() {
        val (t, _) = scanned("preread")
        val p = approve(t, openRelease(t))
        writer.answer("GET", "licensing.licenseAssignments.get", Scripted(500, "{}"))
        val record = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(record.outcome).isEqualTo(ActionOutcome.FAILED)
        assertThat(record.reason).isEqualTo("PRECHECK_HTTP_500")
        assertThat(writer.writes).isEmpty()
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.FAILED)
    }

    @Test
    fun `a precondition read that never left fails the action, naming a rejected credential, and writes nothing`() {
        val (t, _) = scanned("prenotsent")
        val rejected = approve(t, openRelease(t, "bs-dormant-0@"))
        val other = approve(t, openRelease(t, "bs-dormant-2@"))
        writer.answer("GET", "licensing.licenseAssignments.get",
            Scripted(null, """{"error":"GoogleCredentialRejectedException"}""", Transport.NOT_SENT),
            Scripted(null, null, Transport.NOT_SENT))
        val first = executor.execute(tenants.find(t)!!, rejected.id)!!
        assertThat(first.outcome).isEqualTo(ActionOutcome.FAILED)
        assertThat(first.reason).isEqualTo("PRECHECK_CREDENTIAL_REJECTED")
        val second = executor.execute(tenants.find(t)!!, other.id)!!
        assertThat(second.outcome).isEqualTo(ActionOutcome.FAILED)
        assertThat(second.reason).isEqualTo("PRECHECK_NOT_SENT")
        assertThat(writer.writes).isEmpty()
        assertThat(proposals.find(t, rejected.id)!!.state).isEqualTo(ProposalState.FAILED)
    }

    @Test
    fun `a write that never left because the credential was rejected is FAILED with that reason, not unreachable`() {
        val (t, _) = scanned("writenotsent")
        val p = approve(t, openRelease(t))
        writer.answer("DELETE", "licensing.licenseAssignments.delete",
            Scripted(null, """{"error":"GoogleCredentialRejectedException"}""", Transport.NOT_SENT))
        val record = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(record.outcome).isEqualTo(ActionOutcome.FAILED)
        assertThat(record.reason).isEqualTo("CREDENTIAL_REJECTED")
        assertThat(record.write?.status).isNull()
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.FAILED)
    }

    @Test
    fun `a write that never left for another reason is FAILED as unreachable`() {
        val (t, _) = scanned("writeunreach")
        val p = approve(t, openRelease(t))
        writer.answer("DELETE", "licensing.licenseAssignments.delete", Scripted(null, null, Transport.NOT_SENT))
        val record = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(record.outcome).isEqualTo(ActionOutcome.FAILED)
        assertThat(record.reason).isEqualTo("UNREACHABLE")
    }

    @Test
    fun `a proposal whose finding resolved meanwhile is skipped, and a PROPOSED one is never run`() {
        val (t, _) = scanned("resolved")
        val p = approve(t, openRelease(t))
        jdbc.sql("update agent_finding set resolved_at = now() where tenant_id = ? and id = any(?)").params(t, p.findingIds.toTypedArray()).update()
        val record = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(record.outcome).isEqualTo(ActionOutcome.SKIPPED_CHANGED)
        assertThat(record.reason).isEqualTo("FINDING_RESOLVED")
        assertThat(writer.calls).isEmpty()
        val proposed = openRelease(t, "bs-dormant-3@")
        assertThat(executor.execute(tenants.find(t)!!, proposed.id)).isNull()
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `an approval held past its expiry is expired by the executor, frees its key and calls nothing`() {
        val (t, _) = scanned("expired")
        val p = approve(t, openSuspend(t))
        assertThat(executor.execute(tenants.find(t)!!, p.id)).isNull()
        assertThat(proposals.find(t, p.id)!!.holdReason).isEqualTo(HoldReason.SCOPE_REQUIRED)
        assertThat(proposals.openKeys(t)).contains(p.key)
        jdbc.sql("update agent_proposal set expires_at = now() - interval '1 minute' where tenant_id = ? and id = ?").params(t, p.id).update()
        assertThat(executor.execute(tenants.find(t)!!, p.id)).isNull()
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.EXPIRED)
        assertThat(proposals.openKeys(t)).doesNotContain(p.key)
        assertThat(writer.calls).isEmpty()
    }

    // ---- eligibility judged again at the moment of acting (spec §4.2) ----

    @Test
    fun `a scan that shows the seat is now an admin withdraws its open proposals, and a later scan may propose them again`() {
        val (t, _) = scanned("nowadmin", OAuthScopes.WITH_ACTIONS)
        val p = openSuspend(t)
        rescan(t, FixtureDomain.clientWith(admins = setOf("bs-dormant-1")))
        val after = proposals.find(t, p.id)!!
        assertThat(after.state).describedAs("skipped, not declined: no cool-down").isEqualTo(ProposalState.SKIPPED_CHANGED)
        assertThat(writer.writes).isEmpty()
    }

    @Test
    fun `an approval that waits is not written when the newest scan shows the seat is now an admin`() {
        val (t, job) = scanned("waitadmin", OAuthScopes.WITH_ACTIONS)
        val p = approve(t, openSuspend(t))
        // Held by a stale scan, so it is still waiting when the scan that shows the role lands.
        jobs.backdateStartedAt(job, Instant.now().minus(ActionRules.MAX_SCAN_AGE).minusSeconds(60))
        assertThat(executor.execute(tenants.find(t)!!, p.id)).isNull()
        rescan(t, FixtureDomain.clientWith(admins = setOf("bs-dormant-1"), hygieneReadable = false))
        val row = actions.latestForProposal(t, p.id)!!
        assertThat(row.outcome to row.reason).isEqualTo(ActionOutcome.SKIPPED_CHANGED to "SEAT_IS_ADMIN")
        assertThat(writer.calls).describedAs("not even a read").isEmpty()
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.SKIPPED_CHANGED)
    }

    @Test
    fun `an approval that waits is not written when the newest scan could not judge the seat`() {
        val (t, job) = scanned("waitdeg")
        val p = approve(t, openRelease(t))
        jobs.backdateStartedAt(job, Instant.now().minus(ActionRules.MAX_SCAN_AGE).minusSeconds(60))
        assertThat(executor.execute(tenants.find(t)!!, p.id)).isNull()
        val rescanned = rescan(t, FixtureDomain.clientWithPartialDates(FixtureDomain.sampleDates.toSet()))
        assertThat(results.verdicts(t, rescanned.id).first { it.seatId == p.subjectId }.confidence).isEqualTo(com.licencereclaim.dormancy.Confidence.DEGRADED)
        assertThat(actions.latestForProposal(t, p.id)!!.reason).isEqualTo("SEAT_NOT_JUDGED")
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `a scan that could not judge the seat withdraws its open proposals, and a full scan proposes them again`() {
        val (t, _) = scanned("deg")
        val p = openRelease(t)
        rescan(t, FixtureDomain.clientWithPartialDates(FixtureDomain.sampleDates.toSet()))
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.SKIPPED_CHANGED)
        rescan(t, FixtureDomain.client)
        assertThat(openRelease(t).id).describedAs("a new row: nothing was declined").isNotEqualTo(p.id)
    }

    @Test
    fun `a suspension is not written to the connected admin once the roster says that is who the seat is`() {
        val (t, job) = scanned("connected", OAuthScopes.WITH_ACTIONS)
        val p = approve(t, openSuspend(t))
        jobs.backdateStartedAt(job, Instant.now().minus(ActionRules.MAX_SCAN_AGE).minusSeconds(60))
        assertThat(executor.execute(tenants.find(t)!!, p.id)).isNull()
        credentials.save(t, emailOf(t, p.subjectId!!), "refresh-other", OAuthScopes.WITH_ACTIONS)
        rescan(t, FixtureDomain.client)
        assertThat(actions.latestForProposal(t, p.id)!!.reason).isEqualTo("SEAT_IS_CONNECTED_ADMIN")
        assertThat(writer.calls).isEmpty()
    }

    // ---- the fresh read before a write ----

    @Test
    fun `a suspension is refused when the fresh read shows an admin role the last scan could not`() {
        for ((tag, body) in listOf("super" to user("x", isAdmin = true), "deleg" to user("x", isDelegatedAdmin = true))) {
            writer.reset()
            val (t, _) = scanned("fresh-$tag", OAuthScopes.WITH_ACTIONS)
            val p = approve(t, openSuspend(t))
            writer.answer("GET", "directory.users.get", Scripted(200, body))
            val record = executor.execute(tenants.find(t)!!, p.id)!!
            assertThat(record.outcome to record.reason).isEqualTo(ActionOutcome.SKIPPED_CHANGED to "USER_IS_ADMIN")
            assertThat(record.precheck?.responseJson).describedAs("the read that refused is the evidence").contains("sAdmin")
            assertThat(writer.writes).isEmpty()
        }
    }

    @Test
    fun `a release is refused when the fresh read shows an admin role, and the licence is not even read`() {
        val (t, _) = scanned("freshrel")
        val p = approve(t, openRelease(t))
        writer.answer("GET", "directory.users.get", Scripted(200, user(googleIdOf(t, p.subjectId!!), isAdmin = true)))
        val record = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(record.outcome to record.reason).isEqualTo(ActionOutcome.SKIPPED_CHANGED to "USER_IS_ADMIN")
        assertThat(record.identity).isNotNull()
        assertThat(record.precheck).isNull()
        assertThat(writer.calls.map { it.endpoint }).containsExactly("directory.users.get")
    }

    @Test
    fun `an address reused by someone else is not written to, and neither is a user renamed since the scan`() {
        val (t, _) = scanned("reused")
        val p = approve(t, openRelease(t, "bs-dormant-0@"))
        // The id the seat holds now answers to another address: jane left, and a new jane has the old one.
        writer.answer("GET", "directory.users.get", Scripted(200, user(googleIdOf(t, p.subjectId!!), email = "renamed@fixture.example")))
        val record = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(record.outcome to record.reason).isEqualTo(ActionOutcome.SKIPPED_CHANGED to "USER_ADDRESS_CHANGED")
        assertThat(writer.calls.map { it.endpoint }).containsExactly("directory.users.get")
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.SKIPPED_CHANGED)
    }

    @Test
    fun `a user deleted since the scan is skipped before the licence is read at that address`() {
        val (t, _) = scanned("deleted")
        val p = approve(t, openRelease(t))
        writer.answer("GET", "directory.users.get", Scripted(404, """{"error":{"code":404,"message":"Resource Not Found: userKey"}}"""))
        val record = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(record.outcome to record.reason).isEqualTo(ActionOutcome.SKIPPED_CHANGED to "USER_GONE")
        assertThat(record.identity?.status).isEqualTo(404)
        assertThat(writer.calls.map { it.endpoint }).containsExactly("directory.users.get")
    }

    @Test
    fun `a Directory read that does not name the admin flags or the address writes nothing`() {
        val (t, _) = scanned("noflags", OAuthScopes.WITH_ACTIONS)
        val suspend = approve(t, openSuspend(t))
        val release = approve(t, openRelease(t))
        writer.answer("GET", "directory.users.get", Scripted(200, """{"id":"x","suspended":false}"""), Scripted(200, """{"id":"x","suspended":false}"""))
        for (p in listOf(suspend, release)) {
            val record = executor.execute(tenants.find(t)!!, p.id)!!
            assertThat(record.outcome to record.reason).isEqualTo(ActionOutcome.FAILED to "PRECHECK_HTTP_200")
        }
        assertThat(writer.writes).isEmpty()
    }

    @Test
    fun `a Directory read that never left, or a 5xx, fails the release before the licence is read`() {
        val (t, _) = scanned("identfail")
        val a = approve(t, openRelease(t, "bs-dormant-0@"))
        val b = approve(t, openRelease(t, "bs-dormant-2@"))
        writer.answer("GET", "directory.users.get", Scripted(null, """{"error":"GoogleCredentialRejectedException"}""", Transport.NOT_SENT), Scripted(503, "{}"))
        val first = executor.execute(tenants.find(t)!!, a.id)!!
        assertThat(first.outcome to first.reason).isEqualTo(ActionOutcome.FAILED to "PRECHECK_CREDENTIAL_REJECTED")
        assertThat(first.identity).isNotNull()
        val second = executor.execute(tenants.find(t)!!, b.id)!!
        assertThat(second.outcome to second.reason).isEqualTo(ActionOutcome.FAILED to "PRECHECK_HTTP_503")
        assertThat(writer.calls.map { it.endpoint }).containsOnly("directory.users.get")
    }

    // ---- recording what Google said ----

    @Test
    fun `a body jsonb refuses still leaves Google's answer recorded, and the row is not left RUNNING`() {
        val (t, _) = scanned("json")
        val p = approve(t, openRelease(t))
        writer.answer("GET", "licensing.licenseAssignments.get", Scripted(404, "404 Not Found"))
        val row = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(row.outcome to row.reason).isEqualTo(ActionOutcome.SKIPPED_CHANGED to "LICENCE_NOT_ASSIGNED")
        assertThat(row.precheck?.responseJson).contains("404 Not Found")
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.SKIPPED_CHANGED)
    }

    @Test
    fun `a write whose answer jsonb refuses is still DONE with the answer kept, and a NUL inside it does not lose it`() {
        val (t, _) = scanned("jsonwrite")
        val p = approve(t, openRelease(t))
        writer.answer("DELETE", "licensing.licenseAssignments.delete", Scripted(200, "gone\u0000 for good"))
        val row = executor.execute(tenants.find(t)!!, p.id)!!
        assertThat(row.outcome).isEqualTo(ActionOutcome.DONE)
        assertThat(row.write?.responseJson).contains("gone for good")
    }

    // ---- undo ----

    @Test
    fun `an undo runs on a stale scan, since it rests on no finding and a lapsed domain has no rescans`() {
        val (t, job) = scanned("undostale")
        val tenant = tenants.find(t)!!
        val done = executor.execute(tenant, approve(t, openRelease(t)).id)!!
        jobs.backdateStartedAt(job, Instant.now().minus(ActionRules.MAX_SCAN_AGE).minusSeconds(60))
        writer.reset()
        writer.answer("GET", "licensing.licenseAssignments.get", Scripted(404, """{"error":{"code":404}}"""))
        val r = decisions.undo(tenant, done.id, "admin@exec-undostale.test") as ApproveOutcome.Approved
        val u = proposals.find(t, r.proposalId)!!
        assertThat(u.state).isEqualTo(ProposalState.EXECUTED)
        assertThat(u.holdReason).isNull()
        assertThat(writer.writes.map { it.verb }).containsExactly("POST")
    }

    @Test
    fun `an undo of a suspension is not refused for an admin role, and an undo of a release needs the same person at the address`() {
        val (t, _) = scanned("undoadmin", OAuthScopes.WITH_ACTIONS)
        val tenant = tenants.find(t)!!
        val by = "admin@exec-undoadmin.test"
        val suspended = executor.execute(tenant, approve(t, openSuspend(t, "bs-dormant-1@")).id)!!
        val released = executor.execute(tenant, approve(t, openRelease(t, "bs-dormant-0@")).id)!!
        writer.reset()
        writer.answer("GET", "directory.users.get", Scripted(200, user("x", suspended = true, isAdmin = true)))
        val unsuspend = decisions.undo(tenant, suspended.id, by) as ApproveOutcome.Approved
        assertThat(actions.latestForProposal(t, unsuspend.proposalId)!!.outcome).isEqualTo(ActionOutcome.DONE)

        writer.reset()
        writer.answer("GET", "directory.users.get", Scripted(200, user("x", email = "someone-else@fixture.example")))
        val reassign = decisions.undo(tenant, released.id, by) as ApproveOutcome.Approved
        val row = actions.latestForProposal(t, reassign.proposalId)!!
        assertThat(row.outcome to row.reason).isEqualTo(ActionOutcome.SKIPPED_CHANGED to "USER_ADDRESS_CHANGED")
        assertThat(writer.writes).isEmpty()
    }

    @Test
    fun `a release stays undoable after a later suspension and after the release of another licence, not after a later action on its own licence`() {
        seedPrices()
        val tenant = tenants.create("C-exec-twoundo", "exec-twoundo.test")
        val by = "admin@exec-twoundo.test"
        credentials.save(tenant.id, by, "refresh-twoundo", OAuthScopes.WITH_ACTIONS)
        val t = tenant.id
        rescan(t, FixtureDomain.clientWithLicences(extraSkus = mapOf("bs-dormant-0" to FixtureDomain.SKU_PLUS)))
        val seat = seatIdByEmailPrefix(t, "bs-dormant-0@")
        val releases = proposals.open(t, Instant.now(), FixtureDomain.TODAY).filter { it.subjectId == seat && it.kind == ProposalKind.RELEASE_LICENCE }
        val first = executor.execute(tenant, approve(t, releases[0]).id)!!
        val second = executor.execute(tenant, approve(t, releases[1]).id)!!
        val suspension = executor.execute(tenant, approve(t, proposals.open(t, Instant.now(), FixtureDomain.TODAY).first { it.subjectId == seat && it.kind == ProposalKind.SUSPEND_USER }).id)!!
        assertThat(listOf(first, second, suspension).map { it.outcome }).containsOnly(ActionOutcome.DONE)
        assertThat(actions.laterActionBlocksUndo(t, first)).isFalse()
        assertThat(actions.laterActionBlocksUndo(t, second)).isFalse()
        assertThat(actions.laterActionBlocksUndo(t, suspension)).isFalse()
        writer.answer("GET", "licensing.licenseAssignments.get", Scripted(404, """{"error":{"code":404}}"""))
        assertThat(decisions.undo(tenant, first.id, by)).isInstanceOf(ApproveOutcome.Approved::class.java)
        val undone = actions.find(t, first.id)!!
        assertThat(actions.laterActionBlocksUndo(t, undone)).describedAs("its own licence went back").isTrue()
        assertThat(actions.laterActionBlocksUndo(t, suspension)).describedAs("the undo touched the seat").isTrue()
    }

    @Test
    fun `a suspension's undo closes for good once a later scan shows the seat unsuspended, whatever the seat's state afterwards`() {
        val (t, _) = scanned("undoclosed", OAuthScopes.WITH_ACTIONS)
        val tenant = tenants.find(t)!!
        val by = "admin@exec-undoclosed.test"
        val p = approve(t, openSuspend(t, "bs-dormant-1@"))
        val done = executor.execute(tenant, p.id)!!
        // The fixture still lists the user unsuspended: as if someone unsuspended them in the console after our write.
        assertThat(ActionRules.undoable(done, actions.laterActionBlocksUndo(t, done), Instant.now())).isTrue()
        rescan(t, FixtureDomain.client)
        val closed = actions.find(t, done.id)!!
        assertThat(closed.undoClosedAt).isNotNull()
        assertThat(ActionRules.undoable(closed, actions.laterActionBlocksUndo(t, closed), Instant.now())).isFalse()
        // Day 100: security suspends the user, and scans see it suspended. Undo must not reverse that.
        rescan(t, FixtureDomain.clientWithSuspended(setOf("bs-dormant-1")))
        assertThat(ActionRules.undoable(actions.find(t, done.id)!!, false, Instant.now())).isFalse()
        assertThat(decisions.undo(tenant, done.id, by)).isEqualTo(ApproveOutcome.Refused(ProposalDecisionService.NOT_UNDOABLE))
    }

    @Test
    fun `a scan already running when the suspension finished does not close its undo`() {
        val (t, _) = scanned("undoearly", OAuthScopes.WITH_ACTIONS)
        val done = executor.execute(tenants.find(t)!!, approve(t, openSuspend(t, "bs-dormant-1@")).id)!!
        jdbc.sql("update action_evidence set finished_at = now() + interval '1 hour' where id = ?").param(done.id).update()
        rescan(t, FixtureDomain.client)
        assertThat(actions.find(t, done.id)!!.undoClosedAt).isNull()
    }

    // ---- a licence gone, approvals taken back ----

    @Test
    fun `a licence gone from the scan withdraws its open release, unless the scan left its SKU unmatched`() {
        val (t, _) = scanned("licgone")
        val gone = openRelease(t, "bs-dormant-0@")
        rescan(t, FixtureDomain.clientWithLicences(withoutLicence = setOf("bs-dormant-0" to FixtureDomain.SKU_STANDARD)))
        assertThat(proposals.find(t, gone.id)!!.state).isEqualTo(ProposalState.SKIPPED_CHANGED)

        val (u, _) = scanned("licrenamed")
        val renamed = openRelease(u, "bs-dormant-0@")
        rescan(u, FixtureDomain.clientWithLicences(renamedInLicensing = setOf("bs-dormant-0")))
        assertThat(proposals.find(u, renamed.id)!!.state).describedAs("Licensing may still name the old address (ruling 26)").isEqualTo(ProposalState.PROPOSED)
    }

    @Test
    fun `leave this seat alone stops a held approval, which never runs when the hold clears`() {
        val (t, _) = scanned("ignseat")
        val tenant = tenants.find(t)!!
        val p = approve(t, openSuspend(t))
        assertThat(executor.execute(tenant, p.id)).isNull()
        assertThat(proposals.find(t, p.id)!!.holdReason).isEqualTo(HoldReason.SCOPE_REQUIRED)
        assertThat(decisions.addPreference(tenant, PreferenceKind.IGNORE_SEAT, p.subjectId.toString(), "on parental leave", "admin@x.test")).isNotNull()
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.DECLINED)
        credentials.addScopes(t, listOf(OAuthScopes.DIRECTORY_WRITE))
        assertThat(executor.execute(tenant, p.id)).isNull()
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `leave this org unit alone and ignore this kind withdraw held approvals too`() {
        val (t, _) = scanned("ignou")
        val tenant = tenants.find(t)!!
        val p = approve(t, openSuspend(t))
        executor.execute(tenant, p.id)
        assertThat(decisions.addPreference(tenant, PreferenceKind.IGNORE_OU, "/", null, "admin@x.test")).isNotNull()
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.DECLINED)

        val (u, _) = scanned("ignkind")
        val q = approve(u, openSuspend(u))
        executor.execute(tenants.find(u)!!, q.id)
        assertThat(decisions.addPreference(tenants.find(u)!!, PreferenceKind.IGNORE_KIND, FindingKind.DORMANT_SEAT.name, null, "admin@x.test")).isNotNull()
        assertThat(proposals.find(u, q.id)!!.state).isEqualTo(ProposalState.DECLINED)
    }

    @Test
    fun `an ignore that races a running claim leaves that call alone, and the proposal ends from Google's answer`() {
        val (t, _) = scanned("ignrace")
        val tenant = tenants.find(t)!!
        val p = approve(t, openRelease(t))
        // The preference lands while the write is on the wire: the claim was first, so this one runs (it was approved), and only this one.
        writer.onCall = { call ->
            if (call.verb == "DELETE") assertThat(decisions.addPreference(tenant, PreferenceKind.IGNORE_SEAT, p.subjectId.toString(), null, "admin@x.test")).isNotNull()
        }
        val record = executor.execute(tenant, p.id)!!
        assertThat(record.outcome).isEqualTo(ActionOutcome.DONE)
        assertThat(proposals.find(t, p.id)!!.state).isEqualTo(ProposalState.EXECUTED)
        assertThat(writer.writes).hasSize(1)
    }

    @Test
    fun `an unknown outcome and a running claim cannot be withdrawn`() {
        val (t, _) = scanned("nowithdraw")
        val tenant = tenants.find(t)!!
        val unknown = approve(t, openRelease(t, "bs-dormant-0@"))
        unknownReleases(t, unknown)
        assertThat(proposals.withdrawApproval(t, unknown.id, "a", DecisionChannel.APP, null, Instant.now())).isFalse()
        val running = approve(t, openRelease(t, "bs-dormant-2@"))
        assertThat(actions.claim(t, running, "Google-Apps", "a", running.decidedAt, Instant.now())).isNotNull()
        assertThat(proposals.withdrawApproval(t, running.id, "a", DecisionChannel.APP, null, Instant.now())).isFalse()
        assertThat(executor.execute(tenant, running.id)).isNull()
    }
}
