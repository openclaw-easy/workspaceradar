package com.licencereclaim.api

import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.agent.ActionExecutor
import com.licencereclaim.agent.ActionRunner
import com.licencereclaim.agent.ActionsTestBase
import com.licencereclaim.agent.ApproveOutcome
import com.licencereclaim.agent.AgentProperties
import com.licencereclaim.agent.DecisionChannel
import com.licencereclaim.agent.ProposalCandidate
import com.licencereclaim.agent.ProposalContexts
import com.licencereclaim.agent.ProposalDecisionService
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.agent.ProposalState
import com.licencereclaim.agent.Realisable
import com.licencereclaim.agent.SubjectType
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.billing.Entitlement
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.write.FakeGoogleWorkspaceWriter.Scripted
import com.licencereclaim.persistence.ActionRepository
import com.licencereclaim.persistence.AgentPreferenceRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.HygieneRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.task.SyncTaskExecutor
import org.springframework.http.MediaType
import org.springframework.test.util.AopTestUtils
import org.springframework.test.util.ReflectionTestUtils
import org.springframework.test.web.servlet.MockHttpServletRequestDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import org.springframework.transaction.support.TransactionSynchronizationManager

/** Approving, approve-all, undo and the action endpoints (agent spec §4.3, §4.4, §5), with actions on and Google's writes scripted. */
class ActionsApiTest : ActionsTestBase() {
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var props: AgentProperties
    @Autowired lateinit var proposalRepo: ProposalRepository
    @Autowired lateinit var findingRepo: FindingRepository
    @Autowired lateinit var prefs: AgentPreferenceRepository
    @Autowired lateinit var hygiene: HygieneRepository
    @Autowired lateinit var contexts: ProposalContexts
    @Autowired lateinit var runner: ActionRunner
    @Autowired lateinit var actionRepo: ActionRepository
    @Autowired lateinit var decisions: ProposalDecisionService

    private val base = "/api/v1/agent"

    private fun scanned(tag: String): Pair<UUID, UUID> {
        seedPrices()
        val tenant = tenants.create("C-actions-api-$tag", "actions-api-$tag.test")
        credentials.save(tenant.id, "Admin@agent.test", "refresh-$tag", listOf("scope"))
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        return tenant.id to job.id
    }

    private fun json(body: String): JsonNode = objectMapper.readTree(body)

    private fun MockHttpServletRequestDsl.admin(tenantId: UUID, email: String? = "admin@agent.test") {
        signedIn(tenantId)
        if (email != null) sessionAttr(OAuthController.ADMIN_EMAIL_ATTRIBUTE, email)
    }

    private fun getJson(tenantId: UUID, path: String): JsonNode =
        json(mockMvc.get(path) { admin(tenantId) }.andExpect { status { isOk() } }.andReturn().response.contentAsString)

    private fun allProposals(tenantId: UUID, state: String = "PROPOSED"): List<JsonNode> {
        val out = mutableListOf<JsonNode>()
        var page = 0
        while (true) {
            val rows = getJson(tenantId, "$base/proposals?state=$state&size=50&page=$page").toList()
            if (rows.isEmpty()) return out
            out += rows
            page++
        }
    }

    private fun decide(tenantId: UUID, id: Any, body: String) = mockMvc.post("$base/proposals/$id/decision") {
        admin(tenantId)
        contentType = MediaType.APPLICATION_JSON
        content = body
    }

    private fun releaseOf(tenantId: UUID, seatId: UUID): JsonNode =
        allProposals(tenantId).single { it["seatId"].asText() == seatId.toString() && it["kind"].asText() == "RELEASE_LICENCE" }

    @Test
    fun `the grant link with an expired session goes back to Connect, which says why, and a signed-in one goes to Google, never the SPA`() {
        val anon = mockMvc.get("/oauth2/grant?return=%2Fhome%3Fproposal%3Dp1").andReturn().response
        assertThat(anon.status).isEqualTo(302)
        assertThat(anon.redirectedUrl).isEqualTo("/?connect_error=invalid_state")
        assertThat(anon.forwardedUrl).isNull()

        val (tenantId, _) = scanned("grant")
        val signedIn = mockMvc.get("/oauth2/grant?return=%2Fhome%3Fproposal%3Dp1") { signedIn(tenantId) }.andReturn().response
        assertThat(signedIn.status).isEqualTo(302)
        assertThat(signedIn.redirectedUrl).startsWith("https://accounts.google.com/o/oauth2/v2/auth?")
            .contains("include_granted_scopes=true").contains("login_hint=")
    }

    @Test
    fun `approve runs the release and answers with the executed proposal and its action`() {
        val (t, _) = scanned("approve")
        val p = releaseOf(t, seatIdByEmailPrefix(t, "bs-dormant-0@"))
        val body = json(decide(t, p["id"].asText(), """{"decision":"APPROVE"}""").andExpect { status { isOk() } }.andReturn().response.contentAsString)
        assertThat(body["proposal"]["state"].asText()).isEqualTo("EXECUTED")
        assertThat(body["proposal"]["latestAction"]["outcome"].asText()).isEqualTo("DONE")
        assertThat(body["grantUrl"].isNull).isTrue()
        assertThat(writer.writes).hasSize(1)
        val one = getJson(t, "$base/proposals/${p["id"].asText()}")
        assertThat(one["state"].asText()).isEqualTo("EXECUTED")
        assertThat(one["decidedBy"].asText()).isEqualTo("admin@agent.test")
    }

    /**
     * The action thread must find the approval: approve, approve-all and undo commit it before
     * [ActionRunner.runSoon]. A stub runner, swapped into the real (proxied) service, records at
     * each hand-off whether a transaction is still open and what another connection can see.
     */
    @Test
    fun `approve, approve-all and undo commit the approval before handing it to the action thread`() {
        val (t, _) = scanned("commit")
        val first = releaseOf(t, seatIdByEmailPrefix(t, "bs-dormant-0@"))["id"].asText()
        val second = releaseOf(t, seatIdByEmailPrefix(t, "bs-dormant-2@"))["id"].asText()
        val seen = mutableListOf<Pair<Boolean, Int>>()
        val stub = object : ActionRunner(props, executor, proposalRepo, actionRepo, jobs, SyncTaskExecutor()) {
            override fun runSoon(tenantId: UUID) {
                // Another thread takes its own connection, so it sees only what is committed.
                val pool = Executors.newSingleThreadExecutor()
                val committed = try {
                    pool.submit<Int> {
                        jdbc.sql("select count(*) from agent_proposal where tenant_id = ? and state = 'APPROVED'").param(tenantId).query(Int::class.java).single()
                    }.get()
                } finally {
                    pool.shutdown()
                }
                seen += TransactionSynchronizationManager.isActualTransactionActive() to committed
            }
        }
        val target = AopTestUtils.getUltimateTargetObject<ProposalDecisionService>(decisions)
        val original = ReflectionTestUtils.getField(target, "runner")
        ReflectionTestUtils.setField(target, "runner", stub)
        try {
            decide(t, first, """{"decision":"APPROVE"}""").andExpect { status { isOk() } }
            executor.runPending(t)
            mockMvc.post("$base/proposals/approve-all") { admin(t); contentType = MediaType.APPLICATION_JSON; content = """{"ids":["$second"]}""" }
                .andExpect { status { isOk() } }
            executor.runPending(t)
            val done = getJson(t, "$base/actions?page=0&size=10").first { it["proposalId"].asText() == first }["id"].asText()
            writer.answer("GET", "licensing.licenseAssignments.get", Scripted(404, "{}"))
            mockMvc.post("$base/actions/$done/undo") { admin(t) }.andExpect { status { isOk() } }
        } finally {
            ReflectionTestUtils.setField(target, "runner", original)
        }
        assertThat(seen).describedAs("each hand-off: no transaction open, the one new approval already visible to another connection")
            .containsExactly(false to 1, false to 1, false to 1)
    }

    private fun decisionService(entitlement: Entitlement) = ProposalDecisionService(
        props, jobs, proposalRepo, findingRepo, prefs, seats, results, contexts, entitlement, runner, actionRepo, executor, credentials,
    )

    /** The test contexts run with billing off, so the Spring Entitlement says everyone is paid: the free tenant is a service built with one that does not. */
    @Test
    fun `on a free tenant approve and approve-all change nothing and reach Google not at all`() {
        val (t, _) = scanned("free")
        val tenant = tenants.find(t)!!
        val free = decisionService { false }
        val p = releaseOf(t, seatIdByEmailPrefix(t, "bs-dormant-0@"))
        val id = UUID.fromString(p["id"].asText())

        assertThat(free.approve(tenant, id, "admin@agent.test")).isEqualTo(ApproveOutcome.PaidFeature)
        assertThat(free.approveAll(tenant, listOf(id), "admin@agent.test")).isNull()
        assertThat(proposalRepo.find(t, id)!!.state).isEqualTo(ProposalState.PROPOSED)
        assertThat(writer.calls).isEmpty()

        // The real reason comes first: a closed or unknown proposal is told so, not asked to pay.
        proposalRepo.decide(t, id, ProposalState.DECLINED, "a@x.test", DecisionChannel.APP, null, null, Instant.now())
        assertThat(free.approve(tenant, id, null)).isEqualTo(ApproveOutcome.Refused(ProposalDecisionService.ALREADY_DECIDED))
        assertThat(free.approve(tenant, UUID.randomUUID(), null)).isEqualTo(ApproveOutcome.NotFound)
    }

    @Test
    fun `approving a suspension without the scope answers the grant url, and the proposal waits`() {
        val (t, _) = scanned("grant")
        val seat = seatIdByEmailPrefix(t, "bs-dormant-1@")
        val p = allProposals(t).single { it["seatId"].asText() == seat.toString() && it["kind"].asText() == "SUSPEND_USER" }
        val body = json(decide(t, p["id"].asText(), """{"decision":"APPROVE"}""").andExpect { status { isOk() } }.andReturn().response.contentAsString)
        assertThat(body["proposal"]["state"].asText()).isEqualTo("APPROVED")
        assertThat(body["proposal"]["holdReason"].asText()).isEqualTo("SCOPE_REQUIRED")
        assertThat(body["grantUrl"].asText()).isEqualTo("/oauth2/grant?return=%2Fhome%3Fproposal%3D${p["id"].asText()}")
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `approve-all approves exactly the ids given, refuses what it cannot, and runs them in order`() {
        val (t, _) = scanned("all")
        val releaseRows = allProposals(t).filter { it["kind"].asText() == "RELEASE_LICENCE" }.take(3)
        val releases = releaseRows.map { it["id"].asText() }
        // The fixture raises no review of its own; one the admin cannot approve, only mark done.
        val now = Instant.now()
        val review = proposalRepo.insertAll(
            t,
            listOf(ProposalCandidate(ProposalKind.REVIEW, SubjectType.SEAT, seatIdByEmailPrefix(t, "bs-active-0@"), null, emptyList(), null, null, null, Realisable.NONE, "check", "https://admin.google.com/ac/users")),
            now, now.plus(Duration.ofDays(14)),
        ).single().toString()
        val body = json(mockMvc.post("$base/proposals/approve-all") {
            admin(t); contentType = MediaType.APPLICATION_JSON
            content = """{"ids":["${releases[0]}","${releases[1]}","$review","${UUID.randomUUID()}"]}"""
        }.andExpect { status { isOk() } }.andReturn().response.contentAsString)
        assertThat(body["approved"].map { it.asText() }).containsExactly(releases[0], releases[1])
        assertThat(body["refused"].map { it["id"].asText() to it["reason"].asText() }).contains(review to "NOT_APPROVABLE").anyMatch { it.second == "NOT_FOUND" }
        assertThat(body["grantUrl"].isNull).isTrue()
        assertThat(writer.writes).hasSize(2)
        assertThat(writer.writes.map { w -> releaseRows.indexOfFirst { w.requestJson.contains(it["primaryEmail"].asText()) } }).describedAs("run in the order listed").containsExactly(0, 1)
        assertThat(getJson(t, "$base/proposals/${releases[2]}")["state"].asText()).isEqualTo("PROPOSED")
        mockMvc.post("$base/proposals/approve-all") { admin(t); contentType = MediaType.APPLICATION_JSON; content = """{"ids":[]}""" }
            .andExpect { status { isBadRequest() }; jsonPath("$.error") { value("IDS_REQUIRED") } }
        val tooMany = (1..201).joinToString(",") { "\"${UUID.randomUUID()}\"" }
        mockMvc.post("$base/proposals/approve-all") { admin(t); contentType = MediaType.APPLICATION_JSON; content = """{"ids":[$tooMany]}""" }
            .andExpect { status { isBadRequest() }; jsonPath("$.error") { value("TOO_MANY_IDS") } }
    }

    @Test
    fun `approve-all with a suspension but no scope answers the grant url`() {
        val (t, _) = scanned("all-grant")
        val seat = seatIdByEmailPrefix(t, "bs-dormant-1@")
        val p = allProposals(t).single { it["seatId"].asText() == seat.toString() && it["kind"].asText() == "SUSPEND_USER" }
        val body = json(mockMvc.post("$base/proposals/approve-all") {
            admin(t); contentType = MediaType.APPLICATION_JSON; content = """{"ids":["${p["id"].asText()}"]}"""
        }.andExpect { status { isOk() } }.andReturn().response.contentAsString)
        assertThat(body["approved"].map { it.asText() }).containsExactly(p["id"].asText())
        assertThat(body["grantUrl"].asText()).isEqualTo("/oauth2/grant?return=%2Fhome")
    }

    @Test
    fun `actions list newest first without the calls, one action carries them verbatim, another tenant's is 404`() {
        val (t, _) = scanned("list")
        val p = releaseOf(t, seatIdByEmailPrefix(t, "bs-dormant-0@"))
        decide(t, p["id"].asText(), """{"decision":"APPROVE"}""").andExpect { status { isOk() } }
        val list = getJson(t, "$base/actions?page=0&size=10")
        assertThat(list).hasSize(1)
        assertThat(list[0]["outcome"].asText()).isEqualTo("DONE")
        assertThat(list[0]["primaryEmail"].asText()).startsWith("bs-dormant-0@")
        assertThat(list[0]["skuName"].asText()).isNotBlank()
        assertThat(list[0]["monthlyMinor"].asLong()).isEqualTo(p["monthlyMinor"].asLong())
        assertThat(list[0]["undoable"].asBoolean()).isTrue()
        assertThat(list[0]["write"].isNull).isTrue()
        val one = getJson(t, "$base/actions/${list[0]["id"].asText()}")
        assertThat(one["write"]["verb"].asText()).isEqualTo("DELETE")
        assertThat(one["write"]["endpoint"].asText()).isEqualTo("licensing.licenseAssignments.delete")
        assertThat(one["write"]["request"]["skuId"].asText()).isEqualTo(p["skuId"].asText())
        assertThat(one["write"]["status"].asInt()).isEqualTo(200)
        assertThat(one["precheck"]["verb"].asText()).isEqualTo("GET")
        assertThat(one["approvedBy"].asText()).isEqualTo("admin@agent.test")
        val (other, _) = scanned("list-other")
        mockMvc.get("$base/actions/${list[0]["id"].asText()}") { admin(other) }.andExpect { status { isNotFound() } }
        mockMvc.get("$base/proposals/${p["id"].asText()}") { admin(other) }.andExpect { status { isNotFound() } }
        mockMvc.post("$base/actions/${list[0]["id"].asText()}/undo") { admin(other) }.andExpect { status { isNotFound() } }
    }

    @Test
    fun `undo re-assigns the licence as its own approved proposal, then the release is no longer undoable`() {
        val (t, _) = scanned("undo")
        val p = releaseOf(t, seatIdByEmailPrefix(t, "bs-dormant-0@"))
        decide(t, p["id"].asText(), """{"decision":"APPROVE"}""").andExpect { status { isOk() } }
        val actionId = getJson(t, "$base/actions?page=0&size=10")[0]["id"].asText()
        writer.answer("GET", "licensing.licenseAssignments.get", Scripted(404, "{}"))
        val body = json(mockMvc.post("$base/actions/$actionId/undo") { admin(t) }.andExpect { status { isOk() } }.andReturn().response.contentAsString)
        assertThat(body["proposal"]["kind"].asText()).isEqualTo("REASSIGN_LICENCE")
        assertThat(body["proposal"]["state"].asText()).isEqualTo("EXECUTED")
        assertThat(body["proposal"]["createdVia"].asText()).isEqualTo("ADMIN")
        assertThat(body["proposal"]["undoOfActionId"].asText()).isEqualTo(actionId)
        assertThat(body["proposal"]["explanation"].asText()).startsWith("Undo of a release you approved")
        assertThat(writer.writes.last().verb).isEqualTo("POST")
        assertThat(writer.writes.last().requestJson).contains(p["skuId"].asText())
        val list = getJson(t, "$base/actions?page=0&size=10")
        assertThat(list).hasSize(2)
        val release = list.first { it["id"].asText() == actionId }
        assertThat(release["undoable"].asBoolean()).isFalse()
        assertThat(release["undoneByActionId"].asText()).isEqualTo(list.first { it["kind"].asText() == "REASSIGN_LICENCE" }["id"].asText())
        assertThat(list.first { it["kind"].asText() == "REASSIGN_LICENCE" }["undoOfActionId"].asText()).isEqualTo(actionId)
        mockMvc.post("$base/actions/$actionId/undo") { admin(t) }.andExpect { status { isConflict() }; jsonPath("$.reason") { value("NOT_UNDOABLE") } }
    }

    @Test
    fun `an action that did not finish DONE is not undoable`() {
        val (t, _) = scanned("undo-failed")
        val p = releaseOf(t, seatIdByEmailPrefix(t, "bs-dormant-0@"))
        writer.answer("DELETE", "licensing.licenseAssignments.delete", Scripted(403, """{"error":{"code":403}}"""))
        decide(t, p["id"].asText(), """{"decision":"APPROVE"}""").andExpect { status { isOk() } }
        val action = getJson(t, "$base/actions?page=0&size=10")[0]
        assertThat(action["outcome"].asText()).isEqualTo("FAILED")
        assertThat(action["undoable"].asBoolean()).isFalse()
        mockMvc.post("$base/actions/${action["id"].asText()}/undo") { admin(t) }.andExpect { status { isConflict() }; jsonPath("$.reason") { value("NOT_UNDOABLE") } }
    }

    @Test
    fun `an action id that does not exist is 404`() {
        val (t, _) = scanned("undo-404")
        mockMvc.post("$base/actions/${UUID.randomUUID()}/undo") { admin(t) }.andExpect { status { isNotFound() } }
        mockMvc.get("$base/actions/${UUID.randomUUID()}") { admin(t) }.andExpect { status { isNotFound() } }
    }

    @Test
    fun `home lists what was done recently and whether suspending is possible`() {
        val (t, _) = scanned("home")
        val p = releaseOf(t, seatIdByEmailPrefix(t, "bs-dormant-0@"))
        decide(t, p["id"].asText(), """{"decision":"APPROVE"}""").andExpect { status { isOk() } }
        val home = getJson(t, "$base/home")
        assertThat(home["actionsEnabled"].asBoolean()).isTrue()
        assertThat(home["canSuspend"].asBoolean()).isFalse()
        assertThat(home["recentActions"]).hasSize(1)
        assertThat(home["recentActions"][0]["kind"].asText()).isEqualTo("RELEASE_LICENCE")
        assertThat(home["recentActions"][0]["write"].isNull).isTrue()
        assertThat(getJson(t, "$base/settings")["canSuspend"].asBoolean()).isFalse()
    }
}
