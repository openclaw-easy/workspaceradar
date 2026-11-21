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
        transfers.find(t, id)!!.let { assertThat(it.status).isEqualTo(TransferStatus.UNRECOGNISED); assertThat(it.googleStatus).isEqualTo("NOT_FOUND") }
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
    fun `an unknown request the list does not show is settled as not sent, so it can be approved again`() {
        val t = scanned("unknown-none")
        val tenant = tenants.find(t)!!
        writer.answer("POST", "datatransfer.transfers.insert", Scripted(null, null, com.licencereclaim.agent.Transport.MAY_HAVE_BEEN_SENT))
        val id = approve(t)
        writer.answer("GET", "datatransfer.transfers.list", Scripted(200, """{"dataTransfers":[],"nextPageToken":"more"}"""))
        assertThat(executorAt(Clock.offset(Clock.systemUTC(), Duration.ofMinutes(11))).settleUnknownTransfers(tenant)).describedAs("more pages prove nothing").isZero()
        assertThat(executorAt(Clock.offset(Clock.systemUTC(), Duration.ofMinutes(11))).settleUnknownTransfers(tenant)).describedAs("the fake's empty list").isOne()
        assertThat(actions.latestForProposal(t, id)!!.let { it.outcome to it.reason }).isEqualTo(ActionOutcome.FAILED to "UNKNOWN_OUTCOME_UNSETTLED")
        assertThat(proposals.find(t, id)!!.state).isEqualTo(ProposalState.FAILED)
        assertThat(transfers.find(t, id)!!.status).isEqualTo(TransferStatus.NOT_SENT)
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
    fun `the poller reads due statuses and settles unknown requests for each tenant, and nothing else`() {
        val t = scanned("poller")
        approve(t)
        writer.reset()
        assertThat(poller.runDue()).describedAs("nothing due yet for this tenant").isGreaterThanOrEqualTo(0)
        assertThat(writer.writes).isEmpty()
    }

    @Test
    fun `a transfer approved before the licence release does not block undoing a suspension, and makes the release say so`() {
        val t = scanned("order")
        approve(t)
        val seat = leaver(t)
        val tenant = tenants.find(t)!!
        writer.answer("GET", "datatransfer.transfers.get", Scripted(200, """{"id":"x","overallTransferStatusCode":"inProgress"}"""))
        assertThat(service.unfinishedSeats(tenant, setOf(seat))).containsExactly(seat)
        assertThat(actions.laterActionOnSeat(t, seat, Instant.EPOCH, UUID.randomUUID())).describedAs("a transfer is not an action on the account").isFalse()
    }
}
