package com.licencereclaim.api

import com.licencereclaim.agent.AgentScanHook
import com.licencereclaim.agent.GroupsOnTestBase
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.GroupsReadStatus
import com.licencereclaim.scan.ReclamationCalculator
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.get

/** Groups audit spec §5.1: the section's states, its rows, the leavers by address, the reviews, and what a grant would add. */
class GroupsAuditApiTest : GroupsOnTestBase() {
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var hook: AgentScanHook

    private fun get(t: java.util.UUID, job: java.util.UUID?) =
        mockMvc.get("/api/v1/security/groups${job?.let { "?jobId=$it" } ?: ""}") { signedIn(t) }.andReturn().response

    @Test
    fun `without a session 401, and a scan of another tenant 404`() {
        val (t, j) = runFixtureScan("groups-api-auth")
        assertThat(mockMvc.get("/api/v1/security/groups").andReturn().response.status).isEqualTo(401)
        val other = tenants.create("C-groups-other", "groups-other.test")
        assertThat(get(other.id, j).status).isEqualTo(404)
        assertThat(get(t, j).status).isEqualTo(200)
        // Spring wires the stage: the scan itself stored a row, NOT_GRANTED without a groups scope, and asked Google nothing.
        assertThat(jdbc.sql("select list_status from groups_audit_scan where tenant_id = ? and scan_job_id = ?").params(t, j).query(String::class.java).single())
            .isEqualTo("NOT_GRANTED")
    }

    @Test
    fun `no groups scope is the offer, worded about Google's view-and-manage, with the grant`() {
        val (t, j) = runFixtureScan("groups-api-offer")
        val body = objectMapper.readTree(get(t, j).contentAsString)
        assertThat(body["state"].asText()).isEqualTo("OFFER")
        assertThat(body["message"].asText()).contains("view and manage").contains("only reads them and changes nothing")
        assertThat(body["grantUrl"].asText()).isEqualTo("/oauth2/grant?feature=GROUPS_READ&return=%2Fsecurity%3Fgrant%3DGROUPS_READ%23groups")
        assertThat(body["missingScopes"]).hasSize(2)
    }

    @Test
    fun `the scope held and no row yet is waiting, never none`() {
        val (t, j) = runFixtureScan("groups-api-wait")
        credentials.save(t, "admin@groups.test", "refresh", OAuthScopes.SENSITIVE + OAuthScopes.GROUPS_READ)
        val body = objectMapper.readTree(get(t, j).contentAsString)
        assertThat(body["state"].asText()).isEqualTo("WAITING")
        assertThat(body["groups"]).isEmpty()
        assertThat(body["grantUrl"].isNull).isTrue()
    }

    @Test
    fun `a read lists the groups, problems first, leavers by address, and the open reviews by kind`() {
        val (t, j) = runFixtureScan("groups-api-read")
        credentials.save(t, "admin@groups.test", "refresh", OAuthScopes.SENSITIVE + OAuthScopes.GROUPS_READ)
        val leaver = ReclamationCalculator.seatIdFor(t, "bs-suspended-0")
        seedGroups(t, j, listOf(openGroup("quiet@fixture.example").copy(whoCanJoin = "INVITED_CAN_JOIN"), leaverGroup("old@fixture.example", leaver), openGroup()))
        hook.afterScan(t, jobs.find(t, j)!!)
        val body = objectMapper.readTree(get(t, j).contentAsString)
        assertThat(body["state"].asText()).isEqualTo("READ")
        assertThat(body["groups"].map { it["email"].asText() }).containsExactly("open@fixture.example", "old@fixture.example", "quiet@fixture.example")
        val old = body["groups"][1]
        assertThat(old["ownedByLeavers"].asBoolean()).isTrue()
        assertThat(old["leavers"].map { it.asText() }).containsExactly("bs-suspended-0@fixture.example")
        assertThat(body["reviewIds"].fieldNames().asSequence().toList()).containsExactlyInAnyOrder("GROUP_OPEN_TO_INTERNET", "GROUP_OWNED_BY_LEAVERS")
        assertThat(body.toString()).describedAs("no member address of an outsider can be here").doesNotContain("partner.test@")
    }

    @Test
    fun `a capped read is partial and says how many were listed and examined, a refused one says so`() {
        val (t, j) = runFixtureScan("groups-api-partial")
        credentials.save(t, "admin@groups.test", "refresh", OAuthScopes.SENSITIVE + OAuthScopes.GROUPS_READ)
        seedGroups(t, j, listOf(openGroup()), listed = 250)
        val body = objectMapper.readTree(get(t, j).contentAsString)
        assertThat(body["state"].asText()).isEqualTo("PARTIAL")
        assertThat(body["listed"].asInt()).isEqualTo(250)
        assertThat(body["examined"].asInt()).isEqualTo(1)

        seedGroups(t, j, emptyList(), list = GroupsReadStatus.PERMISSION_DENIED, settings = GroupsReadStatus.PERMISSION_DENIED, members = GroupsReadStatus.PERMISSION_DENIED, listed = 0, complete = false)
        val refused = objectMapper.readTree(get(t, j).contentAsString)
        assertThat(refused["state"].asText()).isEqualTo("REFUSED")
        assertThat(refused["message"].asText()).contains("Nothing is shown as fine")
    }

    @Test
    fun `settings not allowed is partial, never read, and so never all clear (fix wave I-1)`() {
        val (t, j) = runFixtureScan("groups-api-nosettings")
        credentials.save(t, "admin@groups.test", "refresh", OAuthScopes.SENSITIVE + OAuthScopes.GROUPS_DIRECTORY_READ)
        seedGroups(t, j, listOf(openGroup().copy(settingsRead = false, whoCanJoin = null, whoCanViewGroup = null, whoCanViewMembership = null, whoCanPost = null, allowExternal = null)),
            settings = GroupsReadStatus.NOT_GRANTED)
        val body = objectMapper.readTree(get(t, j).contentAsString)
        assertThat(body["state"].asText()).isEqualTo("PARTIAL")
        assertThat(body["settingsStatus"].asText()).isEqualTo("NOT_GRANTED")
        assertThat(body["missingScopes"].map { it["scope"].asText() }).containsExactly(OAuthScopes.GROUPS_SETTINGS)
    }

    @Test
    fun `a failed read or a disabled settings API is failed or partial, a failed scan 409, and no jobId is the latest finished scan`() {
        val (t, j) = runFixtureScan("groups-api-failed")
        credentials.save(t, "admin@groups.test", "refresh", OAuthScopes.SENSITIVE + OAuthScopes.GROUPS_READ)
        seedGroups(t, j, emptyList(), list = GroupsReadStatus.FAILED, settings = GroupsReadStatus.FAILED, members = GroupsReadStatus.FAILED, listed = 0, complete = false)
        val failed = objectMapper.readTree(get(t, null).contentAsString)
        assertThat(failed["jobId"].asText()).isEqualTo(j.toString())
        assertThat(failed["state"].asText()).isEqualTo("FAILED")
        assertThat(failed["message"].asText()).contains("That does not mean they are fine")

        seedGroups(t, j, emptyList(), list = GroupsReadStatus.NOT_ENABLED, settings = GroupsReadStatus.NOT_ENABLED, members = GroupsReadStatus.NOT_ENABLED, listed = 0, complete = false)
        assertThat(objectMapper.readTree(get(t, j).contentAsString)["state"].asText()).isEqualTo("FAILED")
        seedGroups(t, j, listOf(openGroup()), settings = GroupsReadStatus.NOT_ENABLED)
        assertThat(objectMapper.readTree(get(t, j).contentAsString)["state"].asText()).isEqualTo("PARTIAL")

        val bad = jobs.create(t, 90)
        jobs.markFailed(t, bad.id, "SCAN_ERROR", null)
        assertThat(get(t, bad.id).status).isEqualTo(409)
    }
}
