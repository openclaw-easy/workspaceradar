package com.licencereclaim.agent

import com.licencereclaim.agent.DataTransferRules.TransferStatus
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.ActionRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.DataTransferRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Data transfer spec §6, the parity rule: with approvals on and `DATA_TRANSFER_ENABLED` unset (this is the plain actions context),
 * nothing about transfers is offered, stored, granted, run or read back, and every page reads as before: no `dataTransfer` on a
 * leaver, no `transfer` on an action. A transfer row left from when it was on is skipped with no Google call.
 */
class DataTransferOffTest : ActionsTestBase() {
    @Autowired lateinit var proposals: ProposalRepository
    @Autowired lateinit var actions: ActionRepository
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var transfers: DataTransferRepository
    @Autowired lateinit var service: DataTransferService
    @Autowired lateinit var poller: DataTransferPoller

    private fun scanned(tag: String): UUID {
        seedPrices()
        val tenant = tenants.create("C-dt-off-$tag", "dt-off-$tag.test")
        credentials.save(tenant.id, "admin@dt-off-$tag.test", "refresh-$tag", OAuthScopes.SENSITIVE + OAuthScopes.DATA_TRANSFER)
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        return tenant.id
    }

    @Test
    fun `off, nothing is offered or stored and the endpoints and the grant do not exist`() {
        val t = scanned("api")
        val tenant = tenants.find(t)!!
        val leaver = seatIdByEmailPrefix(t, "bs-suspended-0@")
        val colleague = seatIdByEmailPrefix(t, "bs-active-0@")
        assertThat(service.enabled(tenant)).isFalse()
        assertThat(service.options(tenant, leaver).unavailable).isEqualTo(DataTransferService.UNAVAILABLE)
        assertThat(service.request(tenant, leaver, colleague, false, "admin@dt-off-api.test")).isEqualTo(ApproveOutcome.Refused(ProposalDecisionService.ACTIONS_UNAVAILABLE))
        assertThat(jdbc.sql("select count(*) from data_transfer where tenant_id = ?").param(t).query(Int::class.java).single()).isZero()

        mockMvc.get("/api/v1/agent/transfers/options?seatId=$leaver") { signedIn(t) }.andExpect { status { isNotFound() } }
        mockMvc.post("/api/v1/agent/transfers") {
            signedIn(t); contentType = MediaType.APPLICATION_JSON
            content = """{"seatId":"$leaver","recipientSeatId":"$colleague","confirmed":true}"""
        }.andExpect { status { isNotFound() } }
        mockMvc.get("/oauth2/grant?feature=DATA_TRANSFER&return=%2Fpeople") {
            signedIn(t); sessionAttr(OAuthController.ADMIN_EMAIL_ATTRIBUTE, "admin@dt-off-api.test")
        }.andExpect { status { isNotFound() } }

        val job = jobs.latestFinished(t)!!.id
        val page = mockMvc.get("/api/v1/scans/$job/seats?size=50") { signedIn(t) }.andExpect { status { isOk() } }.andReturn().response.contentAsString
        assertThat(objectMapper.readTree(page)["leavers"].toList()).describedAs("the fixture has leavers").isNotEmpty()
        assertThat(page).describedAs("the page reads as before").doesNotContain("dataTransfer")
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `a transfer approved while it was on is skipped once it is off, and no status is read`() {
        val t = scanned("left")
        val tenant = tenants.find(t)!!
        val leaver = seatIdByEmailPrefix(t, "bs-suspended-0@")
        val now = Instant.now()
        val id = proposals.insertApprovedTransfer(
            t, ProposalCandidate(ProposalKind.TRANSFER_DATA, SubjectType.SEAT, leaver, null, emptyList(), null, null, null, Realisable.NONE, "x"),
            "admin@dt-off-left.test", now, now.plus(Duration.ofDays(14)),
        )!!
        transfers.insert(t, id, leaver, seatIdByEmailPrefix(t, "bs-active-0@"), false, now)
        writer.reset()
        executor.runPending(t)
        val a = actions.latestForProposal(t, id)!!
        assertThat(a.outcome to a.reason).isEqualTo(ActionOutcome.SKIPPED_CHANGED to "DATA_TRANSFER_OFF")
        assertThat(transfers.find(t, id)!!.status).isEqualTo(TransferStatus.NOT_SENT)
        // A transfer that was under way when the flag went off is not read either (M-12).
        jdbc.sql("update data_transfer set status = 'IN_PROGRESS', google_transfer_id = 'T1', next_check_at = now() - interval '1 minute' where tenant_id = ?").param(t).update()
        assertThat(executor.refreshTransfers(tenant)).isZero()
        assertThat(executor.settleUnknownTransfers(tenant)).isZero()
        assertThat(poller.runDue()).describedAs("N-9: off everywhere, the round reads nothing").isZero()
        assertThat(poller.submitRound()).isFalse()
        assertThat(writer.calls).describedAs("no Google call at all").isEmpty()
        val list = mockMvc.get("/api/v1/agent/actions") { signedIn(t) }.andExpect { status { isOk() } }.andReturn().response.contentAsString
        assertThat(objectMapper.readTree(list).single()["transfer"]).describedAs("no transfer shown while off").isNull()
    }
}
