package com.licencereclaim.api

import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.agent.ActionRules
import com.licencereclaim.agent.ActionRunner
import com.licencereclaim.agent.ActionsTestBase
import com.licencereclaim.agent.ApproveOutcome
import com.licencereclaim.agent.ProposalDecisionService
import com.licencereclaim.auth.GoogleOAuthService
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.auth.PendingConnects
import com.licencereclaim.auth.TenantProvisioner
import com.licencereclaim.auth.TokenResponse
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.ActionRepository
import com.licencereclaim.persistence.AgentRoutineRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockHttpServletRequestDsl
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import java.io.ObjectStreamClass
import java.util.UUID

/**
 * What a session may still do once another admin's grant has replaced its admin's, and what a session may never reach:
 * another tenant's rows, or a deleted tenant.
 */
class ReplacedAdminTest : ActionsTestBase() {
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var routines: AgentRoutineRepository
    @Autowired lateinit var runner: ActionRunner
    @Autowired lateinit var findingRepo: FindingRepository
    @Autowired lateinit var actionRepo: ActionRepository

    @Autowired lateinit var decisions: ProposalDecisionService

    private val base = "/api/v1/agent"
    private val A = "alice@replaced.test"
    private val B = "bob@replaced.test"

    private val oauthMock: GoogleOAuthService = mock<GoogleOAuthService>().also { whenever(it.revokeToken(any())).thenReturn(true) }
    @Autowired lateinit var proposalRepo: ProposalRepository
    @Autowired lateinit var figures: com.licencereclaim.agent.OpenProposalFigures
    private val provisioner get() = TenantProvisioner(tenants, credentials, oauthMock, routines, runner, jobs, proposalRepo, figures)

    private fun token(customer: String, email: String, scopes: List<String>) =
        TokenResponse("access", "refresh-$email", customer, email, "replaced.test", scopes)

    private fun scanned(tag: String, scopes: List<String> = OAuthScopes.SENSITIVE): UUID {
        seedPrices()
        val t = tenants.create("C-$tag", "$tag.test")
        credentials.save(t.id, A, "refresh-a-$tag", scopes)
        orchestrator.runNow(t.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        return t.id
    }

    private fun json(s: String): JsonNode = objectMapper.readTree(s)
    private fun MockHttpServletRequestDsl.admin(t: UUID, email: String) {
        signedIn(t)
        sessionAttr(OAuthController.ADMIN_EMAIL_ATTRIBUTE, email)
    }

    private fun proposals(t: UUID, kind: String): List<JsonNode> {
        val out = mutableListOf<JsonNode>()
        var page = 0
        while (true) {
            val rows = json(mockMvc.get("$base/proposals?size=50&page=$page") { admin(t, A) }.andReturn().response.contentAsString).toList()
            if (rows.isEmpty()) return out.filter { it["kind"].asText() == kind }
            out += rows
            page++
        }
    }

    private fun approve(t: UUID, id: String, email: String) = mockMvc.post("$base/proposals/$id/decision") {
        admin(t, email); contentType = MediaType.APPLICATION_JSON; content = """{"decision":"APPROVE"}"""
    }.andReturn().response

    @Test
    fun `a replaced admin's live session cannot approve, undo, or approve-all on the new admin's grant`() {
        val t = scanned("disp-approve", OAuthScopes.WITH_ACTIONS)
        val done = approve(t, proposals(t, "RELEASE_LICENCE").first()["id"].asText(), A)
        assertThat(done.status).isEqualTo(200)
        val actionId = actionRepo.page(t, 0, 1).single().id
        writer.reset()
        val open = proposals(t, "SUSPEND_USER").first()["id"].asText()
        provisioner.provision(token("C-disp-approve", B, OAuthScopes.WITH_ACTIONS))
        assertThat(credentials.adminEmail(t)).isEqualTo(B)

        val refused = listOf(
            approve(t, open, A),
            mockMvc.post("$base/proposals/approve-all") { admin(t, A); contentType = MediaType.APPLICATION_JSON; content = """{"ids":["$open"]}""" }.andReturn().response,
            mockMvc.post("$base/actions/$actionId/undo") { admin(t, A) }.andReturn().response,
        )
        refused.forEach {
            assertThat(it.status).isEqualTo(409)
            assertThat(json(it.contentAsString)["reason"].asText()).isEqualTo("SIGN_IN_AGAIN")
        }
        assertThat(writer.calls).isEmpty()
        // The new admin's own session works.
        assertThat(approve(t, open, B).status).isEqualTo(200)
    }

    @Test
    fun `an admin whose email differs only in case is the same admin`() {
        val t = scanned("disp-case")
        assertThat(approve(t, proposals(t, "RELEASE_LICENCE").first()["id"].asText(), A.uppercase()).status).isEqualTo(200)
    }

    @Test
    fun `a replaced admin cannot delete the tenant, create a proposal, or change a routine, finding, preference or setting`() {
        val t = scanned("disp-writes")
        val row = proposals(t, "RELEASE_LICENCE").first()
        val seat = row["seatId"].asText()
        val finding = findingRepo.open(t).first().id
        provisioner.provision(token("C-disp-writes", B, OAuthScopes.SENSITIVE))

        fun json(path: String, body: String, verb: String = "PUT") = when (verb) {
            "POST" -> mockMvc.post(path) { admin(t, A); contentType = MediaType.APPLICATION_JSON; content = body }
            else -> mockMvc.put(path) { admin(t, A); contentType = MediaType.APPLICATION_JSON; content = body }
        }.andReturn().response
        val refused = linkedMapOf(
            "routine on" to json("$base/routines/WEEKLY_BRIEFING", """{"enabled":true}"""),
            "routine off" to json("$base/routines/WEEKLY_BRIEFING", """{"enabled":false}"""),
            "create" to json("$base/proposals", """{"seatId":"$seat","kind":"SUSPEND_USER"}""", "POST"),
            "decline" to json("$base/proposals/${row["id"].asText()}/decision", """{"decision":"DECLINE"}""", "POST"),
            "finding" to json("$base/findings/$finding/state", """{"state":"IGNORED"}"""),
            "preference" to json("$base/preferences", """{"kind":"IGNORE_SEAT","value":"$seat"}""", "POST"),
            "agent settings" to json("$base/settings", """{"namesInEmail":true}"""),
            "plan" to json("/api/v1/tenant/plan", """{"planType":"FLEXIBLE"}"""),
            "scan" to json("/api/v1/scans", "{}", "POST"),
            "billing portal" to json("/api/v1/billing/manage", "{}", "POST"),
            "disconnect" to mockMvc.delete("/api/v1/tenant") { admin(t, A) }.andReturn().response,
        )
        assertThat(refused.mapValues { it.value.status }).allSatisfy { _, status -> assertThat(status).isEqualTo(409) }
        assertThat(tenants.find(t)).describedAs("the domain is still connected").isNotNull()
        assertThat(routines.list(t)).isEmpty()
        assertThat(proposalRepo.find(t, UUID.fromString(row["id"].asText()))!!.state.name).isEqualTo("PROPOSED")
    }

    @Test
    fun `a replaced admin can still read, and sign out`() {
        val t = scanned("disp-read")
        provisioner.provision(token("C-disp-read", B, OAuthScopes.SENSITIVE))
        assertThat(mockMvc.get("$base/home") { admin(t, A) }.andReturn().response.status).isEqualTo(200)
        // The app's reload: the scan it asks for is refused, and it falls back on the latest one.
        assertThat(mockMvc.post("/api/v1/scans") { admin(t, A) }.andReturn().response.status).isEqualTo(409)
        val latest = mockMvc.get("/api/v1/scans") { admin(t, A) }.andReturn().response
        assertThat(latest.status).isEqualTo(200)
        assertThat(json(latest.contentAsString)["jobId"].asText()).isEqualTo(jobs.latestFinished(t)!!.id.toString())
        assertThat(mockMvc.post("/api/v1/session/logout") { admin(t, A) }.andReturn().response.status).isEqualTo(204)
    }

    @Test
    fun `a session with no admin email, and a tenant with no credential, pass the gate`() {
        val t = scanned("disp-none")
        assertThat(mockMvc.put("$base/settings") { signedIn(t); contentType = MediaType.APPLICATION_JSON; content = """{"namesInEmail":false}""" }.andReturn().response.status).isEqualTo(200)
        val bare = tenants.create("C-disp-bare", "disp-bare.test")
        assertThat(mockMvc.put("$base/settings") { admin(bare.id, A); contentType = MediaType.APPLICATION_JSON; content = """{"namesInEmail":false}""" }.andReturn().response.status).isEqualTo(200)
    }

    @Test
    fun `an approval the session passed the gate for is refused under the lock if the admin was replaced meanwhile`() {
        val t = scanned("disp-race", OAuthScopes.WITH_ACTIONS)
        val open = UUID.fromString(proposals(t, "SUSPEND_USER").first()["id"].asText())
        provisioner.provision(token("C-disp-race", B, OAuthScopes.WITH_ACTIONS))
        // What the request thread does after the gate let it through, the swap having landed between the two.
        val tenant = tenants.find(t)!!
        assertThat(decisions.approve(tenant, open, A)).isEqualTo(ApproveOutcome.Refused("SIGN_IN_AGAIN"))
        val all = decisions.approveAll(tenant, listOf(open), A)!!
        assertThat(all.approved).isEmpty()
        assertThat(all.refused).containsExactly(open to "SIGN_IN_AGAIN")
        assertThat(proposalRepo.find(t, open)!!.state.name).isEqualTo("PROPOSED")
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `a held approval returns to the new admin, and never runs on their grant`() {
        val t = scanned("held-other")
        val p = proposals(t, "SUSPEND_USER").first()["id"].asText()
        assertThat(json(approve(t, p, A).contentAsString)["proposal"]["holdReason"].asText()).isEqualTo("SCOPE_REQUIRED")
        provisioner.provision(token("C-held-other", B, OAuthScopes.SENSITIVE))
        val row = proposalRepo.find(t, UUID.fromString(p))!!
        assertThat(row.state.name).isEqualTo("PROPOSED")
        assertThat(listOf(row.decidedBy, row.decidedAt, row.decidedVia, row.holdReason)).containsOnlyNulls()
        provisioner.extendGrant(t, token("C-held-other", B, OAuthScopes.WITH_ACTIONS))
        runner.runDue()
        assertThat(writer.calls).isEmpty()
        assertThat(actionRepo.page(t, 0, 10)).isEmpty()
        // The new admin decides for themselves.
        assertThat(approve(t, p, B).status).isEqualTo(200)
        assertThat(writer.writes).hasSize(1)
        assertThat(actionRepo.page(t, 0, 10).single().approvedBy).isEqualTo(B)
    }

    /** An approved row is left at the figure it was approved at; back to open, it speaks to a new reader, so it says what is true now. */
    @Test
    fun `a returned release comes back with today's figure, not the one it was approved at`() {
        val t = scanned("held-figure")
        val p = UUID.fromString(proposals(t, "RELEASE_LICENCE").first()["id"].asText())
        jdbc.sql("update agent_proposal set state = 'APPROVED', decided_at = now(), decided_by = ?, decided_via = 'APP', hold_reason = 'RATE_LIMITED', monthly_minor = 1, explanation = 'the old figure' where id = ?")
            .params(A, p).update()
        provisioner.provision(token("C-held-figure", B, OAuthScopes.SENSITIVE))
        val row = proposalRepo.find(t, p)!!
        assertThat(row.state.name).isEqualTo("PROPOSED")
        assertThat(row.monthlyMinor).isGreaterThan(1)
        assertThat(row.explanation).doesNotContain("the old figure")
    }

    @Test
    fun `the same admin reconnecting keeps their own held approval, and it runs when the grant arrives`() {
        val t = scanned("held-same")
        val p = proposals(t, "SUSPEND_USER").first()["id"].asText()
        approve(t, p, A)
        provisioner.provision(token("C-held-same", A.uppercase(), OAuthScopes.SENSITIVE))
        assertThat(proposalRepo.find(t, UUID.fromString(p))!!.state.name).isEqualTo("APPROVED")
        provisioner.extendGrant(t, token("C-held-same", A, OAuthScopes.WITH_ACTIONS))
        assertThat(writer.writes).hasSize(1)
    }

    @Test
    fun `a replaced admin's held undo is withdrawn, not offered to the new admin, and its action stays undoable`() {
        val t = scanned("held-undo", OAuthScopes.WITH_ACTIONS)
        val p = proposals(t, "SUSPEND_USER").first()["id"].asText()
        approve(t, p, A)
        val action = actionRepo.latestForProposal(t, UUID.fromString(p))!!
        // Held for the rate: the undo is stored APPROVED and does not run.
        jdbc.sql("update oauth_credential set granted_scopes = ? where tenant_id = ?").params(OAuthScopes.SENSITIVE.toTypedArray(), t).update()
        val undo = json(mockMvc.post("$base/actions/${action.id}/undo") { admin(t, A) }.andReturn().response.contentAsString)["proposal"]
        assertThat(undo["holdReason"].asText()).isEqualTo("SCOPE_REQUIRED")
        provisioner.provision(token("C-held-undo", B, OAuthScopes.WITH_ACTIONS))
        assertThat(proposalRepo.find(t, UUID.fromString(undo["id"].asText()))!!.state.name).isEqualTo("SKIPPED_CHANGED")
        assertThat(proposalRepo.open(t, java.time.Instant.now(), FixtureDomain.TODAY).map { it.id.toString() }).doesNotContain(undo["id"].asText())
        assertThat(ActionRules.undoable(actionRepo.find(t, action.id)!!, actionRepo.laterActionBlocksUndo(t, action), java.time.Instant.now())).isTrue()
    }

    @Test
    fun `a running claim and an unknown outcome are not taken back when the admin changes`() {
        val t = scanned("held-unknown")
        val releases = proposals(t, "RELEASE_LICENCE")
        writer.answer("DELETE", "licensing.licenseAssignments.delete", com.licencereclaim.google.write.FakeGoogleWorkspaceWriter.Scripted(502, "{}"))
        approve(t, releases[0]["id"].asText(), A)
        val unknown = UUID.fromString(releases[0]["id"].asText())
        assertThat(proposalRepo.find(t, unknown)!!.holdReason?.name).isEqualTo("UNKNOWN_OUTCOME")
        provisioner.provision(token("C-held-unknown", B, OAuthScopes.SENSITIVE))
        assertThat(proposalRepo.find(t, unknown)!!.state.name).isEqualTo("APPROVED")
    }

    @Test
    fun `a held approval can be taken back before it runs, and says so in the proposal`() {
        val t = scanned("held-decline")
        val p = proposals(t, "SUSPEND_USER").first()["id"].asText()
        val approved = json(approve(t, p, A).contentAsString)["proposal"]
        assertThat(approved["withdrawable"].asBoolean()).isTrue()
        val r = mockMvc.post("$base/proposals/$p/decision") {
            admin(t, A); contentType = MediaType.APPLICATION_JSON; content = """{"decision":"DECLINE"}"""
        }.andReturn().response
        assertThat(r.status).isEqualTo(204)
        val after = json(mockMvc.get("$base/proposals/$p") { admin(t, A) }.andReturn().response.contentAsString)
        assertThat(after["state"].asText()).isEqualTo("DECLINED")
        assertThat(after["holdReason"].isNull).isTrue()
        assertThat(after["withdrawable"].asBoolean()).isFalse()
        provisioner.extendGrant(t, token("C-held-decline", A, OAuthScopes.WITH_ACTIONS))
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `an unknown outcome is not withdrawable and answers ALREADY_DECIDED`() {
        val t = scanned("held-nodecline")
        val p = proposals(t, "RELEASE_LICENCE").first()["id"].asText()
        writer.answer("DELETE", "licensing.licenseAssignments.delete", com.licencereclaim.google.write.FakeGoogleWorkspaceWriter.Scripted(502, "{}"))
        val approved = json(approve(t, p, A).contentAsString)["proposal"]
        assertThat(approved["withdrawable"].asBoolean()).isFalse()
        val r = mockMvc.post("$base/proposals/$p/decision") {
            admin(t, A); contentType = MediaType.APPLICATION_JSON; content = """{"decision":"DECLINE"}"""
        }.andReturn().response
        assertThat(r.status).isEqualTo(409)
    }

    @Test
    fun `leave this seat alone, sent through the API, stops a held approval from running later`() {
        val t = scanned("held-ignore")
        val row = proposals(t, "SUSPEND_USER").first()
        val p = row["id"].asText()
        approve(t, p, A)
        val pref = mockMvc.post("$base/preferences") {
            admin(t, A); contentType = MediaType.APPLICATION_JSON
            content = """{"kind":"IGNORE_SEAT","value":"${row["seatId"].asText()}","reason":"on parental leave"}"""
        }.andReturn().response
        assertThat(pref.status).isEqualTo(201)
        provisioner.extendGrant(t, token("C-held-ignore", A, OAuthScopes.WITH_ACTIONS))
        assertThat(writer.writes).isEmpty()
    }

    @Test
    fun `another tenant's session gets 404 on every id-bearing agent endpoint and changes nothing`() {
        val a = scanned("xa", OAuthScopes.WITH_ACTIONS)
        val b = scanned("xb", OAuthScopes.WITH_ACTIONS)
        val release = proposals(a, "RELEASE_LICENCE").first()
        val pid = release["id"].asText()
        val seat = release["seatId"].asText()
        val other = proposals(a, "SUSPEND_USER").first()["id"].asText()
        assertThat(approve(a, pid, A).status).isEqualTo(200)
        val aid = actionRepo.page(a, 0, 1).single().id
        val fid = findingRepo.open(a).first().id
        val job = jobs.latestFinished(a)!!.id
        val writesBefore = writer.calls.size

        fun MockHttpServletRequestDsl.bJson(body: String) { admin(b, A); contentType = MediaType.APPLICATION_JSON; content = body }
        val statuses = linkedMapOf(
            "home?jobId" to mockMvc.get("$base/home?jobId=$job") { admin(b, A) }.andReturn().response.status,
            "proposal" to mockMvc.get("$base/proposals/$other") { admin(b, A) }.andReturn().response.status,
            "approve" to mockMvc.post("$base/proposals/$other/decision") { bJson("""{"decision":"APPROVE"}""") }.andReturn().response.status,
            "decline" to mockMvc.post("$base/proposals/$other/decision") { bJson("""{"decision":"DECLINE"}""") }.andReturn().response.status,
            "snooze" to mockMvc.post("$base/proposals/$other/decision") { bJson("""{"decision":"SNOOZE"}""") }.andReturn().response.status,
            "action" to mockMvc.get("$base/actions/$aid") { admin(b, A) }.andReturn().response.status,
            "undo" to mockMvc.post("$base/actions/$aid/undo") { admin(b, A) }.andReturn().response.status,
            "finding" to mockMvc.put("$base/findings/$fid/state") { bJson("""{"state":"IGNORED"}""") }.andReturn().response.status,
            "create" to mockMvc.post("$base/proposals") { bJson("""{"seatId":"$seat","kind":"SUSPEND_USER"}""") }.andReturn().response.status,
        )
        assertThat(statuses.values).allMatch { it == 404 }
        val all = mockMvc.post("$base/proposals/approve-all") { bJson("""{"ids":["$other"]}""") }.andReturn().response
        assertThat(json(all.contentAsString)["approved"]).isEmpty()
        val pref = mockMvc.post("$base/preferences") { bJson("""{"kind":"IGNORE_SEAT","value":"$seat"}""") }.andReturn().response
        assertThat(pref.status).isEqualTo(400)
        assertThat(findingRepo.find(a, fid)!!.adminState.name).isEqualTo("OPEN")
        assertThat(writer.calls.size).isEqualTo(writesBefore)
        assertThat(mockMvc.get("$base/proposals/$other") { admin(a, A) }.andReturn().response.contentAsString).contains("\"state\":\"PROPOSED\"")
    }

    @Test
    fun `a session of a deleted tenant answers 401 on the agent and session endpoints`() {
        val t = scanned("gone", OAuthScopes.WITH_ACTIONS)
        val p = proposals(t, "RELEASE_LICENCE").first()["id"].asText()
        tenants.delete(t)
        assertThat(approve(t, p, A).status).isEqualTo(401)
        assertThat(mockMvc.get("$base/home") { admin(t, A) }.andReturn().response.status).isEqualTo(401)
        assertThat(mockMvc.get("/api/v1/session") { admin(t, A) }.andReturn().response.status).isEqualTo(401)
        assertThat(mockMvc.delete("$base/preferences/${UUID.randomUUID()}") { admin(t, A) }.andReturn().response.status).isEqualTo(401)
    }

    @Test
    fun `every session attribute class has a pinned serialVersionUID`() {
        val classes = listOf(
            PendingConnects::class.java, Class.forName("com.licencereclaim.auth.PendingConnects\$Pending"),
            OAuthController.GrantMarks::class.java, OAuthController.GrantMark::class.java, OAuthController.FunnelMark::class.java,
        )
        assertThat(classes.map { ObjectStreamClass.lookup(it)?.serialVersionUID }).containsOnly(1L)
    }
}
