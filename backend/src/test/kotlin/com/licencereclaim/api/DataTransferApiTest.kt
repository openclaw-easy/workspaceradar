package com.licencereclaim.api

import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.agent.ActionsTestBase
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.write.FakeGoogleWorkspaceWriter.Scripted
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockHttpServletRequestDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.util.UUID

/** Data transfer spec §8: the dialog's two calls, the leaver checklist's transfer, and Activity's transfer row, with the feature on. */
@TestPropertySource(properties = ["licencereclaim.data-transfer.enabled=true"])
class DataTransferApiTest : ActionsTestBase() {
    @Autowired lateinit var credentials: CredentialRepository

    private fun scanned(tag: String, scopes: List<String>): UUID {
        seedPrices()
        val tenant = tenants.create("C-dt-api-$tag", "dt-api-$tag.test")
        credentials.save(tenant.id, "admin@dt-api-$tag.test", "refresh-$tag", scopes)
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        return tenant.id
    }

    private fun MockHttpServletRequestDsl.admin(t: UUID) {
        signedIn(t)
        sessionAttr(OAuthController.ADMIN_EMAIL_ATTRIBUTE, credentials.adminEmail(t)!!)
    }

    private fun json(s: String): JsonNode = objectMapper.readTree(s)

    private fun post(t: UUID, body: String) = mockMvc.post("/api/v1/agent/transfers") { admin(t); contentType = MediaType.APPLICATION_JSON; content = body }.andReturn().response

    @Test
    fun `the dialog lists recipients, refuses an unconfirmed transfer, and an approval without the scope sends the admin to Google's screen`() {
        val t = scanned("grant", OAuthScopes.SENSITIVE)
        val leaver = seatIdByEmailPrefix(t, "bs-suspended-0@")
        val colleague = seatIdByEmailPrefix(t, "bs-active-0@")
        val options = json(mockMvc.get("/api/v1/agent/transfers/options?seatId=$leaver") { admin(t) }.andExpect { status { isOk() } }.andReturn().response.contentAsString)
        assertThat(options["unavailable"].isNull).isTrue()
        assertThat(options["needsGrant"].asBoolean()).isTrue()
        assertThat(options["recipients"].map { it["seatId"].asText() }).contains(colleague.toString()).doesNotContain(leaver.toString())

        assertThat(post(t, """{"seatId":"$leaver","recipientSeatId":"$colleague"}""").let { it.status to json(it.contentAsString)["error"].asText() })
            .isEqualTo(400 to "CONFIRMATION_REQUIRED")
        assertThat(post(t, """{"seatId":"$leaver","confirmed":true}""").status).isEqualTo(400)
        assertThat(jdbc.sql("select count(*) from data_transfer where tenant_id = ?").param(t).query(Int::class.java).single()).isZero()

        val ok = post(t, """{"seatId":"$leaver","recipientSeatId":"$colleague","includeCalendar":true,"confirmed":true}""")
        assertThat(ok.status).isEqualTo(200)
        val body = json(ok.contentAsString)
        assertThat(body["grantUrl"].asText()).isEqualTo("/oauth2/grant?feature=DATA_TRANSFER&return=%2Fpeople%3Fgrant%3DDATA_TRANSFER%23leaver-$leaver")
        assertThat(body["transfer"]["status"].asText()).isEqualTo("WAITING")
        assertThat(body["transfer"]["holdReason"].asText()).isEqualTo("SCOPE_REQUIRED")
        assertThat(body["transfer"]["recipientEmail"].asText()).isEqualTo(emailOf(t, colleague))
        assertThat(body["transfer"]["includeCalendar"].asBoolean()).isTrue()
        assertThat(body["transfer"]["withdrawable"].asBoolean()).isTrue()
        assertThat(writer.calls).isEmpty()

        // R-4: a seat that is not this tenant's is not found.
        assertThat(mockMvc.get("/api/v1/agent/transfers?seatId=${UUID.randomUUID()}") { admin(t) }.andReturn().response.status).isEqualTo(404)
        assertThat(mockMvc.get("/api/v1/agent/transfers?seatId=$leaver") { admin(t) }.andReturn().response.status).isEqualTo(200)

        val again = post(t, """{"seatId":"$leaver","recipientSeatId":"$colleague","confirmed":true}""")
        assertThat(again.status to json(again.contentAsString)["reason"].asText()).isEqualTo(409 to "IN_PROGRESS")

        // The grant link exists while the feature is on.
        val grant = mockMvc.get("/oauth2/grant?feature=DATA_TRANSFER&return=%2Fpeople") { admin(t) }.andReturn().response
        assertThat(grant.status).isEqualTo(302)
        assertThat(grant.redirectedUrl).contains("%20" + OAuthScopes.DATA_TRANSFER + "&")
    }

    @Test
    fun `the leaver checklist offers the transfer to a suspended leaver and then shows where it stands, and Activity has no undo for it`() {
        val t = scanned("checklist", OAuthScopes.SENSITIVE + OAuthScopes.DATA_TRANSFER)
        val leaver = seatIdByEmailPrefix(t, "bs-suspended-0@")
        val job = jobs.latestFinished(t)!!.id
        fun leaverRow(): JsonNode = json(mockMvc.get("/api/v1/scans/$job/seats?size=50") { admin(t) }.andReturn().response.contentAsString)["leavers"]
            .single { it["seatId"].asText() == leaver.toString() }
        val before = leaverRow()["dataTransfer"]
        assertThat(before["offer"].asBoolean()).isTrue()
        assertThat(before.has("latest")).isFalse()

        writer.answer("POST", "datatransfer.transfers.insert", Scripted(200, """{"id":"T7","overallTransferStatusCode":"inProgress"}"""))
        assertThat(post(t, """{"seatId":"$leaver","recipientSeatId":"${seatIdByEmailPrefix(t, "bs-active-0@")}","confirmed":true}""").status).isEqualTo(200)
        val after = leaverRow()["dataTransfer"]
        assertThat(after["offer"].asBoolean()).isFalse()
        assertThat(after["latest"]["status"].asText()).isEqualTo("IN_PROGRESS")
        assertThat(after["latest"]["googleStatus"].asText()).isEqualTo("inProgress")

        val actions = json(mockMvc.get("/api/v1/agent/actions") { admin(t) }.andReturn().response.contentAsString)
        val row = actions.single { it["kind"].asText() == "TRANSFER_DATA" }
        assertThat(row["undoable"].asBoolean()).isFalse()
        assertThat(row["transfer"]["status"].asText()).isEqualTo("IN_PROGRESS")
        assertThat(row.has("moreCalls")).describedAs("only on the one action's page").isFalse()
        val one = json(mockMvc.get("/api/v1/agent/actions/${row["id"].asText()}") { admin(t) }.andReturn().response.contentAsString)
        assertThat(one["moreCalls"].map { it["endpoint"].asText() }).containsExactly("directory.users.get", "datatransfer.applications.list")
        assertThat(one["write"]["endpoint"].asText()).isEqualTo("datatransfer.transfers.insert")
        assertThat(mockMvc.post("/api/v1/agent/actions/${row["id"].asText()}/undo") { admin(t) }.andReturn().response.status).isEqualTo(409)

        // A release of the same seat says the transfer is not over (ruling 1071). The fixture has
        // more than 50 proposals, ordered by saving and then by random id, so one page of 50 holds
        // the leaver's only some of the time: read them all, in the largest page there is.
        val proposed = json(mockMvc.get("/api/v1/agent/proposals?state=PROPOSED&size=200") { admin(t) }.andReturn().response.contentAsString)
        assertThat(proposed.size()).describedAs("every proposal fits in the one page").isLessThan(200)
        val release = proposed.single { it["seatId"].asText() == leaver.toString() && it["kind"].asText() == "RELEASE_LICENCE" }
        assertThat(release["transferUnfinished"].asBoolean()).isTrue()
        val others = proposed.filter { it["seatId"].asText() != leaver.toString() }
        assertThat(others).isNotEmpty().allMatch { !it.has("transferUnfinished") }
    }
}
