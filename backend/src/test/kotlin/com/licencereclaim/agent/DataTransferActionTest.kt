package com.licencereclaim.agent

import com.licencereclaim.agent.DataTransferRules.TransferStatus
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.write.FakeGoogleWorkspaceWriter.Scripted
import com.licencereclaim.persistence.ActionRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.DataTransferRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Data transfer spec (2026-11-21) §3-§4: the approval, the run against the scripted writer, the status reads and the unknown outcome. */
@TestPropertySource(properties = ["licencereclaim.data-transfer.enabled=true"])
class DataTransferActionTest : ActionsTestBase() {
    @Autowired lateinit var proposals: ProposalRepository
    @Autowired lateinit var actions: ActionRepository
    @Autowired lateinit var findings: FindingRepository
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var transfers: DataTransferRepository
    @Autowired lateinit var service: DataTransferService
    @Autowired lateinit var decisions: ProposalDecisionService
    @Autowired lateinit var agentProps: AgentProperties
    @Autowired lateinit var gates: FeatureGates
    @Autowired lateinit var writerFactory: com.licencereclaim.google.write.GoogleWriterFactory
    @Autowired lateinit var proposalContexts: ProposalContexts
    @Autowired lateinit var addOnRepository: com.licencereclaim.persistence.AddOnRepository
    @Autowired lateinit var entitlement: com.licencereclaim.billing.Entitlement
    @Autowired lateinit var poller: DataTransferPoller
    @Autowired lateinit var runner: ActionRunner

    private val withScope = OAuthScopes.SENSITIVE + OAuthScopes.DATA_TRANSFER

    private fun scanned(tag: String, scopes: List<String> = withScope): UUID {
        seedPrices()
        val tenant = tenants.create("C-dt-$tag", "dt-$tag.test")
        credentials.save(tenant.id, "admin@dt-$tag.test", "refresh-$tag", scopes)
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        return tenant.id
    }

    private fun by(t: UUID) = credentials.adminEmail(t)
    private fun leaver(t: UUID) = seatIdByEmailPrefix(t, "bs-suspended-0@")
    private fun colleague(t: UUID) = seatIdByEmailPrefix(t, "bs-active-0@")

    /** An executor on [clock], with this context's gates and stores. */
    private fun executorAt(clock: Clock) = ActionExecutor(
        agentProps, tenants, jobs, proposals, findings, seats, results, addOnRepository, credentials, actions, writerFactory, proposalContexts,
        clock, gates = gates, entitlement = entitlement, transfers = transfers,
    )

    private fun approve(t: UUID, calendar: Boolean = false): UUID {
        val r = service.request(tenants.find(t)!!, leaver(t), colleague(t), calendar, by(t))
        assertThat(r).isInstanceOf(ApproveOutcome.Approved::class.java)
        return (r as ApproveOutcome.Approved).proposalId
    }

    @Test
    fun `an approved transfer reads both people, the applications and the transfer list, then asks Google once, and the row says requested`() {
        val t = scanned("ok")
        writer.reset()
        val id = approve(t, calendar = true)
        // The runner ran it inline (the test's sync executor).
        assertThat(writer.calls.map { it.verb to it.endpoint }).containsExactly(
            "GET" to "directory.users.get", "GET" to "directory.users.get", "GET" to "datatransfer.applications.list",
            "GET" to "datatransfer.transfers.list", "POST" to "datatransfer.transfers.insert",
        )
        val source = googleIdOf(t, leaver(t))
        val target = googleIdOf(t, colleague(t))
        assertThat(writer.calls[0].requestJson).contains(source)
        assertThat(writer.calls[1].requestJson).contains(target)
        assertThat(writer.writes.single().requestJson)
            .contains("\"oldOwnerUserId\":\"$source\"").contains("\"newOwnerUserId\":\"$target\"")
            .contains(DataTransferRules.DRIVE_APP_ID).contains(DataTransferRules.CALENDAR_APP_ID)
        val p = proposals.find(t, id)!!
        assertThat(p.kind).isEqualTo(ProposalKind.TRANSFER_DATA)
        assertThat(p.state).isEqualTo(ProposalState.EXECUTED)
        assertThat(p.decidedBy).isEqualTo("admin@dt-ok.test")
        val a = actions.latestForProposal(t, id)!!
        assertThat(a.outcome).isEqualTo(ActionOutcome.DONE)
        assertThat(a.identity?.requestJson).describedAs("the leaver's read").contains(source)
        assertThat(a.precheck?.endpoint).isEqualTo("datatransfer.transfers.list")
        assertThat(a.write?.endpoint).isEqualTo("datatransfer.transfers.insert")
        assertThat(a.moreCalls.map { it.endpoint }).containsExactly("directory.users.get", "datatransfer.applications.list")
        assertThat(a.moreCalls[0].responseJson).describedAs("kept verbatim").contains(target)
        val row = transfers.find(t, id)!!
        assertThat(row.status).isEqualTo(TransferStatus.REQUESTED)
        assertThat(row.googleTransferId).isEqualTo("T-$source")
        assertThat(row.googleStatus).isEqualTo("new")
        assertThat(row.actionId).isEqualTo(a.id)
        assertThat(row.nextCheckAt).isAfter(Instant.now())
        assertThat(ActionRules.undoable(a, laterAction = false, now = Instant.now())).describedAs("a transfer has no undo").isFalse()
    }

    @Test
    fun `the status is read when due, completed only on Google's word, and then no more`() {
        val t = scanned("poll")
        val id = approve(t)
        val tenant = tenants.find(t)!!
        writer.reset()
        assertThat(executor.refreshTransfers(tenant)).describedAs("not due yet").isZero()
        assertThat(writer.calls).isEmpty()

        val later = executorAt(Clock.offset(Clock.systemUTC(), Duration.ofMinutes(6)))
        writer.answer("GET", "datatransfer.transfers.get", Scripted(200, """{"id":"x","overallTransferStatusCode":"inProgress","applicationDataTransfers":[{"applicationId":"55656082996","applicationTransferStatus":"inProgress"}]}"""))
        assertThat(later.refreshTransfers(tenant)).isOne()
        transfers.find(t, id)!!.let {
            assertThat(it.status).isEqualTo(TransferStatus.IN_PROGRESS)
            assertThat(it.driveStatus).isEqualTo("inProgress")
            assertThat(it.finishedAt).isNull()
        }
        val evenLater = executorAt(Clock.offset(Clock.systemUTC(), Duration.ofMinutes(20)))
        writer.answer("GET", "datatransfer.transfers.get", Scripted(200, """{"id":"x","overallTransferStatusCode":"something new"}"""))
        evenLater.refreshTransfers(tenant)
        assertThat(transfers.find(t, id)!!.status).describedAs("unknown is never done").isEqualTo(TransferStatus.UNRECOGNISED)

        val next = executorAt(Clock.offset(Clock.systemUTC(), Duration.ofMinutes(40)))
        next.refreshTransfers(tenant) // the fake's default answer: completed
        val done = transfers.find(t, id)!!
        assertThat(done.status).isEqualTo(TransferStatus.COMPLETED)
        assertThat(done.finishedAt).isNotNull()
        assertThat(done.nextCheckAt).isNull()
        writer.reset()
        executorAt(Clock.offset(Clock.systemUTC(), Duration.ofDays(1))).refreshTransfers(tenant)
        assertThat(writer.calls).describedAs("a final status is not read again").isEmpty()
    }

    @Test
    fun `a read that does not answer only moves the next check, and a transfer Google no longer knows is unknown`() {
        val t = scanned("poll-fail")
        val id = approve(t)
        val tenant = tenants.find(t)!!
        writer.answer("GET", "datatransfer.transfers.get", Scripted(503, "{}"))
        executorAt(Clock.offset(Clock.systemUTC(), Duration.ofMinutes(6))).refreshTransfers(tenant)
        transfers.find(t, id)!!.let { assertThat(it.status).isEqualTo(TransferStatus.REQUESTED); assertThat(it.checkedAt).isNotNull() }
        writer.answer("GET", "datatransfer.transfers.get", Scripted(404, """{"error":{"code":404}}"""))
        executorAt(Clock.offset(Clock.systemUTC(), Duration.ofMinutes(20))).refreshTransfers(tenant)
        transfers.find(t, id)!!.let {
            assertThat(it.status).isEqualTo(TransferStatus.UNRECOGNISED)
            assertThat(it.googleStatus).describedAs("N-1: no code Google never sent").isNull()
            assertThat(it.nextCheckAt).describedAs("no longer read").isNull()
        }
        assertThat(service.options(tenant, leaver(t)).unavailable).describedAs("M-1: it no longer blocks the leaver").isNull()
    }

    @Test
    fun `a later read without a status code moves nothing, and a refused read only defers (M-5, M-12)`() {
        val t = scanned("poll-empty")
        val id = approve(t)
        val tenant = tenants.find(t)!!
        writer.answer("GET", "datatransfer.transfers.get", Scripted(200, """{"id":"x","overallTransferStatusCode":"inProgress"}"""))
        executorAt(Clock.offset(Clock.systemUTC(), Duration.ofMinutes(6))).refreshTransfers(tenant)
        writer.answer("GET", "datatransfer.transfers.get", Scripted(200, "{}"), Scripted(403, """{"error":{"code":403}}"""))
        executorAt(Clock.offset(Clock.systemUTC(), Duration.ofMinutes(40))).refreshTransfers(tenant)
        transfers.find(t, id)!!.let { assertThat(it.status).isEqualTo(TransferStatus.IN_PROGRESS); assertThat(it.googleStatus).isEqualTo("inProgress") }
        executorAt(Clock.offset(Clock.systemUTC(), Duration.ofMinutes(80))).refreshTransfers(tenant)
        transfers.find(t, id)!!.let { assertThat(it.status).isEqualTo(TransferStatus.IN_PROGRESS); assertThat(it.nextCheckAt).isNotNull() }
    }

    @Test
    fun `overall completed with an application that failed is not done (M-4)`() {
        val t = scanned("poll-parts")
        val id = approve(t, calendar = true)
        writer.answer("GET", "datatransfer.transfers.get", Scripted(200, """{"id":"x","overallTransferStatusCode":"completed","applicationDataTransfers":[
            {"applicationId":"55656082996","applicationTransferStatus":"completed"},{"applicationId":"435070579839","applicationTransferStatus":"failed"}]}"""))
        executorAt(Clock.offset(Clock.systemUTC(), Duration.ofMinutes(6))).refreshTransfers(tenants.find(t)!!)
        transfers.find(t, id)!!.let { assertThat(it.status).isEqualTo(TransferStatus.UNRECOGNISED); assertThat(it.calendarStatus).isEqualTo("failed") }
    }

    @Test
    fun `Google's first answer without an id is followed through the leaver's transfer list (M-12)`() {
        val t = scanned("noid")
        writer.answer("POST", "datatransfer.transfers.insert", Scripted(200, """{"overallTransferStatusCode":"new"}"""))
        val id = approve(t)
        assertThat(transfers.find(t, id)!!.googleTransferId).isNull()
        val target = googleIdOf(t, colleague(t))
        writer.answer("GET", "datatransfer.transfers.list", Scripted(200, """{"dataTransfers":[{"id":"T5","newOwnerUserId":"$target","requestTime":"${Instant.now()}","overallTransferStatusCode":"inProgress"}]}"""))
        executorAt(Clock.offset(Clock.systemUTC(), Duration.ofMinutes(6))).refreshTransfers(tenants.find(t)!!)
        transfers.find(t, id)!!.let { assertThat(it.status).isEqualTo(TransferStatus.IN_PROGRESS); assertThat(it.googleTransferId).isEqualTo("T5") }
    }

    @Test
    fun `a refusal from Google is said as refused, with its reason, never as nothing asked (I-2)`() {
        val t = scanned("refused")
        writer.answer("POST", "datatransfer.transfers.insert", Scripted(400, """{"error":{"code":400,"message":"Destination user does not have enough storage"}}"""))
        val id = approve(t)
        val v = service.views(tenants.find(t)!!, listOf(id))[id]!!
        assertThat(v.shown).isEqualTo(TransferStatus.REFUSED)
        assertThat(v.reason).isEqualTo("HTTP_400")
        assertThat(service.leaverTransfer(tenants.find(t)!!, leaver(t))!!.offer).describedAs("final: it can be approved again").isTrue()
    }

    @Test
    fun `a row whose own update was lost is rebuilt from the evidence on the next read (M-2)`() {
        val t = scanned("lost")
        val id = approve(t)
        jdbc.sql("update data_transfer set status = 'WAITING', action_id = null, google_transfer_id = null, next_check_at = null where tenant_id = ?").param(t).update()
        assertThat(service.options(tenants.find(t)!!, leaver(t)).unavailable).isEqualTo(DataTransferService.IN_PROGRESS)
        executorAt(Clock.offset(Clock.systemUTC(), Duration.ofMinutes(1))).refreshTransfers(tenants.find(t)!!)
        transfers.find(t, id)!!.let {
            assertThat(it.actionId).isEqualTo(actions.latestForProposal(t, id)!!.id)
            assertThat(it.googleTransferId).isEqualTo("T-${googleIdOf(t, leaver(t))}")
            assertThat(it.status).describedAs("rebuilt, then read on the same round").isEqualTo(TransferStatus.COMPLETED)
        }
    }

    @Test
    fun `a claim the reaper took while the run was alive sends nothing (M-7)`() {
        val t = scanned("lostclaim")
        writer.onCall = { call ->
            if (call.endpoint == "datatransfer.transfers.list") {
                jdbc.sql("update action_evidence set outcome = 'UNKNOWN_OUTCOME', reason = 'CLAIM_TIMED_OUT', finished_at = now() where tenant_id = ? and outcome = 'RUNNING'").param(t).update()
            }
        }
        val id = approve(t)
        assertThat(writer.writes).describedAs("the insert is never sent on a lost claim").isEmpty()
        assertThat(actions.latestForProposal(t, id)!!.reason).isEqualTo("CLAIM_TIMED_OUT")
    }

    @Test
    fun `a reaped claim is settled from the transfer list like any unknown request (M-12)`() {
        val t = scanned("reaped")
        val tenant = tenants.find(t)!!
        writer.answer("POST", "datatransfer.transfers.insert", Scripted(502, "{}"))
        val id = approve(t)
        jdbc.sql("update action_evidence set reason = 'CLAIM_TIMED_OUT' where tenant_id = ? and proposal_id = ?").params(t, id).update()
        assertThat(executorAt(Clock.offset(Clock.systemUTC(), Duration.ofMinutes(11))).settleUnknownTransfers(tenant)).isOne()
        assertThat(transfers.find(t, id)!!.status).isEqualTo(TransferStatus.NOT_LISTED)
    }

    @Test
    fun `an approval lives two days, not fourteen (M-11)`() {
        val t = scanned("life", OAuthScopes.SENSITIVE)
        val id = approve(t)
        val p = proposals.find(t, id)!!
        assertThat(Duration.between(p.decidedAt, p.expiresAt)).isEqualTo(DataTransferRules.APPROVAL_LIFETIME)
        assertThat(service.views(tenants.find(t)!!, listOf(id))[id]!!.proposal!!.expiresAt).isEqualTo(p.expiresAt)
    }

    @Test
    fun `without the scope the transfer waits for it and nothing reaches Google`() {
        val t = scanned("noscope", OAuthScopes.SENSITIVE)
        writer.reset()
        val r = service.request(tenants.find(t)!!, leaver(t), colleague(t), false, by(t)) as ApproveOutcome.Approved
        assertThat(r.needsGrant).isTrue()
        assertThat(writer.calls).isEmpty()
        assertThat(proposals.find(t, r.proposalId)!!.holdReason).isEqualTo(HoldReason.SCOPE_REQUIRED)
        assertThat(transfers.find(t, r.proposalId)!!.status).isEqualTo(TransferStatus.WAITING)
        // The grant arrives: the held transfer runs.
        credentials.save(t, "admin@dt-noscope.test", "refresh-noscope", withScope)
        executor.runPending(t)
        assertThat(writer.writes.map { it.endpoint }).containsExactly("datatransfer.transfers.insert")
    }

    @Test
    fun `a leaver no longer suspended, or a recipient now suspended, when looked at is skipped with nothing sent`() {
        val t = scanned("fresh")
        writer.answer("GET", "directory.users.get", Scripted(200, """{"id":"x","primaryEmail":"bs-suspended-0@fixture.example","suspended":false}"""))
        val a = approve(t)
        assertThat(actions.latestForProposal(t, a)!!.let { it.outcome to it.reason }).isEqualTo(ActionOutcome.SKIPPED_CHANGED to "SOURCE_NOT_SUSPENDED")
        assertThat(writer.writes).isEmpty()
        assertThat(transfers.find(t, a)!!.status).isEqualTo(TransferStatus.NOT_SENT)

        writer.reset()
        writer.answer("GET", "directory.users.get",
            Scripted(200, """{"id":"x","primaryEmail":"bs-suspended-0@fixture.example","suspended":true}"""),
            Scripted(200, """{"id":"y","primaryEmail":"bs-active-0@fixture.example","suspended":false,"archived":true}"""))
        val b = approve(t)
        assertThat(actions.latestForProposal(t, b)!!.reason).isEqualTo("RECIPIENT_NOT_ACTIVE")
        assertThat(actions.latestForProposal(t, b)!!.moreCalls.map { it.endpoint }).containsExactly("directory.users.get")
        assertThat(writer.writes).isEmpty()
    }

    @Test
    fun `a transfer already under way at Google stops a second one, and Drive missing from the applications fails cleanly`() {
        val t = scanned("busy")
        writer.answer("GET", "datatransfer.transfers.list", Scripted(200, """{"dataTransfers":[{"id":"z","overallTransferStatusCode":"inProgress"}]}"""))
        val a = approve(t)
        assertThat(actions.latestForProposal(t, a)!!.let { it.outcome to it.reason }).isEqualTo(ActionOutcome.SKIPPED_CHANGED to "TRANSFER_IN_PROGRESS")
        writer.answer("GET", "datatransfer.applications.list", Scripted(200, """{"applications":[{"id":"810260081642"}]}"""))
        val b = approve(t)
        assertThat(actions.latestForProposal(t, b)!!.let { it.outcome to it.reason }).isEqualTo(ActionOutcome.FAILED to "DRIVE_NOT_TRANSFERABLE")
        assertThat(writer.writes).isEmpty()
    }

    @Test
    fun `an unknown request is never sent again, and Google's transfer list settles it either way`() {
        val t = scanned("unknown")
        val tenant = tenants.find(t)!!
        writer.answer("POST", "datatransfer.transfers.insert", Scripted(502, "{}"))
        val id = approve(t)
        assertThat(actions.latestForProposal(t, id)!!.outcome).isEqualTo(ActionOutcome.UNKNOWN_OUTCOME)
        assertThat(proposals.find(t, id)!!.holdReason).isEqualTo(HoldReason.UNKNOWN_OUTCOME)
        assertThat(transfers.find(t, id)!!.status).isEqualTo(TransferStatus.UNCONFIRMED)
        writer.reset()
        executor.runPending(t)
        assertThat(executor.settleUnknownTransfers(tenant)).describedAs("too soon to read the list").isZero()
        assertThat(writer.calls).describedAs("never re-sent").isEmpty()
        assertThat(service.request(tenant, leaver(t), colleague(t), false, by(t)))
            .describedAs("no second transfer while this one is unconfirmed").isEqualTo(ApproveOutcome.Refused(DataTransferService.IN_PROGRESS))

        // A scan does not settle it (it measures nothing a transfer changes).
        orchestrator.runNow(t, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        assertThat(proposals.find(t, id)!!.holdReason).isEqualTo(HoldReason.UNKNOWN_OUTCOME)

        val target = googleIdOf(t, colleague(t))
        writer.answer("GET", "datatransfer.transfers.list", Scripted(200, """{"dataTransfers":[{"id":"T9","newOwnerUserId":"$target","requestTime":"${Instant.now()}","overallTransferStatusCode":"inProgress"}]}"""))
        assertThat(executorAt(Clock.offset(Clock.systemUTC(), Duration.ofMinutes(11))).settleUnknownTransfers(tenant)).isOne()
        assertThat(writer.writes).isEmpty()
        val a = actions.latestForProposal(t, id)!!
        assertThat(a.outcome to a.reason).isEqualTo(ActionOutcome.DONE to DataTransferRules.SETTLED_BY_TRANSFER_LIST)
        assertThat(a.write?.status).describedAs("Google's 502 stays as recorded").isEqualTo(502)
        assertThat(a.moreCalls.last().endpoint).isEqualTo("datatransfer.transfers.list")
        assertThat(proposals.find(t, id)!!.state).isEqualTo(ProposalState.EXECUTED)
        transfers.find(t, id)!!.let { assertThat(it.status).isEqualTo(TransferStatus.IN_PROGRESS); assertThat(it.googleTransferId).isEqualTo("T9") }
    }

    @Test
    fun `an unknown request the list does not show is settled as not listed, so it can be approved again`() {
        val t = scanned("unknown-none")
        val tenant = tenants.find(t)!!
        writer.answer("POST", "datatransfer.transfers.insert", Scripted(null, null, com.licencereclaim.agent.Transport.MAY_HAVE_BEEN_SENT))
        val id = approve(t)
        writer.answer("GET", "datatransfer.transfers.list", Scripted(200, """{"dataTransfers":[],"nextPageToken":"more"}"""))
        assertThat(executorAt(Clock.offset(Clock.systemUTC(), Duration.ofMinutes(11))).settleUnknownTransfers(tenant)).describedAs("more pages prove nothing").isZero()
        assertThat(executorAt(Clock.offset(Clock.systemUTC(), Duration.ofMinutes(11))).settleUnknownTransfers(tenant)).describedAs("the fake's empty list").isOne()
        assertThat(actions.latestForProposal(t, id)!!.let { it.outcome to it.reason }).isEqualTo(ActionOutcome.FAILED to "UNKNOWN_OUTCOME_UNSETTLED")
        assertThat(proposals.find(t, id)!!.state).isEqualTo(ProposalState.FAILED)
        assertThat(transfers.find(t, id)!!.status).isEqualTo(TransferStatus.NOT_LISTED)
        assertThat(service.request(tenant, leaver(t), colleague(t), false, by(t))).isInstanceOf(ApproveOutcome.Approved::class.java)
    }

    @Test
    fun `the approval refuses an active leaver, a suspended or same recipient, a second transfer, and the generic approve and email paths`() {
        val t = scanned("refuse")
        val tenant = tenants.find(t)!!
        writer.answer("POST", "datatransfer.transfers.insert", Scripted(200, """{"id":"T1","overallTransferStatusCode":"inProgress"}"""))
        assertThat(service.request(tenant, colleague(t), leaver(t), false, by(t))).isEqualTo(ApproveOutcome.Refused(DataTransferService.NOT_A_LEAVER))
        assertThat(service.request(tenant, leaver(t), seatIdByEmailPrefix(t, "bs-suspended-1@"), false, by(t)))
            .isEqualTo(ApproveOutcome.Refused(DataTransferService.RECIPIENT_NOT_ELIGIBLE))
        assertThat(service.request(tenant, leaver(t), leaver(t), false, by(t))).isEqualTo(ApproveOutcome.Refused(DataTransferService.RECIPIENT_NOT_ELIGIBLE))
        assertThat(service.request(tenant, leaver(t), colleague(t), false, "someone-else@x.test"))
            .describedAs("a replaced admin").isEqualTo(ApproveOutcome.Refused(ProposalDecisionService.SIGN_IN_AGAIN))
        val id = approve(t)
        assertThat(service.request(tenant, leaver(t), seatIdByEmailPrefix(t, "bs-active-1@"), false, by(t)))
            .describedAs("the first is in progress").isEqualTo(ApproveOutcome.Refused(DataTransferService.IN_PROGRESS))
        assertThat(service.options(tenant, leaver(t)).unavailable).isEqualTo(DataTransferService.IN_PROGRESS)
        assertThat(decisions.approve(tenant, id, by(t))).isEqualTo(ApproveOutcome.Refused(ProposalDecisionService.NOT_APPROVABLE))
        assertThat(decisions.approve(tenant, id, by(t), DecisionChannel.SIGNED_LINK)).isEqualTo(ApproveOutcome.Refused(ProposalDecisionService.NOT_APPROVABLE))
        assertThat(decisions.approveAll(tenant, listOf(id), by(t))!!.refused.map { it.second }).containsExactly(ProposalDecisionService.NOT_APPROVABLE)
        assertThat(proposals.page(t, ProposalState.EXECUTED, Instant.now(), FixtureDomain.TODAY, 0, 50).map { it.id })
            .describedAs("never listed as a proposal card").doesNotContain(id)
    }

    @Test
    fun `options list the active accounts but the leaver, and say who needs a grant`() {
        val t = scanned("options", OAuthScopes.SENSITIVE)
        val o = service.options(tenants.find(t)!!, leaver(t))
        assertThat(o.unavailable).isNull()
        assertThat(o.needsGrant).isTrue()
        val emails = o.recipients.map { it.email }
        assertThat(emails).contains(emailOf(t, colleague(t))).doesNotContain(emailOf(t, leaver(t)))
        assertThat(emails).noneMatch { it.startsWith("bs-suspended-") }
        assertThat(service.options(tenants.find(t)!!, colleague(t)).unavailable).isEqualTo(DataTransferService.NOT_A_LEAVER)
        assertThat(service.options(tenants.find(t)!!, UUID.randomUUID()).unavailable).isEqualTo(DataTransferService.NOT_FOUND)
    }

    @Test
    fun `a waiting transfer can be withdrawn, and an admin who replaces the approver gets it skipped, not handed back`() {
        val t = scanned("withdraw", OAuthScopes.SENSITIVE)
        val tenant = tenants.find(t)!!
        val id = approve(t)
        assertThat(decisions.decide(tenant, id, ProposalDecision.DECLINE, null, 0, false, by(t))).isEqualTo(ProposalOutcome.Done)
        assertThat(service.views(tenant, listOf(id))[id]!!.shown).isEqualTo(TransferStatus.NOT_SENT)
        val second = approve(t)
        jobs.inTenantLock(t) { proposals.returnApprovalsOfReplacedAdmin(t, "new-admin@x.test", Instant.now()) }
        assertThat(proposals.find(t, second)!!.state).isEqualTo(ProposalState.SKIPPED_CHANGED)
        assertThat(writer.writes).isEmpty()
    }

    @Test
    fun `the poller reads a due status and settles an unknown request through its round, and hands its round to its own thread (I-1, M-12)`() {
        val t = scanned("poller")
        val id = approve(t)
        writer.answer("POST", "datatransfer.transfers.insert", Scripted(502, "{}"))
        val t2 = scanned("poller-2")
        val unknown = (service.request(tenants.find(t2)!!, leaver(t2), colleague(t2), false, by(t2)) as ApproveOutcome.Approved).proposalId
        val clock = Clock.offset(Clock.systemUTC(), Duration.ofMinutes(15))
        val later = DataTransferPoller(agentProps, gates, transfers, actions, tenants, executorAt(clock), clock)
        writer.reset()
        assertThat(later.runDue()).isEqualTo(2)
        assertThat(transfers.find(t, id)!!.status).describedAs("the fake's default answer").isEqualTo(TransferStatus.COMPLETED)
        assertThat(transfers.find(t2, unknown)!!.status).describedAs("the fake's empty list").isEqualTo(TransferStatus.NOT_LISTED)
        assertThat(writer.writes).isEmpty()
        assertThat(later.runDue(budget = Duration.ZERO)).describedAs("a spent budget starts no read").isZero()

        // The scheduled entry point returns at once and never doubles a round.
        val gate = java.util.concurrent.CountDownLatch(1)
        writer.onCall = { gate.await(5, java.util.concurrent.TimeUnit.SECONDS) }
        jdbc.sql("update data_transfer set status = 'IN_PROGRESS', next_check_at = now() - interval '1 minute', finished_at = null where tenant_id = ?").param(t).update()
        assertThat(later.submitRound()).isTrue()
        assertThat(later.submitRound()).describedAs("a round is still running").isFalse()
        gate.countDown()
        val until = System.nanoTime() + 5_000_000_000
        while (later.polling && System.nanoTime() < until) Thread.sleep(20)
        assertThat(later.polling).isFalse()
        later.stop()
    }

    @Test
    fun `a release of a leaver whose transfer is not over waits for it, and a transfer never blocks undoing a suspension (M-8)`() {
        val t = scanned("order")
        writer.answer("POST", "datatransfer.transfers.insert", Scripted(200, """{"id":"T8","overallTransferStatusCode":"inProgress"}"""))
        approve(t)
        val seat = leaver(t)
        val tenant = tenants.find(t)!!
        assertThat(service.unfinishedSeats(tenant, setOf(seat))).containsExactly(seat)
        assertThat(actions.laterActionOnSeat(t, seat, Instant.EPOCH, UUID.randomUUID())).describedAs("a transfer is not an action on the account").isFalse()
        val release = proposals.open(t, Instant.now(), FixtureDomain.TODAY).first { it.subjectId == seat && it.kind == ProposalKind.RELEASE_LICENCE }
        writer.reset()
        assertThat(decisions.approve(tenant, release.id, by(t))).isInstanceOf(ApproveOutcome.Approved::class.java)
        assertThat(proposals.find(t, release.id)!!.holdReason).isEqualTo(HoldReason.TRANSFER_UNFINISHED)
        assertThat(writer.writes).describedAs("the licence stays while the transfer runs").isEmpty()
        jdbc.sql("update data_transfer set status = 'COMPLETED', next_check_at = null where tenant_id = ?").param(t).update()
        executor.runPending(t)
        assertThat(writer.writes.map { it.endpoint }).containsExactly("licensing.licenseAssignments.delete")
    }

    private fun ageTransfers(t: UUID, days: Long) {
        jdbc.sql("update data_transfer set created_at = created_at - make_interval(days => ?), requested_at = requested_at - make_interval(days => ?) where tenant_id = ?")
            .params(days.toInt(), days.toInt(), t).update()
    }

    private fun lapse(t: UUID) {
        jdbc.sql("update agent_proposal set expires_at = now() - interval '1 minute' where tenant_id = ? and kind = 'TRANSFER_DATA'").param(t).update()
    }

    @Test
    fun `a lapsed approval is expired where it is read, so a new transfer is accepted and the release is not held (R-2)`() {
        val t = scanned("lapse", OAuthScopes.SENSITIVE)
        val tenant = tenants.find(t)!!
        val first = approve(t)
        assertThat(service.options(tenant, leaver(t)).unavailable).isEqualTo(DataTransferService.IN_PROGRESS)
        lapse(t)
        assertThat(service.options(tenant, leaver(t)).unavailable).describedAs("expired at the read, no scan").isNull()
        assertThat(proposals.find(t, first)!!.state).isEqualTo(ProposalState.EXPIRED)
        val v = service.views(tenant, listOf(first))[first]!!
        assertThat(v.shown to v.reason).isEqualTo(TransferStatus.NOT_SENT to DataTransferService.LAPSED)
        assertThat(service.request(tenant, leaver(t), colleague(t), false, by(t))).isInstanceOf(ApproveOutcome.Approved::class.java)
    }

    @Test
    fun `the runner's sweep expires a lapsed approval within the minute, and a held release then runs (R-2)`() {
        val t = scanned("lapse-runner", OAuthScopes.SENSITIVE)
        val tenant = tenants.find(t)!!
        val id = approve(t)
        val release = proposals.open(t, Instant.now(), FixtureDomain.TODAY).first { it.subjectId == leaver(t) && it.kind == ProposalKind.RELEASE_LICENCE }
        writer.reset()
        decisions.approve(tenant, release.id, by(t))
        assertThat(proposals.find(t, release.id)!!.holdReason).isEqualTo(HoldReason.TRANSFER_UNFINISHED)
        lapse(t)
        runner.runDue()
        assertThat(proposals.find(t, id)!!.state).isEqualTo(ProposalState.EXPIRED)
        assertThat(writer.writes.map { it.endpoint }).describedAs("the held release ran once the lapsed transfer was gone").containsExactly("licensing.licenseAssignments.delete")
        assertThat(writer.calls.none { it.endpoint.startsWith("datatransfer.") }).describedAs("nothing was sent for the lapsed transfer").isTrue()
    }

    @Test
    fun `a transfer with no word from Google for 14 days is closed unresolved, frees the leaver and lifts the hold (R-1)`() {
        val t = scanned("stale")
        val tenant = tenants.find(t)!!
        writer.answer("POST", "datatransfer.transfers.insert", Scripted(200, """{"id":"T3","overallTransferStatusCode":"inProgress"}"""))
        val id = approve(t)
        val release = proposals.open(t, Instant.now(), FixtureDomain.TODAY).first { it.subjectId == leaver(t) && it.kind == ProposalKind.RELEASE_LICENCE }
        decisions.approve(tenant, release.id, by(t))
        assertThat(proposals.find(t, release.id)!!.holdReason).isEqualTo(HoldReason.TRANSFER_UNFINISHED)
        ageTransfers(t, 15)
        assertThat(service.options(tenant, leaver(t)).unavailable).describedAs("bounded by age before it is closed").isNull()
        assertThat(executor.closeStaleTransfers(tenant)).isOne()
        transfers.find(t, id)!!.let { assertThat(it.status).isEqualTo(TransferStatus.UNRESOLVED); assertThat(it.nextCheckAt).isNull() }
        assertThat(proposals.find(t, id)!!.state).describedAs("Google accepted it; that stays").isEqualTo(ProposalState.EXECUTED)
        assertThat(service.unresolvedSeats(tenant, setOf(leaver(t)))).containsExactly(leaver(t))
        writer.reset()
        executor.runPending(t)
        assertThat(writer.writes.map { it.endpoint }).describedAs("the hold lifted").containsExactly("licensing.licenseAssignments.delete")
    }

    @Test
    fun `an unconfirmed request the list never settles is closed unresolved after 14 days and never read for again (R-1)`() {
        val t = scanned("stale-unknown")
        val tenant = tenants.find(t)!!
        writer.answer("POST", "datatransfer.transfers.insert", Scripted(502, "{}"))
        val id = approve(t)
        ageTransfers(t, 15)
        writer.answer("GET", "datatransfer.transfers.list", Scripted(200, """{"dataTransfers":[],"nextPageToken":"more"}"""))
        executorAt(Clock.offset(Clock.systemUTC(), Duration.ofMinutes(11))).settleUnknownTransfers(tenant)
        assertThat(executor.closeStaleTransfers(tenant)).isOne()
        assertThat(transfers.find(t, id)!!.status).isEqualTo(TransferStatus.UNRESOLVED)
        assertThat(proposals.find(t, id)!!.state).describedAs("its key is free").isEqualTo(ProposalState.FAILED)
        writer.reset()
        assertThat(executorAt(Clock.offset(Clock.systemUTC(), Duration.ofMinutes(30))).settleUnknownTransfers(tenant)).isZero()
        assertThat(writer.calls).describedAs("never read for again").isEmpty()
        assertThat(service.request(tenant, leaver(t), colleague(t), false, by(t))).isInstanceOf(ApproveOutcome.Approved::class.java)
    }

    @Test
    fun `a transfer under way whose permission was withdrawn offers the grant (R-1)`() {
        val t = scanned("regrant")
        writer.answer("POST", "datatransfer.transfers.insert", Scripted(200, """{"id":"T4","overallTransferStatusCode":"inProgress"}"""))
        val id = approve(t)
        credentials.save(t, "admin@dt-regrant.test", "refresh-regrant", OAuthScopes.SENSITIVE)
        assertThat(service.views(tenants.find(t)!!, listOf(id))[id]!!.needsGrant).isTrue()
    }

    @Test
    fun `a row left waiting by a withdrawn, lapsed or skipped approval is never closed unresolved (F-1, ruling 1104)`() {
        val t = scanned("stale-dead", OAuthScopes.SENSITIVE)
        val tenant = tenants.find(t)!!
        val withdrawn = approve(t)
        assertThat(decisions.decide(tenant, withdrawn, ProposalDecision.DECLINE, null, 0, false, by(t))).isEqualTo(ProposalOutcome.Done)
        val lapsed = approve(t)
        lapse(t)
        executor.expireLapsedTransfers(tenant)
        val skipped = approve(t)
        jdbc.sql("update agent_proposal set state = 'SKIPPED_CHANGED' where id = ?").param(skipped).update()
        ageTransfers(t, 15)
        assertThat(transfers.tenantsWithStale(Instant.now().minus(DataTransferRules.UNRESOLVED_AFTER))).doesNotContain(t)
        assertThat(transfers.stale(t, Instant.now().minus(DataTransferRules.UNRESOLVED_AFTER))).isEmpty()
        assertThat(executor.closeStaleTransfers(tenant)).isZero()
        for (id in listOf(withdrawn, lapsed, skipped)) {
            assertThat(transfers.markUnresolved(t, id, Instant.now())).describedAs("never moved, even directly").isFalse()
            assertThat(transfers.find(t, id)!!.status).isEqualTo(TransferStatus.WAITING)
            assertThat(service.views(tenant, listOf(id))[id]!!.shown).describedAs("still says Not sent").isEqualTo(TransferStatus.NOT_SENT)
        }
    }
}
